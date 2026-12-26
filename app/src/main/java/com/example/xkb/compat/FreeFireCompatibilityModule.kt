package com.example.xkb.compat

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.example.xkb.hardware.CpuArch
import com.example.xkb.hardware.HardwareCapabilityReport

enum class CompatStatus {
    COMPATIBLE_LIMITED_SANDBOX,
    TARGET_NOT_INSTALLED,
    UNSUPPORTED_ANDROID_VERSION,
    UNSUPPORTED_ABI
}

data class FreeFireVariantInfo(
    val packageName: String,
    val displayName: String,
    val installed: Boolean,
    val versionName: String?,
    val versionCode: Long
)

data class FreeFireCompatibilityReport(
    val status: CompatStatus,
    val primaryTargetPackage: String,
    val installedVariants: List<FreeFireVariantInfo>,
    val runtimeAndroidVersion: String,
    val runtimeSdkInt: Int,
    val primaryAbi: String,
    val hookEngineIsolated: Boolean,
    val antiCheatBypassAttempted: Boolean,
    val notes: List<String>
)

/**
 * Game-specific compatibility inspection module kept strictly separated from the core Hook Engine.
 * Supports Free Fire (com.dts.freefireth) and Free Fire MAX (com.dts.freefiremax) without
 * hardcoding assumptions about a single game version.
 * Never modifies game files, injects into the game process, or bypasses anti-cheat protections.
 */
object FreeFireCompatibilityModule {

    const val PKG_FREE_FIRE = "com.dts.freefireth"
    const val PKG_FREE_FIRE_MAX = "com.dts.freefiremax"
    const val MIN_SUPPORTED_SDK = Build.VERSION_CODES.Q // Android 10 (API 29)

    private val KNOWN_VARIANTS = listOf(
        PKG_FREE_FIRE to "Free Fire",
        PKG_FREE_FIRE_MAX to "Free Fire MAX"
    )

    private val SUPPORTED_ABIS = setOf(
        CpuArch.ARM64_V8A.abiName,
        CpuArch.ARMEABI_V7A.abiName,
        CpuArch.X86_64.abiName
    )

    fun inspect(
        context: Context,
        hardwareReport: HardwareCapabilityReport? = null,
        sdkIntOverride: Int = Build.VERSION.SDK_INT,
        primaryAbiOverride: String? = null
    ): FreeFireCompatibilityReport {
        val abi = primaryAbiOverride
            ?: hardwareReport?.cpu?.primaryArch?.abiName
            ?: Build.SUPPORTED_ABIS?.firstOrNull().orEmpty()

        val variants = KNOWN_VARIANTS.map { (pkg, name) ->
            queryPackage(context, pkg, name)
        }
        val anyInstalled = variants.any { it.installed }
        val activeTarget = variants.firstOrNull { it.installed }?.packageName ?: PKG_FREE_FIRE

        val notes = mutableListOf(
            "Core Hook Engine is decoupled from Free Fire version-specific internals.",
            "Zero anti-cheat bypasses, stealth injection, or game memory patching are implemented.",
            "On stock non-rooted Android 10–16, SELinux and UID isolation prevent injecting audio directly into Free Fire's private process; authorized testing uses owned-process streams or external TRRS/USB loopback routing."
        )

        val status = when {
            sdkIntOverride < MIN_SUPPORTED_SDK -> {
                notes.add("Android API $sdkIntOverride is below the supported minimum (API $MIN_SUPPORTED_SDK / Android 10).")
                CompatStatus.UNSUPPORTED_ANDROID_VERSION
            }
            abi.isNotBlank() && abi !in SUPPORTED_ABIS -> {
                notes.add("Primary ABI '$abi' is outside verified targets (arm64-v8a, armeabi-v7a, x86_64).")
                CompatStatus.UNSUPPORTED_ABI
            }
            !anyInstalled -> {
                notes.add("Neither Free Fire nor Free Fire MAX was detected (or package visibility is restricted).")
                CompatStatus.TARGET_NOT_INSTALLED
            }
            else -> {
                variants.filter { it.installed }.forEach { v ->
                    notes.add("Detected ${v.displayName} (${v.packageName}) version=${v.versionName ?: "unknown"} (code=${v.versionCode}) — no hardcoded offset assumptions applied.")
                }
                CompatStatus.COMPATIBLE_LIMITED_SANDBOX
            }
        }

        return FreeFireCompatibilityReport(
            status = status,
            primaryTargetPackage = activeTarget,
            installedVariants = variants,
            runtimeAndroidVersion = Build.VERSION.RELEASE.orEmpty(),
            runtimeSdkInt = sdkIntOverride,
            primaryAbi = abi,
            hookEngineIsolated = true,
            antiCheatBypassAttempted = false,
            notes = notes
        )
    }

    fun evaluateRuntimeCompatibility(sdkInt: Int, primaryAbi: String): CompatStatus {
        return when {
            sdkInt < MIN_SUPPORTED_SDK -> CompatStatus.UNSUPPORTED_ANDROID_VERSION
            primaryAbi !in SUPPORTED_ABIS -> CompatStatus.UNSUPPORTED_ABI
            else -> CompatStatus.COMPATIBLE_LIMITED_SANDBOX
        }
    }

    private fun queryPackage(context: Context, packageName: String, displayName: String): FreeFireVariantInfo {
        return try {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            val code = pi.longVersionCode
            FreeFireVariantInfo(packageName, displayName, true, pi.versionName, code)
        } catch (_: Throwable) {
            FreeFireVariantInfo(packageName, displayName, false, null, 0L)
        }
    }
}
