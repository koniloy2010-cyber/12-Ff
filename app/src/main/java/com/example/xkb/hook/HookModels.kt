package com.example.xkb.hook

import com.example.xkb.dsp.DspBackendType
import java.nio.ByteBuffer

enum class HookEngineLifecycle(val label: String) {
    IDLE("Idle"),
    INITIALIZING("Initializing"),
    READY("Ready"),
    RUNNING("Running"),
    DEGRADED("Degraded (Fallback Active)"),
    STOPPING("Stopping"),
    SHUTDOWN("Shutdown"),
    ERROR("Error")
}

enum class AudioApiType(val label: String) {
    AUDIO_RECORD_FLOAT("AudioRecord (PCM Float)"),
    AUDIO_RECORD_PCM16("AudioRecord (PCM 16-bit)"),
    AAUDIO_NATIVE("AAudio (Native)"),
    OPENSL_ES_NATIVE("OpenSL ES (Native)"),
    JNI_DIRECT_PCM("JNI Direct ByteBuffer"),
    UNSUPPORTED("Unsupported / Unavailable")
}

enum class HookInstallState(val label: String) {
    NOT_INSTALLED("Not Installed"),
    ACTIVE_OWNED_PROCESS("Active (Owned Process)"),
    REQUIRES_VIRTUALIZATION_HOST("Requires Virtualization Host"),
    UNAVAILABLE_NATIVE_NOT_BUILT("Unavailable (NDK .so Not Built)"),
    BLOCKED_ANDROID_SANDBOX("Blocked by Android Sandbox"),
    DISABLED("Disabled"),
    ERROR("Error")
}

enum class HookRegistrationStatus {
    OK,
    DUPLICATE_ID,
    REGISTRY_FULL,
    INVALID_ARGUMENT,
    NOT_FOUND,
    ENGINE_NOT_READY
}

enum class HookTargetKind(val nativeCode: Int) {
    OWNED_AUDIO_STREAM(1),
    OWNED_CALLBACK(2),
    SYMBOL_PROBE(3),
    AUTHORIZED_HOST_BRIDGE(4)
}

data class AdapterDescriptor(
    val id: String,
    val name: String,
    val apiType: AudioApiType,
    val installState: HookInstallState,
    val requiresVirtualHost: Boolean,
    val summary: String,
    val targetSymbol: String = "",
    val priority: Int = 0
)

data class HookMetricsSnapshot(
    val callCount: Long = 0L,
    val failureCount: Long = 0L,
    val lastOverheadNanos: Long = 0L,
    val peakOverheadNanos: Long = 0L,
    val avgOverheadNanos: Long = 0L,
    val doubleProcessPrevented: Long = 0L
)

data class RegisteredHookInfo(
    val id: String,
    val name: String,
    val kind: HookTargetKind,
    val targetSymbol: String,
    val priority: Int,
    val enabled: Boolean,
    val installState: HookInstallState,
    val metrics: HookMetricsSnapshot
)

data class SymbolProbeResult(
    val libraryName: String,
    val symbolName: String,
    val found: Boolean,
    val statusCode: Int,
    val error: String
)

data class HookEngineConfig(
    val targetPackageName: String = EngineStatusSnapshot.TARGET_FREE_FIRE_PACKAGE,
    val preferNativeBackend: Boolean = true,
    val defaultSampleRateHz: Int = 48000,
    val defaultFrameSize: Int = 256,
    val maxRegisteredHooks: Int = 16,
    val enableThermalAdaptation: Boolean = true
)

/**
 * Contract for integrating an authorized virtualization or testing host.
 * No code is injected into arbitrary third-party apps on stock Android.
 */
interface VirtualizationHostBridge {
    fun isRunningInsideAuthorizedHost(): Boolean
    fun getHostName(): String?
    fun getAttachedTargetPackage(): String?
}

/**
 * Modular, extensible hook adapter contract.
 * Implementations must avoid double-processing, support clean teardown,
 * and report truthful installation state.
 */
interface AudioHookAdapter {
    val descriptor: AdapterDescriptor
    val targetKind: HookTargetKind get() = HookTargetKind.OWNED_CALLBACK
    fun initialize(sampleRate: Int, channelCount: Int, frameSize: Int): Boolean
    fun interceptFloat(buffer: FloatArray, frameCount: Int, generationId: Long): Int
    fun interceptInt16(buffer: ShortArray, frameCount: Int, generationId: Long): Int
    fun interceptDirectFloat(buffer: ByteBuffer, frameCount: Int, generationId: Long): Int
    fun release()
}

data class EngineStatusSnapshot(
    val initialized: Boolean = false,
    val processingActive: Boolean = false,
    val dspEnabled: Boolean = true,
    val usingTestTone: Boolean = false,
    val ownPackageName: String = "",
    val ownPid: Int = 0,
    val targetPackageName: String = TARGET_FREE_FIRE_PACKAGE,
    val targetImoHooked: Boolean = false,
    val targetGameHooked: Boolean = false,
    val lifecycleState: HookEngineLifecycle = HookEngineLifecycle.IDLE,
    val performanceMode: String = "BALANCED",
    val cpuArch: String = "unknown",
    val registeredHookCount: Int = 0,
    val activeAdapterId: String = "none",
    val activeAdapterStatus: HookInstallState = HookInstallState.NOT_INSTALLED,
    val supportedAudioApi: AudioApiType = AudioApiType.UNSUPPORTED,
    val dspBackend: DspBackendType = DspBackendType.KOTLIN_FALLBACK,
    val nativeLibraryLoaded: Boolean = false,
    val nativeRuntimeInitialized: Boolean = false,
    val framesProcessed: Long = 0L,
    val lastLatencyMicros: Long = 0L,
    val peakLatencyMicros: Long = 0L,
    val inputRms: Float = 0f,
    val outputRms: Float = 0f,
    val limiterGainReductionDb: Float = 0f,
    val clippedSamplesPrevented: Long = 0L,
    val sampleRate: Int = 48000,
    val channelCount: Int = 1,
    val frameSize: Int = 256,
    val doubleProcessPreventedCount: Long = 0L,
    val lastError: String? = null,
    val adapters: List<AdapterDescriptor> = emptyList()
) {
    companion object {
        const val TARGET_FREE_FIRE_PACKAGE = "com.dts.freefireth"
        const val TARGET_FREE_FIRE_MAX_PACKAGE = "com.dts.freefiremax"
        @Deprecated("Legacy IMO package target replaced by Free Fire compatibility target")
        const val TARGET_IMO_PACKAGE = TARGET_FREE_FIRE_PACKAGE
    }
}
