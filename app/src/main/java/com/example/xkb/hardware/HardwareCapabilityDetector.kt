package com.example.xkb.hardware

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import com.example.xkb.hook.NativeHookRuntimeBridge
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Runtime hardware capability detector spanning Android 10–16 (API 29–36).
 * Reads only documented Android APIs and non-privileged sysfs/native hints with graceful fallbacks.
 * Never claims software can unlock unsupported hardware or bypass thermal limits.
 */
object HardwareCapabilityDetector {

    fun detect(context: Context): HardwareCapabilityReport {
        val limitations = mutableListOf<String>()

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val audioMgr = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val displayMgr = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

        val thermalState = detectThermalState(pm)
        val thermalHeadroom = detectThermalHeadroom(pm)

        val nativeJson = NativeHookRuntimeBridge.detectHardwareSafe(thermalState.severity)
        val nativeObj = nativeJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val nativeUsed = nativeObj != null

        if (!nativeUsed) {
            limitations.add("Native hardware probe unavailable (NDK .so not packaged); using Java/Android SDK capability detection.")
        }

        // CPU
        val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        val primaryArch = CpuArch.fromAbi(nativeObj?.optString("arch")?.takeIf { it.isNotBlank() } ?: abis.firstOrNull())
        val cores = (nativeObj?.optInt("cpuCores", 0)?.takeIf { it > 0 }) ?: Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val sysfsMaxFreq = nativeObj?.optLong("cpuMaxFreqKhz", 0L)?.takeIf { it > 0L }
            ?: readSysfsLong("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq")
        val sysfsCurFreq = readSysfsLong("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq")
        if (sysfsMaxFreq == 0L) {
            limitations.add("CPU frequency sysfs is restricted by SELinux/kernel on this device.")
        }
        val socManuf = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MANUFACTURER.orEmpty().ifBlank { "unknown" }
        } else "unknown"
        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.orEmpty().ifBlank { "unknown" }
        } else "unknown"

        val cpu = CpuCapabilities(
            primaryArch = primaryArch,
            supportedAbis = abis,
            coreCount = cores,
            socManufacturer = socManuf,
            socModel = socModel,
            maxFreqKhz = sysfsMaxFreq,
            currentFreqKhz = sysfsCurFreq,
            hasNeonOrAsimd = nativeObj?.optBoolean("hasNeonOrAsimd", primaryArch == CpuArch.ARM64_V8A) ?: (primaryArch == CpuArch.ARM64_V8A),
            hasFp16 = nativeObj?.optBoolean("hasFp16", false) ?: false,
            hasCrc32 = nativeObj?.optBoolean("hasCrc32", false) ?: false,
            hasDotProd = nativeObj?.optBoolean("hasDotProd", false) ?: false
        )

        // GPU / OpenGL ES / Vulkan
        val cfg = am?.deviceConfigurationInfo
        val glEsVersion = cfg?.glEsVersion ?: "unknown"
        val glEsMajor = ((cfg?.reqGlEsVersion ?: 0) shr 16)
        val pkgMgr = context.packageManager
        val hasVulkanFeature = pkgMgr.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)
        val vulkanLevel = runCatching {
            pkgMgr.systemAvailableFeatures
                .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL }
                ?.version ?: -1
        }.getOrDefault(-1)
        val vulkanVersion = runCatching {
            pkgMgr.systemAvailableFeatures
                .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
                ?.version ?: 0
        }.getOrDefault(0)
        val gpu = GpuCapabilities(
            glEsVersion = glEsVersion,
            glEsMajor = glEsMajor,
            hasVulkanHardware = hasVulkanFeature,
            vulkanLevel = vulkanLevel,
            vulkanVersion = vulkanVersion,
            hasNativeVulkanLib = nativeObj?.optBoolean("hasVulkanLib", hasVulkanFeature) ?: hasVulkanFeature,
            hasNativeGles3Lib = nativeObj?.optBoolean("hasGles3Lib", glEsMajor >= 3) ?: (glEsMajor >= 3)
        )

        // Memory
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val runtime = Runtime.getRuntime()
        val totalRamMb = memInfo.totalMem / (1024L * 1024L)
        val availRamMb = memInfo.availMem / (1024L * 1024L)
        val memory = MemoryCapabilities(
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            thresholdMb = memInfo.threshold / (1024L * 1024L),
            isLowMemoryNow = memInfo.lowMemory,
            isLowRamDevice = am?.isLowRamDevice == true || (totalRamMb in 1..2500L),
            jvmHeapUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L),
            jvmHeapMaxMb = runtime.maxMemory() / (1024L * 1024L)
        )

        // Battery (sticky broadcast, no permission required)
        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val rawTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val tempC = if (rawTemp != Int.MIN_VALUE && rawTemp > -200 && rawTemp < 1200) rawTemp / 10f else null

        val thermalBattery = ThermalBatteryCapabilities(
            thermalState = thermalState,
            thermalHeadroom = thermalHeadroom,
            batteryPercent = batteryPct,
            isCharging = isCharging,
            batteryTempCelsius = tempC
        )

        // Display refresh rate & frame budget
        val refreshRate = displayMgr?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate?.takeIf { it >= 24f } ?: 60f
        val display = DisplayFrameCapabilities(
            refreshRateHz = refreshRate,
            targetFrameBudgetMs = 1000f / refreshRate
        )

        // Storage quick cache probe (16KB, cleaned up immediately)
        val storage = probeStoragePerf(context.cacheDir)

        // Audio optimal parameters
        val sampleRate = audioMgr?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.coerceIn(16000, 48000) ?: 48000
        val framesPerBuf = audioMgr?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()?.coerceIn(64, 2048) ?: 256

        return HardwareCapabilityReport(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            cpu = cpu,
            gpu = gpu,
            memory = memory,
            thermalBattery = thermalBattery,
            display = display,
            storage = storage,
            optimalAudioSampleRateHz = sampleRate,
            optimalAudioFramesPerBuffer = framesPerBuf,
            nativeProbeUsed = nativeUsed,
            limitations = limitations
        )
    }

    fun detectThermalState(pm: PowerManager?): ThermalState {
        if (pm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return ThermalState.UNKNOWN
        return when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> ThermalState.NONE
            PowerManager.THERMAL_STATUS_LIGHT -> ThermalState.LIGHT
            PowerManager.THERMAL_STATUS_MODERATE -> ThermalState.MODERATE
            PowerManager.THERMAL_STATUS_SEVERE -> ThermalState.SEVERE
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalState.CRITICAL
            else -> ThermalState.UNKNOWN
        }
    }

    private fun detectThermalHeadroom(pm: PowerManager?): Float? {
        if (pm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val h = pm.getThermalHeadroom(10)
            if (h.isNaN() || h < 0f) null else h
        }.getOrNull()
    }

    private fun readSysfsLong(path: String): Long = runCatching {
        val file = File(path)
        if (!file.exists() || !file.canRead()) return 0L
        file.readText().trim().toLongOrNull() ?: 0L
    }.getOrDefault(0L)

    private fun probeStoragePerf(cacheDir: File?): StoragePerfCapabilities {
        if (cacheDir == null || !cacheDir.exists()) {
            return StoragePerfCapabilities(0L, 0L, false)
        }
        val freeMb = cacheDir.usableSpace / (1024L * 1024L)
        val probeFile = File(cacheDir, ".xkb_hw_probe.tmp")
        return try {
            val data = ByteArray(16 * 1024)
            val startNs = System.nanoTime()
            RandomAccessFile(probeFile, "rw").use { raf ->
                raf.write(data)
            }
            val elapsedUs = (System.nanoTime() - startNs) / 1000L
            StoragePerfCapabilities(freeMb, elapsedUs.coerceAtLeast(1L), true)
        } catch (_: Throwable) {
            StoragePerfCapabilities(freeMb, 0L, false)
        } finally {
            runCatching { probeFile.delete() }
        }
    }
}
