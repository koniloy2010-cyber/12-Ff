package com.example.xkb.hardware

import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.example.xkb.diag.DiagRingLogger
import java.util.concurrent.atomic.AtomicReference

/**
 * Capability-based safe optimization selector and thermal watcher.
 * Selects realistic buffer sizes, hook caps, and memory limits based on actual device limits.
 * Never claims to eliminate hardware thermal throttling or unlock unsupported silicon features.
 */
class HardwareOptimizer(
    private val context: Context? = null,
    private val logger: DiagRingLogger? = null
) {
    private val currentProfileRef = AtomicReference(defaultBalancedProfile())
    private val lastReportRef = AtomicReference<HardwareCapabilityReport?>(null)

    @Volatile private var thermalListenerRegistered = false
    private var thermalListener: Any? = null
    private var onProfileChanged: ((OptimizationProfile) -> Unit)? = null

    fun currentProfile(): OptimizationProfile = currentProfileRef.get()
    fun lastReport(): HardwareCapabilityReport? = lastReportRef.get()

    fun refreshAndOptimize(): OptimizationProfile {
        val ctx = context ?: return currentProfileRef.get()
        val report = HardwareCapabilityDetector.detect(ctx)
        lastReportRef.set(report)
        val profile = selectProfile(report)
        val changed = currentProfileRef.getAndSet(profile).mode != profile.mode
        if (changed) {
            logger?.log("HW_OPT", "Profile=${profile.mode.name} sr=${profile.recommendedSampleRateHz} frame=${profile.recommendedFrameSize} maxHooks=${profile.maxRegisteredHooks}")
            onProfileChanged?.invoke(profile)
        }
        return profile
    }

    fun startThermalMonitoring(listener: (OptimizationProfile) -> Unit) {
        onProfileChanged = listener
        val ctx = context ?: return
        if (thermalListenerRegistered || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val cb = PowerManager.OnThermalStatusChangedListener { status ->
            logger?.log("THERMAL", "Thermal status changed=$status; re-evaluating safe profile")
            refreshAndOptimize()
        }
        runCatching {
            pm.addThermalStatusListener(cb)
            thermalListener = cb
            thermalListenerRegistered = true
        }
    }

    fun stopThermalMonitoring() {
        val ctx = context
        val cb = thermalListener
        if (thermalListenerRegistered && ctx != null && cb != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            runCatching {
                pm?.removeThermalStatusListener(cb as PowerManager.OnThermalStatusChangedListener)
            }
        }
        thermalListener = null
        thermalListenerRegistered = false
        onProfileChanged = null
    }

    companion object {
        fun selectProfile(report: HardwareCapabilityReport): OptimizationProfile {
            val thermal = report.thermalBattery.thermalState
            val mem = report.memory
            val cpu = report.cpu
            val optimalSr = report.optimalAudioSampleRateHz.coerceIn(16000, 48000)
            val hwBuf = report.optimalAudioFramesPerBuffer

            return when {
                thermal == ThermalState.SEVERE || thermal == ThermalState.CRITICAL -> {
                    OptimizationProfile(
                        mode = PerformanceMode.THERMAL_THROTTLED,
                        recommendedSampleRateHz = optimalSr.coerceAtMost(44100),
                        recommendedFrameSize = maxOf(512, hwBuf).coerceAtMost(1024),
                        maxRegisteredHooks = 8,
                        diagLogCapacity = 48,
                        telemetrySampleIntervalFrames = 8,
                        preferNativeBackend = true,
                        threadPriorityOffset = 2,
                        rationale = "Device thermal state is ${thermal.label}; enlarged buffer and lowered hook ceiling to reduce heat and stabilize execution."
                    )
                }
                thermal == ThermalState.MODERATE || mem.isLowMemoryNow -> {
                    OptimizationProfile(
                        mode = PerformanceMode.THERMAL_THROTTLED,
                        recommendedSampleRateHz = optimalSr,
                        recommendedFrameSize = maxOf(384, hwBuf).coerceAtMost(768),
                        maxRegisteredHooks = 12,
                        diagLogCapacity = 64,
                        telemetrySampleIntervalFrames = 6,
                        preferNativeBackend = true,
                        threadPriorityOffset = 1,
                        rationale = if (mem.isLowMemoryNow) {
                            "Active system memory pressure detected (${mem.availableRamMb} MB free); reduced buffer churn and telemetry footprint."
                        } else {
                            "Moderate thermal load detected; adjusted buffers for steadier frame pacing."
                        }
                    )
                }
                mem.isLowRamDevice -> {
                    OptimizationProfile(
                        mode = PerformanceMode.CONSERVATIVE_LOW_RAM,
                        recommendedSampleRateHz = optimalSr,
                        recommendedFrameSize = maxOf(384, hwBuf).coerceAtMost(512),
                        maxRegisteredHooks = 12,
                        diagLogCapacity = 64,
                        telemetrySampleIntervalFrames = 6,
                        preferNativeBackend = true,
                        threadPriorityOffset = 1,
                        rationale = "Low-RAM hardware (${mem.totalRamMb} MB total); capped hook slots and memory allocations."
                    )
                }
                cpu.coreCount >= 6 && mem.totalRamMb >= 5500L && cpu.primaryArch.is64Bit -> {
                    OptimizationProfile(
                        mode = PerformanceMode.LOW_LATENCY_PERF,
                        recommendedSampleRateHz = optimalSr,
                        recommendedFrameSize = hwBuf.coerceIn(128, 256),
                        maxRegisteredHooks = 24,
                        diagLogCapacity = 128,
                        telemetrySampleIntervalFrames = 4,
                        preferNativeBackend = true,
                        threadPriorityOffset = 0,
                        rationale = "64-bit multi-core device (${cpu.coreCount} cores, ${mem.totalRamMb} MB RAM); selected low-latency buffer profile."
                    )
                }
                else -> {
                    OptimizationProfile(
                        mode = PerformanceMode.BALANCED,
                        recommendedSampleRateHz = optimalSr,
                        recommendedFrameSize = hwBuf.coerceIn(256, 512),
                        maxRegisteredHooks = 16,
                        diagLogCapacity = 80,
                        telemetrySampleIntervalFrames = 5,
                        preferNativeBackend = true,
                        threadPriorityOffset = 1,
                        rationale = "Standard balanced capability profile (${cpu.primaryArch.abiName}, ${cpu.coreCount} cores, ${mem.totalRamMb} MB RAM)."
                    )
                }
            }
        }

        fun defaultBalancedProfile(): OptimizationProfile = OptimizationProfile(
            mode = PerformanceMode.BALANCED,
            recommendedSampleRateHz = 48000,
            recommendedFrameSize = 256,
            maxRegisteredHooks = 16,
            diagLogCapacity = 80,
            telemetrySampleIntervalFrames = 5,
            preferNativeBackend = true,
            threadPriorityOffset = 1,
            rationale = "Default balanced profile prior to runtime hardware probe."
        )
    }
}
