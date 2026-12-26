#include "xkb_hardware_optimizer.h"

#include <android/api-level.h>
#include <dlfcn.h>
#include <sys/auxv.h>
#include <sys/sysinfo.h>
#include <unistd.h>

#include <cstdio>
#include <cstring>

#if defined(__aarch64__)
#include <asm/hwcap.h>
#elif defined(__arm__)
#include <asm/hwcap.h>
#endif

namespace xkb::hw {

namespace {

const char* detectArchName() noexcept {
#if defined(__aarch64__)
    return "arm64-v8a";
#elif defined(__arm__)
    return "armeabi-v7a";
#elif defined(__x86_64__)
    return "x86_64";
#elif defined(__i386__)
    return "x86";
#else
    return "unknown";
#endif
}

bool libraryPresent(const char* name) noexcept {
    void* h = dlopen(name, RTLD_LAZY | RTLD_LOCAL);
    if (h == nullptr) return false;
    dlclose(h);
    return true;
}

int64_t readCpuMaxFreqKhz() noexcept {
    FILE* f = std::fopen("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq", "r");
    if (f == nullptr) {
        return 0;
    }
    long long val = 0;
    const int parsed = std::fscanf(f, "%lld", &val);
    std::fclose(f);
    return (parsed == 1 && val > 0) ? static_cast<int64_t>(val) : 0;
}

} // namespace

const char* optimizationTierName(OptimizationTier tier) noexcept {
    switch (tier) {
        case OptimizationTier::CONSERVATIVE_LOW_RAM: return "CONSERVATIVE_LOW_RAM";
        case OptimizationTier::BALANCED:             return "BALANCED";
        case OptimizationTier::LOW_LATENCY_PERF:     return "LOW_LATENCY_PERF";
        case OptimizationTier::THERMAL_THROTTLED:    return "THERMAL_THROTTLED";
        default:                                     return "BALANCED";
    }
}

NativeHardwareCapabilities detectHardwareCapabilities(ThermalTier currentThermal) noexcept {
    NativeHardwareCapabilities caps{};
    std::strncpy(caps.arch, detectArchName(), sizeof(caps.arch) - 1);
    caps.arch[sizeof(caps.arch) - 1] = '\0';

    caps.apiLevel = android_get_device_api_level();

    const long cores = sysconf(_SC_NPROCESSORS_ONLN);
    caps.cpuCores = (cores > 0 && cores <= 256) ? static_cast<int32_t>(cores) : 1;

    const long pageSz = sysconf(_SC_PAGESIZE);
    caps.pageSizeBytes = (pageSz > 0) ? static_cast<int64_t>(pageSz) : 4096;

    struct sysinfo si{};
    if (sysinfo(&si) == 0) {
        const int64_t unit = (si.mem_unit > 0) ? static_cast<int64_t>(si.mem_unit) : 1;
        caps.totalRamBytes = static_cast<int64_t>(si.totalram) * unit;
        caps.availableRamBytes = static_cast<int64_t>(si.freeram) * unit;
    }

    caps.cpuMaxFreqKhz = readCpuMaxFreqKhz();

#if defined(__aarch64__)
    const unsigned long hwcap = getauxval(AT_HWCAP);
#ifdef HWCAP_ASIMD
    caps.hasNeonOrAsimd = (hwcap & HWCAP_ASIMD) != 0;
#endif
#ifdef HWCAP_CRC32
    caps.hasCrc32 = (hwcap & HWCAP_CRC32) != 0;
#endif
#ifdef HWCAP_FPHP
    caps.hasFp16 = (hwcap & HWCAP_FPHP) != 0;
#endif
#ifdef HWCAP_ASIMDDP
    caps.hasDotProd = (hwcap & HWCAP_ASIMDDP) != 0;
#endif
#elif defined(__arm__)
    const unsigned long hwcap = getauxval(AT_HWCAP);
#ifdef HWCAP_NEON
    caps.hasNeonOrAsimd = (hwcap & HWCAP_NEON) != 0;
#endif
#ifdef AT_HWCAP2
    const unsigned long hwcap2 = getauxval(AT_HWCAP2);
#ifdef HWCAP2_CRC32
    caps.hasCrc32 = (hwcap2 & HWCAP2_CRC32) != 0;
#endif
#endif
#endif

    caps.hasVulkanLib = libraryPresent("libvulkan.so");
    caps.hasGles3Lib = libraryPresent("libGLESv3.so");

    const int64_t totalRamMb = caps.totalRamBytes / (1024LL * 1024LL);
    if (currentThermal >= ThermalTier::MODERATE) {
        caps.recommendedTier = OptimizationTier::THERMAL_THROTTLED;
        caps.recommendedFrameSize = 512;
        caps.recommendedMaxHooks = 8;
    } else if (totalRamMb > 0 && totalRamMb <= 2500) {
        caps.recommendedTier = OptimizationTier::CONSERVATIVE_LOW_RAM;
        caps.recommendedFrameSize = 512;
        caps.recommendedMaxHooks = 12;
    } else if (caps.cpuCores >= 6 && totalRamMb >= 5500) {
        caps.recommendedTier = OptimizationTier::LOW_LATENCY_PERF;
        caps.recommendedFrameSize = 192;
        caps.recommendedMaxHooks = 24;
    } else {
        caps.recommendedTier = OptimizationTier::BALANCED;
        caps.recommendedFrameSize = 256;
        caps.recommendedMaxHooks = 16;
    }

    return caps;
}

int32_t serializeHardwareCapabilitiesJson(
    ThermalTier currentThermal,
    char* outBuffer,
    int32_t capacity
) noexcept {
    if (outBuffer == nullptr || capacity <= 0) return 0;
    const auto c = detectHardwareCapabilities(currentThermal);
    const int written = std::snprintf(
        outBuffer,
        static_cast<size_t>(capacity),
        "{\"arch\":\"%s\",\"apiLevel\":%d,\"cpuCores\":%d,"
        "\"totalRamBytes\":%lld,\"availableRamBytes\":%lld,\"pageSizeBytes\":%lld,"
        "\"cpuMaxFreqKhz\":%lld,\"hasNeonOrAsimd\":%s,\"hasFp16\":%s,"
        "\"hasCrc32\":%s,\"hasDotProd\":%s,\"hasVulkanLib\":%s,\"hasGles3Lib\":%s,"
        "\"recommendedTier\":\"%s\",\"recommendedFrameSize\":%d,\"recommendedMaxHooks\":%d}",
        c.arch,
        c.apiLevel,
        c.cpuCores,
        static_cast<long long>(c.totalRamBytes),
        static_cast<long long>(c.availableRamBytes),
        static_cast<long long>(c.pageSizeBytes),
        static_cast<long long>(c.cpuMaxFreqKhz),
        c.hasNeonOrAsimd ? "true" : "false",
        c.hasFp16 ? "true" : "false",
        c.hasCrc32 ? "true" : "false",
        c.hasDotProd ? "true" : "false",
        c.hasVulkanLib ? "true" : "false",
        c.hasGles3Lib ? "true" : "false",
        optimizationTierName(c.recommendedTier),
        c.recommendedFrameSize,
        c.recommendedMaxHooks
    );
    return (written > 0) ? written : 0;
}

} // namespace xkb::hw
