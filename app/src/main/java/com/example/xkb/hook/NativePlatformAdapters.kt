package com.example.xkb.hook

import com.example.xkb.dsp.NativeApiProbeResult
import java.nio.ByteBuffer

/**
 * Modular native symbol probe adapter for AAudio.
 * Uses NativeHookRuntimeBridge / libxkb_dsp_engine.so documented dlopen/dlsym probing.
 * Never claims unauthorized cross-app interception.
 */
class AaudioRuntimeProbeAdapter(
    private val probeSupplier: () -> NativeApiProbeResult
) : AudioHookAdapter {

    override val targetKind: HookTargetKind = HookTargetKind.SYMBOL_PROBE

    override val descriptor: AdapterDescriptor
        get() {
            val p = probeSupplier()
            val state = when {
                !p.nativeLibraryLoaded -> HookInstallState.UNAVAILABLE_NATIVE_NOT_BUILT
                p.aaudioSymbolFound -> HookInstallState.REQUIRES_VIRTUALIZATION_HOST
                else -> HookInstallState.ERROR
            }
            return AdapterDescriptor(
                id = "aaudio_runtime_probe",
                name = "AAudio Native Symbol Probe",
                apiType = if (p.aaudioSymbolFound) AudioApiType.AAUDIO_NATIVE else AudioApiType.UNSUPPORTED,
                installState = state,
                requiresVirtualHost = true,
                summary = when {
                    !p.nativeLibraryLoaded -> "Requires NDK/CMake build to resolve libaaudio.so symbols."
                    p.aaudioSymbolFound -> "AAudio_createStreamBuilder verified in libaaudio.so for authorized owned native streams."
                    else -> "AAudio symbols unavailable on this Android runtime."
                },
                targetSymbol = "libaaudio.so!AAudio_createStreamBuilder",
                priority = 40
            )
        }

    override fun initialize(sampleRate: Int, channelCount: Int, frameSize: Int): Boolean = false
    override fun interceptFloat(buffer: FloatArray, frameCount: Int, generationId: Long): Int = 0
    override fun interceptInt16(buffer: ShortArray, frameCount: Int, generationId: Long): Int = 0
    override fun interceptDirectFloat(buffer: ByteBuffer, frameCount: Int, generationId: Long): Int = 0
    override fun release() = Unit
}

/**
 * Modular native symbol probe adapter for OpenSL ES.
 */
class OpenSlEsRuntimeProbeAdapter(
    private val probeSupplier: () -> NativeApiProbeResult
) : AudioHookAdapter {

    override val targetKind: HookTargetKind = HookTargetKind.SYMBOL_PROBE

    override val descriptor: AdapterDescriptor
        get() {
            val p = probeSupplier()
            val state = when {
                !p.nativeLibraryLoaded -> HookInstallState.UNAVAILABLE_NATIVE_NOT_BUILT
                p.openSlSymbolFound -> HookInstallState.REQUIRES_VIRTUALIZATION_HOST
                else -> HookInstallState.ERROR
            }
            return AdapterDescriptor(
                id = "opensles_runtime_probe",
                name = "OpenSL ES Native Symbol Probe",
                apiType = if (p.openSlSymbolFound) AudioApiType.OPENSL_ES_NATIVE else AudioApiType.UNSUPPORTED,
                installState = state,
                requiresVirtualHost = true,
                summary = when {
                    !p.nativeLibraryLoaded -> "Requires NDK/CMake build to resolve libOpenSLES.so symbols."
                    p.openSlSymbolFound -> "slCreateEngine verified in libOpenSLES.so for authorized owned native streams."
                    else -> "OpenSL ES symbols unavailable on this Android runtime."
                },
                targetSymbol = "libOpenSLES.so!slCreateEngine",
                priority = 30
            )
        }

    override fun initialize(sampleRate: Int, channelCount: Int, frameSize: Int): Boolean = false
    override fun interceptFloat(buffer: FloatArray, frameCount: Int, generationId: Long): Int = 0
    override fun interceptInt16(buffer: ShortArray, frameCount: Int, generationId: Long): Int = 0
    override fun interceptDirectFloat(buffer: ByteBuffer, frameCount: Int, generationId: Long): Int = 0
    override fun release() = Unit
}

