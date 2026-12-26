#include "xkb_runtime_hook_engine.h"

#include <android/api-level.h>
#include <dlfcn.h>

#include <cstdio>
#include <cstring>

namespace xkb::hook {

namespace {

void* openLibrarySafe(const char* name) noexcept {
    if (name == nullptr || name[0] == '\0') return nullptr;
    return dlopen(name, RTLD_LAZY | RTLD_LOCAL);
}

bool probeLibAndSymbol(const char* libName, const char* symName, bool& outLib, bool& outSym) noexcept {
    outLib = false;
    outSym = false;
    void* handle = openLibrarySafe(libName);
    if (handle == nullptr) return false;
    outLib = true;
    if (symName != nullptr && symName[0] != '\0') {
        outSym = (dlsym(handle, symName) != nullptr);
    }
    dlclose(handle);
    return outSym;
}

} // namespace

XkbHookRuntimeEngine::XkbHookRuntimeEngine() noexcept {
    apiLevel_ = android_get_device_api_level();
}

void XkbHookRuntimeEngine::copyTruncated(char* dest, const char* src, int32_t cap) noexcept {
    if (dest == nullptr || cap <= 0) return;
    if (src == nullptr) {
        dest[0] = '\0';
        return;
    }
    int32_t i = 0;
    while (i < cap - 1 && src[i] != '\0') {
        dest[i] = src[i];
        ++i;
    }
    dest[i] = '\0';
}

bool XkbHookRuntimeEngine::isAllowedSystemLibrary(const char* libraryName) noexcept {
    if (libraryName == nullptr || libraryName[0] == '\0') return false;
    // Allowlist strictly documented NDK/system media & graphics libraries.
    static constexpr const char* kAllowlist[] = {
        "libaaudio.so",
        "libOpenSLES.so",
        "libvulkan.so",
        "libGLESv3.so",
        "libGLESv2.so",
        "libEGL.so",
        "libmediandk.so",
        "libandroid.so",
        "liblog.so"
    };
    for (const char* allowed : kAllowlist) {
        if (std::strcmp(libraryName, allowed) == 0) {
            return true;
        }
    }
    return false;
}

HookArch XkbHookRuntimeEngine::detectArchitecture() noexcept {
#if defined(__aarch64__)
    return HookArch::ARM64_V8A;
#elif defined(__arm__)
    return HookArch::ARMEABI_V7A;
#elif defined(__x86_64__)
    return HookArch::X86_64;
#elif defined(__i386__)
    return HookArch::X86;
#else
    return HookArch::UNKNOWN;
#endif
}

const char* XkbHookRuntimeEngine::architectureName(HookArch arch) noexcept {
    switch (arch) {
        case HookArch::ARM64_V8A:   return "arm64-v8a";
        case HookArch::ARMEABI_V7A: return "armeabi-v7a";
        case HookArch::X86_64:      return "x86_64";
        case HookArch::X86:         return "x86";
        default:                    return "unknown";
    }
}

const char* XkbHookRuntimeEngine::lifecycleName(HookLifecycleState state) noexcept {
    switch (state) {
        case HookLifecycleState::UNINITIALIZED: return "UNINITIALIZED";
        case HookLifecycleState::INITIALIZED:   return "INITIALIZED";
        case HookLifecycleState::ACTIVE:        return "ACTIVE";
        case HookLifecycleState::DEGRADED:      return "DEGRADED";
        case HookLifecycleState::SHUTDOWN:      return "SHUTDOWN";
        default:                                return "UNKNOWN";
    }
}

HookStatusCode XkbHookRuntimeEngine::initialize() noexcept {
    std::lock_guard<std::mutex> lock(mutex_);
    const auto current = state_.load(std::memory_order_acquire);
    if (current == HookLifecycleState::INITIALIZED || current == HookLifecycleState::ACTIVE) {
        return HookStatusCode::ERR_ALREADY_INITIALIZED;
    }

    apiLevel_ = android_get_device_api_level();
    for (int i = 0; i < kMaxRegisteredHooks; ++i) {
        entries_[i].used = false;
        entries_[i].enabled = false;
        entries_[i].id[0] = '\0';
        entries_[i].targetSymbol[0] = '\0';
        entries_[i].targetAddress = 0;
        entries_[i].priority = 0;
        entries_[i].callCount.store(0, std::memory_order_relaxed);
        entries_[i].totalNanos.store(0, std::memory_order_relaxed);
        entries_[i].peakNanos.store(0, std::memory_order_relaxed);
        entries_[i].failureCount.store(0, std::memory_order_relaxed);
    }

    probeLibAndSymbol("libaaudio.so", "AAudio_createStreamBuilder",
                      cachedProbe_.aaudioAvailable, cachedProbe_.aaudioBuilderSymbolFound);
    probeLibAndSymbol("libOpenSLES.so", "slCreateEngine",
                      cachedProbe_.openSlEsAvailable, cachedProbe_.openSlEngineSymbolFound);
    probeLibAndSymbol("libvulkan.so", "vkCreateInstance",
                      cachedProbe_.vulkanAvailable, cachedProbe_.vulkanCreateInstanceFound);

    bool glesSym = false;
    bool eglSym = false;
    probeLibAndSymbol("libGLESv3.so", "glGetString", cachedProbe_.gles3Available, glesSym);
    probeLibAndSymbol("libEGL.so", "eglGetDisplay", cachedProbe_.eglAvailable, eglSym);
    probeCached_ = true;

    const bool hasAnyAudioApi = cachedProbe_.aaudioBuilderSymbolFound || cachedProbe_.openSlEngineSymbolFound;
    state_.store(
        hasAnyAudioApi ? HookLifecycleState::INITIALIZED : HookLifecycleState::DEGRADED,
        std::memory_order_release
    );
    return HookStatusCode::OK;
}

void XkbHookRuntimeEngine::shutdown() noexcept {
    std::lock_guard<std::mutex> lock(mutex_);
    for (int i = 0; i < kMaxRegisteredHooks; ++i) {
        entries_[i].used = false;
        entries_[i].enabled = false;
        entries_[i].id[0] = '\0';
        entries_[i].targetSymbol[0] = '\0';
        entries_[i].targetAddress = 0;
    }
    state_.store(HookLifecycleState::SHUTDOWN, std::memory_order_release);
}

bool XkbHookRuntimeEngine::isInitialized() const noexcept {
    const auto s = state_.load(std::memory_order_acquire);
    return s == HookLifecycleState::INITIALIZED ||
           s == HookLifecycleState::ACTIVE ||
           s == HookLifecycleState::DEGRADED;
}

HookStatusCode XkbHookRuntimeEngine::registerHook(
    const char* id,
    const char* targetSymbol,
    HookTargetKind kind,
    int32_t priority,
    uintptr_t targetAddress
) noexcept {
    if (id == nullptr || id[0] == '\0') {
        return HookStatusCode::ERR_INVALID_ARGUMENT;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    if (!isInitialized()) {
        return HookStatusCode::ERR_NOT_INITIALIZED;
    }

    int freeSlot = -1;
    for (int i = 0; i < kMaxRegisteredHooks; ++i) {
        if (entries_[i].used) {
            if (std::strcmp(entries_[i].id, id) == 0) {
                return HookStatusCode::ERR_DUPLICATE_ID;
            }
        } else if (freeSlot < 0) {
            freeSlot = i;
        }
    }
    if (freeSlot < 0) {
        return HookStatusCode::ERR_REGISTRY_FULL;
    }

    HookEntry& entry = entries_[freeSlot];
    entry.used = true;
    entry.enabled = true;
    copyTruncated(entry.id, id, kMaxIdLength);
    copyTruncated(entry.targetSymbol, targetSymbol, kMaxSymbolLength);
    entry.kind = kind;
    entry.priority = priority;
    entry.targetAddress = targetAddress;
    entry.callCount.store(0, std::memory_order_relaxed);
    entry.totalNanos.store(0, std::memory_order_relaxed);
    entry.peakNanos.store(0, std::memory_order_relaxed);
    entry.failureCount.store(0, std::memory_order_relaxed);

    state_.store(HookLifecycleState::ACTIVE, std::memory_order_release);
    return HookStatusCode::OK;
}

HookStatusCode XkbHookRuntimeEngine::unregisterHook(const char* id) noexcept {
    if (id == nullptr || id[0] == '\0') {
        return HookStatusCode::ERR_INVALID_ARGUMENT;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    bool found = false;
    int remaining = 0;
    for (int i = 0; i < kMaxRegisteredHooks; ++i) {
        if (!entries_[i].used) continue;
        if (!found && std::strcmp(entries_[i].id, id) == 0) {
            entries_[i].used = false;
            entries_[i].enabled = false;
            entries_[i].id[0] = '\0';
            entries_[i].targetSymbol[0] = '\0';
            entries_[i].targetAddress = 0;
            found = true;
        } else {
            ++remaining;
        }
    }
    if (!found) {
        return HookStatusCode::ERR_NOT_FOUND;
    }
    if (remaining == 0 && isInitialized()) {
        state_.store(HookLifecycleState::INITIALIZED, std::memory_order_release);
    }
    return HookStatusCode::OK;
}

HookStatusCode XkbHookRuntimeEngine::setHookEnabled(const char* id, bool enabled) noexcept {
    if (id == nullptr || id[0] == '\0') {
        return HookStatusCode::ERR_INVALID_ARGUMENT;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    for (int i = 0; i < kMaxRegisteredHooks; ++i) {
        if (entries_[i].used && std::strcmp(entries_[i].id, id) == 0) {
            entries_[i].enabled = enabled;
            return HookStatusCode::OK;
        }
    }
    return HookStatusCode::ERR_NOT_FOUND;
}

void XkbHookRuntimeEngine::recordHookExecution(
    const char* id,
    uint64_t elapsedNanos,
    bool succeeded
) noexcept {
    if (id == nullptr || id[0] == '\0') return;
    std::lock_guard<std::mutex> lock(mutex_);
    for (int i = 0; i < kMaxRegisteredHooks; ++i) {
        if (entries_[i].used && std::strcmp(entries_[i].id, id) == 0) {
            entries_[i].callCount.fetch_add(1, std::memory_order_relaxed);
            entries_[i].totalNanos.fetch_add(elapsedNanos, std::memory_order_relaxed);
            uint64_t prevPeak = entries_[i].peakNanos.load(std::memory_order_relaxed);
            while (elapsedNanos > prevPeak &&
                   !entries_[i].peakNanos.compare_exchange_weak(
                       prevPeak, elapsedNanos, std::memory_order_relaxed)) {}
            if (!succeeded) {
                entries_[i].failureCount.fetch_add(1, std::memory_order_relaxed);
            }
            return;
        }
    }
}

SymbolProbeResult XkbHookRuntimeEngine::resolveDocumentedSymbol(
    const char* libraryName,
    const char* symbolName
) const noexcept {
    SymbolProbeResult res{};
    res.found = false;
    res.address = 0;
    res.error[0] = '\0';

    if (libraryName == nullptr || libraryName[0] == '\0' ||
        symbolName == nullptr || symbolName[0] == '\0') {
        res.status = HookStatusCode::ERR_INVALID_ARGUMENT;
        copyTruncated(res.error, "Library or symbol name is empty", kMaxErrorLength);
        return res;
    }

    if (!isAllowedSystemLibrary(libraryName)) {
        res.status = HookStatusCode::ERR_POLICY_DENIED;
        copyTruncated(res.error, "Library not in documented system allowlist", kMaxErrorLength);
        return res;
    }

    void* handle = openLibrarySafe(libraryName);
    if (handle == nullptr) {
        res.status = HookStatusCode::ERR_LIBRARY_LOAD_FAILED;
        const char* dlErr = dlerror();
        copyTruncated(res.error, dlErr != nullptr ? dlErr : "dlopen failed", kMaxErrorLength);
        return res;
    }

    void* sym = dlsym(handle, symbolName);
    dlclose(handle);

    if (sym == nullptr) {
        res.status = HookStatusCode::ERR_SYMBOL_NOT_FOUND;
        copyTruncated(res.error, "Symbol not exported by library", kMaxErrorLength);
        return res;
    }

    res.found = true;
    res.address = reinterpret_cast<uintptr_t>(sym);
    res.status = HookStatusCode::OK;
    return res;
}

NativeApiSupportReport XkbHookRuntimeEngine::probeSystemApis() noexcept {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!probeCached_) {
        probeLibAndSymbol("libaaudio.so", "AAudio_createStreamBuilder",
                          cachedProbe_.aaudioAvailable, cachedProbe_.aaudioBuilderSymbolFound);
        probeLibAndSymbol("libOpenSLES.so", "slCreateEngine",
                          cachedProbe_.openSlEsAvailable, cachedProbe_.openSlEngineSymbolFound);
        probeLibAndSymbol("libvulkan.so", "vkCreateInstance",
                          cachedProbe_.vulkanAvailable, cachedProbe_.vulkanCreateInstanceFound);
        bool glesSym = false;
        bool eglSym = false;
        probeLibAndSymbol("libGLESv3.so", "glGetString", cachedProbe_.gles3Available, glesSym);
        probeLibAndSymbol("libEGL.so", "eglGetDisplay", cachedProbe_.eglAvailable, eglSym);
        probeCached_ = true;
    }
    return cachedProbe_;
}

RuntimeStatusSnapshot XkbHookRuntimeEngine::getStatusSnapshot() const noexcept {
    std::lock_guard<std::mutex> lock(mutex_);
    RuntimeStatusSnapshot snap{};
    snap.lifecycleState = state_.load(std::memory_order_acquire);
    snap.architecture = detectArchitecture();
    snap.apiLevel = apiLevel_;
    snap.apiReport = cachedProbe_;

    for (int i = 0; i < kMaxRegisteredHooks; ++i) {
        if (!entries_[i].used) continue;
        ++snap.registeredCount;
        if (entries_[i].enabled) ++snap.activeCount;
        snap.totalHookCalls += entries_[i].callCount.load(std::memory_order_relaxed);
        snap.totalHookFailures += entries_[i].failureCount.load(std::memory_order_relaxed);
        const uint64_t peak = entries_[i].peakNanos.load(std::memory_order_relaxed);
        if (peak > snap.peakOverheadNanos) {
            snap.peakOverheadNanos = peak;
        }
    }
    return snap;
}

int32_t XkbHookRuntimeEngine::serializeStatusJson(char* outBuffer, int32_t capacity) const noexcept {
    if (outBuffer == nullptr || capacity <= 0) return 0;
    const auto s = getStatusSnapshot();
    const int written = std::snprintf(
        outBuffer,
        static_cast<size_t>(capacity),
        "{\"lifecycle\":\"%s\",\"arch\":\"%s\",\"apiLevel\":%d,"
        "\"registeredCount\":%d,\"activeCount\":%d,"
        "\"totalCalls\":%llu,\"totalFailures\":%llu,\"peakOverheadNanos\":%llu,"
        "\"aaudio\":%s,\"opensles\":%s,\"vulkan\":%s,\"gles3\":%s,\"egl\":%s}",
        lifecycleName(s.lifecycleState),
        architectureName(s.architecture),
        s.apiLevel,
        s.registeredCount,
        s.activeCount,
        static_cast<unsigned long long>(s.totalHookCalls),
        static_cast<unsigned long long>(s.totalHookFailures),
        static_cast<unsigned long long>(s.peakOverheadNanos),
        s.apiReport.aaudioBuilderSymbolFound ? "true" : "false",
        s.apiReport.openSlEngineSymbolFound ? "true" : "false",
        s.apiReport.vulkanCreateInstanceFound ? "true" : "false",
        s.apiReport.gles3Available ? "true" : "false",
        s.apiReport.eglAvailable ? "true" : "false"
    );
    return (written > 0) ? written : 0;
}

} // namespace xkb::hook
