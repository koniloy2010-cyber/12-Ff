#pragma once

#include <atomic>
#include <cstdint>
#include <mutex>

namespace xkb::hook {

constexpr int kMaxRegisteredHooks = 32;
constexpr int kMaxIdLength = 48;
constexpr int kMaxSymbolLength = 64;
constexpr int kMaxErrorLength = 128;

enum class HookArch : int32_t {
    UNKNOWN = 0,
    ARM64_V8A = 1,
    ARMEABI_V7A = 2,
    X86_64 = 3,
    X86 = 4
};

enum class HookLifecycleState : int32_t {
    UNINITIALIZED = 0,
    INITIALIZED = 1,
    ACTIVE = 2,
    DEGRADED = 3,
    SHUTDOWN = 4
};

enum class HookTargetKind : int32_t {
    OWNED_AUDIO_STREAM = 1,
    OWNED_CALLBACK = 2,
    SYMBOL_PROBE = 3,
    AUTHORIZED_HOST_BRIDGE = 4
};

enum class HookStatusCode : int32_t {
    OK = 0,
    ERR_NOT_INITIALIZED = -1,
    ERR_ALREADY_INITIALIZED = -2,
    ERR_INVALID_ARGUMENT = -3,
    ERR_DUPLICATE_ID = -4,
    ERR_REGISTRY_FULL = -5,
    ERR_NOT_FOUND = -6,
    ERR_SYMBOL_NOT_FOUND = -7,
    ERR_LIBRARY_LOAD_FAILED = -8,
    ERR_POLICY_DENIED = -9
};

struct NativeApiSupportReport {
    bool aaudioAvailable;
    bool aaudioBuilderSymbolFound;
    bool openSlEsAvailable;
    bool openSlEngineSymbolFound;
    bool vulkanAvailable;
    bool vulkanCreateInstanceFound;
    bool gles3Available;
    bool eglAvailable;
};

struct SymbolProbeResult {
    bool found;
    uintptr_t address;
    HookStatusCode status;
    char error[kMaxErrorLength];
};

struct HookEntry {
    bool used;
    bool enabled;
    char id[kMaxIdLength];
    char targetSymbol[kMaxSymbolLength];
    HookTargetKind kind;
    int32_t priority;
    uintptr_t targetAddress;
    std::atomic<uint64_t> callCount{0};
    std::atomic<uint64_t> totalNanos{0};
    std::atomic<uint64_t> peakNanos{0};
    std::atomic<uint64_t> failureCount{0};

    HookEntry() noexcept
        : used(false),
          enabled(false),
          id{},
          targetSymbol{},
          kind(HookTargetKind::OWNED_CALLBACK),
          priority(0),
          targetAddress(0) {}
};

struct RuntimeStatusSnapshot {
    HookLifecycleState lifecycleState;
    HookArch architecture;
    int32_t apiLevel;
    int32_t registeredCount;
    int32_t activeCount;
    uint64_t totalHookCalls;
    uint64_t totalHookFailures;
    uint64_t peakOverheadNanos;
    NativeApiSupportReport apiReport;
};

/**
 * Thread-safe, modular, zero-stealth native runtime hook & instrumentation registry.
 * Strictly limited to authorized in-process callbacks and documented symbol probing.
 * Does NOT inject into third-party processes or bypass anti-cheat/security protections.
 */
class XkbHookRuntimeEngine {
public:
    XkbHookRuntimeEngine() noexcept;

    HookStatusCode initialize() noexcept;
    void shutdown() noexcept;
    bool isInitialized() const noexcept;

    HookStatusCode registerHook(
        const char* id,
        const char* targetSymbol,
        HookTargetKind kind,
        int32_t priority,
        uintptr_t targetAddress
    ) noexcept;

    HookStatusCode unregisterHook(const char* id) noexcept;
    HookStatusCode setHookEnabled(const char* id, bool enabled) noexcept;
    void recordHookExecution(const char* id, uint64_t elapsedNanos, bool succeeded) noexcept;

    SymbolProbeResult resolveDocumentedSymbol(
        const char* libraryName,
        const char* symbolName
    ) const noexcept;

    NativeApiSupportReport probeSystemApis() noexcept;
    RuntimeStatusSnapshot getStatusSnapshot() const noexcept;
    int32_t serializeStatusJson(char* outBuffer, int32_t capacity) const noexcept;

    static HookArch detectArchitecture() noexcept;
    static const char* architectureName(HookArch arch) noexcept;
    static const char* lifecycleName(HookLifecycleState state) noexcept;

private:
    static bool isAllowedSystemLibrary(const char* libraryName) noexcept;
    static void copyTruncated(char* dest, const char* src, int32_t cap) noexcept;

    mutable std::mutex mutex_;
    std::atomic<HookLifecycleState> state_{HookLifecycleState::UNINITIALIZED};
    HookEntry entries_[kMaxRegisteredHooks];
    NativeApiSupportReport cachedProbe_{};
    bool probeCached_ = false;
    int32_t apiLevel_ = 0;
};

} // namespace xkb::hook
