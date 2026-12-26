package com.example.xkb.hardware

enum class PerformanceMode(val label: String) {
    CONSERVATIVE_LOW_RAM("Conservative (Low RAM)"),
    BALANCED("Balanced"),
    LOW_LATENCY_PERF("Low-Latency Performance"),
    THERMAL_THROTTLED("Thermal Throttled (Safe)")
}

enum class ThermalState(val severity: Int, val label: String) {
    NONE(0, "Nominal"),
    LIGHT(1, "Light"),
    MODERATE(2, "Moderate"),
    SEVERE(3, "Severe"),
    CRITICAL(4, "Critical"),
    UNKNOWN(-1, "Unavailable")
}

enum class CpuArch(val abiName: String, val is64Bit: Boolean) {
    ARM64_V8A("arm64-v8a", true),
    ARMEABI_V7A("armeabi-v7a", false),
    X86_64("x86_64", true),
    X86("x86", false),
    UNKNOWN("unknown", false);

    companion object {
        fun fromAbi(abi: String?): CpuArch = when (abi) {
            "arm64-v8a" -> ARM64_V8A
            "armeabi-v7a" -> ARMEABI_V7A
            "x86_64" -> X86_64
            "x86" -> X86
            else -> UNKNOWN
        }
    }
}

data class CpuCapabilities(
    val primaryArch: CpuArch,
    val supportedAbis: List<String>,
    val coreCount: Int,
    val socManufacturer: String,
    val socModel: String,
    val maxFreqKhz: Long,
    val currentFreqKhz: Long,
    val hasNeonOrAsimd: Boolean,
    val hasFp16: Boolean,
    val hasCrc32: Boolean,
    val hasDotProd: Boolean
)

data class GpuCapabilities(
    val glEsVersion: String,
    val glEsMajor: Int,
    val hasVulkanHardware: Boolean,
    val vulkanLevel: Int,
    val vulkanVersion: Int,
    val hasNativeVulkanLib: Boolean,
    val hasNativeGles3Lib: Boolean
)

data class MemoryCapabilities(
    val totalRamMb: Long,
    val availableRamMb: Long,
    val thresholdMb: Long,
    val isLowMemoryNow: Boolean,
    val isLowRamDevice: Boolean,
    val jvmHeapUsedMb: Long,
    val jvmHeapMaxMb: Long
)

data class ThermalBatteryCapabilities(
    val thermalState: ThermalState,
    val thermalHeadroom: Float?,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val batteryTempCelsius: Float?
)

data class DisplayFrameCapabilities(
    val refreshRateHz: Float,
    val targetFrameBudgetMs: Float
)

data class StoragePerfCapabilities(
    val appCacheFreeMb: Long,
    val smallWriteLatencyMicros: Long,
    val probeSucceeded: Boolean
)

data class OptimizationProfile(
    val mode: PerformanceMode,
    val recommendedSampleRateHz: Int,
    val recommendedFrameSize: Int,
    val maxRegisteredHooks: Int,
    val diagLogCapacity: Int,
    val telemetrySampleIntervalFrames: Int,
    val preferNativeBackend: Boolean,
    val threadPriorityOffset: Int,
    val rationale: String
)

data class HardwareCapabilityReport(
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdkInt: Int,
    val cpu: CpuCapabilities,
    val gpu: GpuCapabilities,
    val memory: MemoryCapabilities,
    val thermalBattery: ThermalBatteryCapabilities,
    val display: DisplayFrameCapabilities,
    val storage: StoragePerfCapabilities,
    val optimalAudioSampleRateHz: Int,
    val optimalAudioFramesPerBuffer: Int,
    val nativeProbeUsed: Boolean,
    val limitations: List<String>
)
