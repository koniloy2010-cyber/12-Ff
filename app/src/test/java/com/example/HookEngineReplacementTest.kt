package com.example

import com.example.xkb.compat.CompatStatus
import com.example.xkb.compat.FreeFireCompatibilityModule
import com.example.xkb.diag.DiagRingLogger
import com.example.xkb.dsp.DspEngineFacade
import com.example.xkb.hardware.CpuArch
import com.example.xkb.hardware.CpuCapabilities
import com.example.xkb.hardware.DisplayFrameCapabilities
import com.example.xkb.hardware.GpuCapabilities
import com.example.xkb.hardware.HardwareCapabilityReport
import com.example.xkb.hardware.HardwareOptimizer
import com.example.xkb.hardware.MemoryCapabilities
import com.example.xkb.hardware.PerformanceMode
import com.example.xkb.hardware.StoragePerfCapabilities
import com.example.xkb.hardware.ThermalBatteryCapabilities
import com.example.xkb.hardware.ThermalState
import com.example.xkb.hook.AdapterDescriptor
import com.example.xkb.hook.AudioApiType
import com.example.xkb.hook.AudioHookAdapter
import com.example.xkb.hook.AudioHookEngine
import com.example.xkb.hook.HookEngineLifecycle
import com.example.xkb.hook.HookInstallState
import com.example.xkb.hook.HookRegistrationStatus
import com.example.xkb.hook.HookRegistry
import com.example.xkb.hook.HookTargetKind
import com.example.xkb.hook.OwnedStreamHookAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class HookEngineReplacementTest {

    private class FakeAdapter(
        id: String,
        override val targetKind: HookTargetKind = HookTargetKind.OWNED_CALLBACK,
        priority: Int = 50
    ) : AudioHookAdapter {
        var released = false
        override val descriptor = AdapterDescriptor(
            id = id,
            name = "Fake $id",
            apiType = AudioApiType.AUDIO_RECORD_FLOAT,
            installState = HookInstallState.ACTIVE_OWNED_PROCESS,
            requiresVirtualHost = false,
            summary = "Test adapter",
            targetSymbol = "test!$id",
            priority = priority
        )
        override fun initialize(sampleRate: Int, channelCount: Int, frameSize: Int): Boolean = true
        override fun interceptFloat(buffer: FloatArray, frameCount: Int, generationId: Long): Int = frameCount
        override fun interceptInt16(buffer: ShortArray, frameCount: Int, generationId: Long): Int = frameCount
        override fun interceptDirectFloat(buffer: ByteBuffer, frameCount: Int, generationId: Long): Int = frameCount
        override fun release() { released = true }
    }

    private fun buildHardwareReport(
        arch: CpuArch = CpuArch.ARM64_V8A,
        cores: Int = 8,
        totalRamMb: Long = 6144L,
        availRamMb: Long = 3200L,
        lowMemoryNow: Boolean = false,
        isLowRamDevice: Boolean = false,
        thermal: ThermalState = ThermalState.NONE
    ) = HardwareCapabilityReport(
        manufacturer = "Test",
        model = "Device",
        androidRelease = "14",
        sdkInt = 34,
        cpu = CpuCapabilities(
            primaryArch = arch,
            supportedAbis = listOf(arch.abiName),
            coreCount = cores,
            socManufacturer = "Test",
            socModel = "SoC",
            maxFreqKhz = 2400000L,
            currentFreqKhz = 1800000L,
            hasNeonOrAsimd = arch == CpuArch.ARM64_V8A,
            hasFp16 = true,
            hasCrc32 = true,
            hasDotProd = false
        ),
        gpu = GpuCapabilities("3.2", 3, true, 1, 0, true, true),
        memory = MemoryCapabilities(totalRamMb, availRamMb, 256L, lowMemoryNow, isLowRamDevice, 32L, 256L),
        thermalBattery = ThermalBatteryCapabilities(thermal, null, 85, false, 34.0f),
        display = DisplayFrameCapabilities(60f, 16.67f),
        storage = StoragePerfCapabilities(2048L, 120L, true),
        optimalAudioSampleRateHz = 48000,
        optimalAudioFramesPerBuffer = 192,
        nativeProbeUsed = false,
        limitations = emptyList()
    )

    @Test
    fun `hook registry enforces duplicate prevention slot limits metrics and teardown`() {
        val logger = DiagRingLogger(capacity = 32)
        val registry = HookRegistry(logger = logger, maxSlots = 4)

        val a1 = FakeAdapter("ext_one", priority = 10)
        val a1Dup = FakeAdapter("ext_one", priority = 20)
        val a2 = FakeAdapter("ext_two", priority = 30)
        val a3 = FakeAdapter("ext_three", priority = 40)
        val a4 = FakeAdapter("ext_four", priority = 50)
        val a5 = FakeAdapter("ext_five", priority = 60)

        assertEquals(HookRegistrationStatus.OK, registry.register(a1))
        assertEquals(HookRegistrationStatus.DUPLICATE_ID, registry.register(a1Dup))
        assertEquals(HookRegistrationStatus.OK, registry.register(a2))
        assertEquals(HookRegistrationStatus.OK, registry.register(a3))
        assertEquals(HookRegistrationStatus.OK, registry.register(a4))
        assertEquals(HookRegistrationStatus.REGISTRY_FULL, registry.register(a5))
        assertEquals(4, registry.count())

        assertEquals(HookRegistrationStatus.OK, registry.setEnabled("ext_one", false))
        assertFalse(registry.isEnabled("ext_one"))

        registry.recordExecution("ext_two", 1200L, succeeded = true)
        registry.recordExecution("ext_two", 2400L, succeeded = false)
        val info = registry.listHookInfo().first { it.id == "ext_two" }
        assertEquals(2L, info.metrics.callCount)
        assertEquals(1L, info.metrics.failureCount)
        assertEquals(2400L, info.metrics.peakOverheadNanos)
        assertEquals(1800L, info.metrics.avgOverheadNanos)

        assertEquals(HookRegistrationStatus.OK, registry.unregister("ext_one"))
        assertTrue(a1.released)
        assertEquals(HookRegistrationStatus.NOT_FOUND, registry.unregister("ext_one"))

        registry.releaseAll(clearEntries = true)
        assertTrue(a2.released)
        assertEquals(0, registry.count())
    }

    @Test
    fun `owned stream hook adapter blocks duplicate and stale out-of-order frames`() {
        val adapter = OwnedStreamHookAdapter(
            dspEngine = DspEngineFacade(preferNative = false),
            logger = DiagRingLogger(16)
        )

        assertTrue(adapter.acquireGeneration(10L))
        assertFalse(adapter.acquireGeneration(10L)) // exact duplicate
        assertTrue(adapter.acquireGeneration(12L))  // advance
        assertTrue(adapter.acquireGeneration(11L))  // unseen in-window out-of-order allowed once
        assertFalse(adapter.acquireGeneration(11L)) // replay blocked
        assertTrue(adapter.acquireGeneration(100L)) // jump > 64 slots
        assertFalse(adapter.acquireGeneration(12L)) // stale beyond 64-frame window
        assertEquals(3L, adapter.doubleProcessPrevented.get())

        adapter.resetGenerationGuard()
        assertTrue(adapter.acquireGeneration(12L))
    }

    @Test
    fun `hardware optimizer selects appropriate profiles for device conditions`() {
        val highEnd = HardwareOptimizer.selectProfile(buildHardwareReport(CpuArch.ARM64_V8A, 8, 8192L))
        assertEquals(PerformanceMode.LOW_LATENCY_PERF, highEnd.mode)
        assertTrue(highEnd.recommendedFrameSize <= 256)

        val lowRam = HardwareOptimizer.selectProfile(buildHardwareReport(CpuArch.ARMEABI_V7A, 4, 2048L, isLowRamDevice = true))
        assertEquals(PerformanceMode.CONSERVATIVE_LOW_RAM, lowRam.mode)
        assertTrue(lowRam.maxRegisteredHooks <= 12)

        val balanced = HardwareOptimizer.selectProfile(buildHardwareReport(CpuArch.ARM64_V8A, 4, 4096L))
        assertEquals(PerformanceMode.BALANCED, balanced.mode)

        val thermalHot = HardwareOptimizer.selectProfile(buildHardwareReport(thermal = ThermalState.SEVERE))
        assertEquals(PerformanceMode.THERMAL_THROTTLED, thermalHot.mode)
        assertTrue(thermalHot.recommendedFrameSize >= 512)

        val lowMemNow = HardwareOptimizer.selectProfile(buildHardwareReport(lowMemoryNow = true))
        assertEquals(PerformanceMode.THERMAL_THROTTLED, lowMemNow.mode)
    }

    @Test
    fun `free fire compatibility evaluates android versions and ABIs accurately`() {
        assertEquals(
            CompatStatus.UNSUPPORTED_ANDROID_VERSION,
            FreeFireCompatibilityModule.evaluateRuntimeCompatibility(28, "arm64-v8a")
        )
        assertEquals(
            CompatStatus.COMPATIBLE_LIMITED_SANDBOX,
            FreeFireCompatibilityModule.evaluateRuntimeCompatibility(29, "arm64-v8a")
        )
        assertEquals(
            CompatStatus.COMPATIBLE_LIMITED_SANDBOX,
            FreeFireCompatibilityModule.evaluateRuntimeCompatibility(36, "armeabi-v7a")
        )
        assertEquals(
            CompatStatus.UNSUPPORTED_ABI,
            FreeFireCompatibilityModule.evaluateRuntimeCompatibility(34, "mips")
        )
    }

    @Test
    fun `engine config and status snapshot default to free fire compatibility target`() {
        val cfg = com.example.xkb.hook.HookEngineConfig()
        assertEquals("com.dts.freefireth", cfg.targetPackageName)
        assertTrue(cfg.preferNativeBackend)
        assertTrue(cfg.enableThermalAdaptation)

        val snap = com.example.xkb.hook.EngineStatusSnapshot(
            initialized = true,
            lifecycleState = HookEngineLifecycle.DEGRADED,
            performanceMode = "LOW_LATENCY_PERF",
            cpuArch = "arm64-v8a",
            registeredHookCount = 5,
            targetGameHooked = false,
            adapters = listOf(FakeAdapter("owned_stream_hook", priority = 100).descriptor)
        )
        assertEquals(HookEngineLifecycle.DEGRADED, snap.lifecycleState)
        assertEquals("LOW_LATENCY_PERF", snap.performanceMode)
        assertEquals("arm64-v8a", snap.cpuArch)
        assertEquals(5, snap.registeredHookCount)
        assertEquals("com.dts.freefireth", snap.targetPackageName)
        assertFalse(snap.targetGameHooked)
        assertEquals(1, snap.adapters.size)
        assertEquals(100, snap.adapters[0].priority)
    }
}
