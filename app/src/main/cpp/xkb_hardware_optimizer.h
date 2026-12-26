#pragma once

#include <cstdint>

namespace xkb::hw {

enum class ThermalTier : int32_t {
    NONE = 0,
    LIGHT = 1,
    MODERATE = 2,
    SEVERE = 3,
    CRITICAL = 4
};

enum class OptimizationTier : int32_t {
    CONSERVATIVE_LOW_RAM = 0,
    BALANCED = 1,
    LOW_LATENCY_PERF = 2,
    THERMAL_THROTTLED = 3
};

struct NativeHardwareCapabilities {
    char arch[16];
    int32_t apiLevel;
    int32_t cpuCores;
    int64_t totalRamBytes;
    int64_t availableRamBytes;
    int64_t pageSizeBytes;
    int64_t cpuMaxFreqKhz; // 0 if unavailable / restricted
    bool hasNeonOrAsimd;
    bool hasFp16;
    bool hasCrc32;
    bool hasDotProd;
    bool hasVulkanLib;
    bool hasGles3Lib;
    OptimizationTier recommendedTier;
    int32_t recommendedFrameSize;
    int32_t recommendedMaxHooks;
};

/**
 * Native hardware capability detector and safe optimization profile selector.
 * Never claims to unlock unsupported hardware or eliminate thermal throttling.
 */
NativeHardwareCapabilities detectHardwareCapabilities(ThermalTier currentThermal) noexcept;

int32_t serializeHardwareCapabilitiesJson(
    ThermalTier currentThermal,
    char* outBuffer,
    int32_t capacity
) noexcept;

const char* optimizationTierName(OptimizationTier tier) noexcept;

} // namespace xkb::hw