/**
 * Game-decoupled adapter boundary for authorized virtualization/testing hosts.
 * Supports configurable target packages (e.g., Free Fire / Free Fire MAX) without
 * assuming undocumented internals or bypassing security protections.
 */
class AuthorizedHostBoundaryAdapter(
    private val targetPackageProvider: () -> String,
    private val hostBridge: VirtualizationHostBridge = DefaultNoHostBridge
) : AudioHookAdapter {

    override val targetKind: HookTargetKind = HookTargetKind.AUTHORIZED_HOST_BRIDGE

    override val descriptor: AdapterDescriptor
        get() {
            val targetPkg = targetPackageProvider()
            val hosted = hostBridge.isRunningInsideAuthorizedHost()
            val attached = hostBridge.getAttachedTargetPackage()
            val isTargetAttached = hosted && attached == targetPkg
            val state = if (isTargetAttached) {
                HookInstallState.ACTIVE_OWNED_PROCESS
            } else {
                HookInstallState.REQUIRES_VIRTUALIZATION_HOST
            }
            return AdapterDescriptor(
                id = "authorized_host_boundary",
                name = "Authorized Testing Host Boundary",
                apiType = AudioApiType.AUDIO_RECORD_PCM16,
                installState = state,
                requiresVirtualHost = true,
                summary = if (hosted) {
                    "Host=${hostBridge.getHostName() ?: "unknown"}, attached=${attached ?: "none"}, target=$targetPkg."
                } else {
                    "No authorized testing host active. Target $targetPkg is NOT injected or modified."
                },
                targetSymbol = targetPkg,
                priority = 20
            )
        }

    override fun initialize(sampleRate: Int, channelCount: Int, frameSize: Int): Boolean =
        hostBridge.isRunningInsideAuthorizedHost()

    override fun interceptFloat(buffer: FloatArray, frameCount: Int, generationId: Long): Int = 0
    override fun interceptInt16(buffer: ShortArray, frameCount: Int, generationId: Long): Int = 0
    override fun interceptDirectFloat(buffer: ByteBuffer, frameCount: Int, generationId: Long): Int = 0
    override fun release() = Unit
}

/**
 * Explicitly documents stock Android OS cross-process isolation.
 * Guarantees no anti-cheat bypass, stealth injection, or security evasion is attempted.
 */
class SandboxIsolationBoundaryAdapter(
    private val targetPackageProvider: () -> String
) : AudioHookAdapter {

    override val targetKind: HookTargetKind = HookTargetKind.SYMBOL_PROBE

    override val descriptor: AdapterDescriptor
        get() {
            val targetPkg = targetPackageProvider()
            return AdapterDescriptor(
                id = "android_sandbox_boundary",
                name = "Android OS Sandbox Isolation",
                apiType = AudioApiType.UNSUPPORTED,
                installState = HookInstallState.BLOCKED_ANDROID_SANDBOX,
                requiresVirtualHost = false,
                summary = "Stock Android 10–16 SELinux & UID isolation prevents injecting into $targetPkg without authorized host or external audio routing. No anti-cheat bypasses implemented.",
                targetSymbol = targetPkg,
                priority = 10
            )
        }

    override fun initialize(sampleRate: Int, channelCount: Int, frameSize: Int): Boolean = false
    override fun interceptFloat(buffer: FloatArray, frameCount: Int, generationId: Long): Int = 0
    override fun interceptInt16(buffer: ShortArray, frameCount: Int, generationId: Long): Int = 0
    override fun interceptDirectFloat(buffer: ByteBuffer, frameCount: Int, generationId: Long): Int = 0
    override fun release() = Unit
}

object DefaultNoHostBridge : VirtualizationHostBridge {
    override fun isRunningInsideAuthorizedHost(): Boolean = false
    override fun getHostName(): String? = null
    override fun getAttachedTargetPackage(): String? = null
}
