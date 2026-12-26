package com.example.xkb.hook

import com.example.xkb.dsp.NativeDspBridge
import org.json.JSONObject

/**
 * Safe JNI bridge to app/src/main/cpp/xkb_runtime_hook_engine.cpp and xkb_hardware_optimizer.cpp.
 * Shares libxkb_dsp_engine.so loaded by NativeDspBridge (no duplicate native library loading).
 * Gracefully degrades when built in an environment without NDK/CMake.
 */
object NativeHookRuntimeBridge {

    fun isNativeLoaded(): Boolean = NativeDspBridge.isLoaded

    fun getLoadError(): String? = NativeDspBridge.loadError

    external fun nativeInitRuntime(): Int
    external fun nativeShutdownRuntime()
    external fun nativeIsRuntimeInitialized(): Boolean
    external fun nativeRegisterHook(id: String, targetSymbol: String, kind: Int, priority: Int): Int
    external fun nativeUnregisterHook(id: String): Int
    external fun nativeSetHookEnabled(id: String, enabled: Boolean): Int
    external fun nativeRecordHookExecution(id: String, elapsedNanos: Long, succeeded: Boolean)
    external fun nativeResolveSymbolJson(libraryName: String, symbolName: String): String
    external fun nativeGetRuntimeStatusJson(): String
    external fun nativeDetectHardwareJson(thermalTier: Int): String

    fun initRuntimeSafe(): Int {
        if (!isNativeLoaded()) return -1
        return runCatching { nativeInitRuntime() }.getOrDefault(-1)
    }

    fun shutdownRuntimeSafe() {
        if (!isNativeLoaded()) return
        runCatching { nativeShutdownRuntime() }
    }

    fun isRuntimeInitialized(): Boolean {
        if (!isNativeLoaded()) return false
        return runCatching { nativeIsRuntimeInitialized() }.getOrDefault(false)
    }

    fun registerHookSafe(id: String, targetSymbol: String, kind: HookTargetKind, priority: Int): Int {
        if (!isNativeLoaded()) return -1
        return runCatching { nativeRegisterHook(id, targetSymbol, kind.nativeCode, priority) }.getOrDefault(-1)
    }

    fun unregisterHookSafe(id: String): Int {
        if (!isNativeLoaded()) return -1
        return runCatching { nativeUnregisterHook(id) }.getOrDefault(-1)
    }

    fun setHookEnabledSafe(id: String, enabled: Boolean): Int {
        if (!isNativeLoaded()) return -1
        return runCatching { nativeSetHookEnabled(id, enabled) }.getOrDefault(-1)
    }

    fun recordHookExecutionSafe(id: String, elapsedNanos: Long, succeeded: Boolean) {
        if (!isNativeLoaded()) return
        runCatching { nativeRecordHookExecution(id, elapsedNanos, succeeded) }
    }

    fun resolveSymbolSafe(libraryName: String, symbolName: String): SymbolProbeResult {
        if (!isNativeLoaded()) {
            return SymbolProbeResult(
                libraryName = libraryName,
                symbolName = symbolName,
                found = false,
                statusCode = -1,
                error = "Native library libxkb_dsp_engine.so not loaded (${getLoadError() ?: "NDK not compiled"})."
            )
        }
        return runCatching {
            val obj = JSONObject(nativeResolveSymbolJson(libraryName, symbolName))
            SymbolProbeResult(
                libraryName = libraryName,
                symbolName = symbolName,
                found = obj.optBoolean("found", false),
                statusCode = obj.optInt("status", -1),
                error = obj.optString("error", "")
            )
        }.getOrElse { t ->
            SymbolProbeResult(
                libraryName = libraryName,
                symbolName = symbolName,
                found = false,
                statusCode = -1,
                error = t.message ?: "JNI symbol probe exception"
            )
        }
    }

    fun getRuntimeStatusJsonSafe(): String? {
        if (!isNativeLoaded()) return null
        return runCatching { nativeGetRuntimeStatusJson() }.getOrNull()
    }

    fun detectHardwareSafe(thermalTierSeverity: Int): String? {
        if (!isNativeLoaded()) return null
        return runCatching { nativeDetectHardwareJson(thermalTierSeverity.coerceIn(0, 4)) }.getOrNull()
    }
}
