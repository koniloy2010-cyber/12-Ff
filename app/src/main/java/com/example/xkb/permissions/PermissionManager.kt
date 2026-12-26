package com.example.xkb.permissions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

enum class PermissionState(val label: String) {
    GRANTED("Granted"),
    DENIED("Denied"),
    SETTINGS_REQUIRED("System Setting Required"),
    NOT_REQUIRED_ON_API("Not Required on This API")
}

data class PermissionRequirement(
    val permission: String,
    val title: String,
    val state: PermissionState,
    val isRuntimePromptable: Boolean,
    val isSpecialSettings: Boolean,
    val rationale: String,
    val requiredFor: String
)

data class PermissionAuditReport(
    val items: List<PermissionRequirement>,
    val micReady: Boolean,
    val overlayReady: Boolean,
    val notificationsReady: Boolean
)

/**
 * Android 10–16 (API 29–36) least-privilege permission auditor and settings helper.
 * Never claims normal permissions bypass Android sandboxing or grant cross-app injection.
 */
object PermissionManager {

    fun audit(context: Context): PermissionAuditReport {
        val micGranted = isGranted(context, Manifest.permission.RECORD_AUDIO)
        val modifyAudioGranted = isGranted(context, Manifest.permission.MODIFY_AUDIO_SETTINGS)
        val fgsGranted = isGranted(context, Manifest.permission.FOREGROUND_SERVICE)

        val notificationsState = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> PermissionState.NOT_REQUIRED_ON_API
            isGranted(context, Manifest.permission.POST_NOTIFICATIONS) -> PermissionState.GRANTED
            else -> PermissionState.DENIED
        }

        val overlayGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }

        val fgsMicState = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> PermissionState.NOT_REQUIRED_ON_API
            isGranted(context, Manifest.permission.FOREGROUND_SERVICE_MICROPHONE) -> PermissionState.GRANTED
            else -> PermissionState.DENIED
        }

        val items = listOf(
            PermissionRequirement(
                permission = Manifest.permission.RECORD_AUDIO,
                title = "Microphone Access (RECORD_AUDIO)",
                state = if (micGranted) PermissionState.GRANTED else PermissionState.DENIED,
                isRuntimePromptable = !micGranted,
                isSpecialSettings = false,
                rationale = "Required to capture your own live voice for real-time local DSP processing and input route tests.",
                requiredFor = "Live DSP, Mic Diagnostics, Loopback Test"
            ),
            PermissionRequirement(
                permission = Manifest.permission.SYSTEM_ALERT_WINDOW,
                title = "Floating Overlay (Display Over Other Apps)",
                state = if (overlayGranted) PermissionState.GRANTED else PermissionState.SETTINGS_REQUIRED,
                isRuntimePromptable = false,
                isSpecialSettings = true,
                rationale = "User-enabled system setting to display the draggable DJ control panel over Free Fire. Does NOT bypass microphone restrictions or inject audio into other apps.",
                requiredFor = "Floating Free Fire Control Panel"
            ),
            PermissionRequirement(
                permission = Manifest.permission.POST_NOTIFICATIONS,
                title = "Notifications (POST_NOTIFICATIONS)",
                state = notificationsState,
                isRuntimePromptable = notificationsState == PermissionState.DENIED,
                isSpecialSettings = false,
                rationale = "Recommended on Android 13+ so the active foreground microphone service displays ongoing controls and a Stop action.",
                requiredFor = "Foreground Service Controls (API 33+)"
            ),
            PermissionRequirement(
                permission = Manifest.permission.FOREGROUND_SERVICE_MICROPHONE,
                title = "Foreground Mic Service Type",
                state = fgsMicState,
                isRuntimePromptable = false,
                isSpecialSettings = false,
                rationale = "Required on Android 14–16 for user-initiated background microphone processing. Declared in AndroidManifest.xml.",
                requiredFor = "Background Audio Processing (API 34+)"
            ),
            PermissionRequirement(
                permission = Manifest.permission.MODIFY_AUDIO_SETTINGS,
                title = "Audio Route Settings",
                state = if (modifyAudioGranted && fgsGranted) PermissionState.GRANTED else PermissionState.DENIED,
                isRuntimePromptable = false,
                isSpecialSettings = false,
                rationale = "Install-time permission for standard audio focus and routing inspection.",
                requiredFor = "Audio Focus & Device Routing"
            )
        )

        return PermissionAuditReport(
            items = items,
            micReady = micGranted,
            overlayReady = overlayGranted,
            notificationsReady = notificationsState == PermissionState.GRANTED ||
                notificationsState == PermissionState.NOT_REQUIRED_ON_API
        )
    }

    fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun requiredRuntimePermissionsForEngine(): Array<String> {
        val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    fun createAppDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun createOverlaySettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun createNotificationSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}
