package com.example.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.XkbApplication
import com.example.data.model.AudioParameters
import com.example.data.model.LiveAudioTelemetry
import com.example.data.model.PresetType
import com.example.data.repository.SettingsRepository
import com.example.dsp.AudioDspEngine
import com.example.dsp.AudioEngineRuntimeStatus
import com.example.xkb.permissions.PermissionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class VoiceEngineService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var dspEngine: AudioDspEngine

    @Volatile
    private var foregroundActive = false

    override fun onCreate() {
        super.onCreate()
        val app = application as? XkbApplication
        settingsRepository = app?.settingsRepository ?: SettingsRepository(this)
        val optimizer = app?.audioCompatibilityEngine?.hardwareOptimizer
        dspEngine = AudioDspEngine(this, optimizer)

        dspEngine.setTelemetryListener { telemetry ->
            _telemetryFlow.value = telemetry
        }

        dspEngine.setStatusListener { status ->
            _engineStatusFlow.value = status
            _isServiceRunning.value = status.isActive
        }

        serviceScope.launch {
            settingsRepository.parameters.collect { params ->
                dspEngine.updateParameters(params)
                if (foregroundActive) {
                    updateNotification(params)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForegroundService()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MASTER -> {
                val current = settingsRepository.parameters.value
                settingsRepository.setMasterEnabled(!current.isMasterEnabled)
                return START_STICKY
            }
            ACTION_SET_PRESET -> {
                val presetName = intent.getStringExtra(EXTRA_PRESET_NAME)
                if (presetName != null) {
                    runCatching {
                        val preset = PresetType.valueOf(presetName)
                        settingsRepository.applyPreset(preset)
                    }
                }
                return START_STICKY
            }
        }

        // Enforce runtime RECORD_AUDIO check before starting microphone foreground service
        if (!PermissionManager.isGranted(this, Manifest.permission.RECORD_AUDIO)) {
            val errorMsg = "Microphone permission (RECORD_AUDIO) is required before starting live DJ processing."
            Log.w(TAG, errorMsg)
            _engineStatusFlow.value = AudioEngineRuntimeStatus(
                isActive = false,
                audioSourceLabel = "Permission Required",
                lastError = errorMsg
            )
            _isServiceRunning.value = false
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()
        val initialParams = settingsRepository.parameters.value
        val notification = buildNotification(initialParams)

        val fgsStarted = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (se: SecurityException) {
            val msg = "Foreground mic service blocked by Android OS: ${se.message}"
            Log.e(TAG, msg, se)
            _engineStatusFlow.value = AudioEngineRuntimeStatus(
                isActive = false,
                audioSourceLabel = "Blocked",
                lastError = msg
            )
            false
        } catch (t: Throwable) {
            val msg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t is ForegroundServiceStartNotAllowedException) {
                "Android 12+ blocked starting microphone service from background. Open app and tap Start."
            } else {
                "Failed to enter foreground service: ${t.message ?: t::class.java.simpleName}"
            }
            Log.e(TAG, msg, t)
            _engineStatusFlow.value = AudioEngineRuntimeStatus(
                isActive = false,
                audioSourceLabel = "Error",
                lastError = msg
            )
            false
        }

        if (!fgsStarted) {
            foregroundActive = false
            _isServiceRunning.value = false
            stopSelf()
            return START_NOT_STICKY
        }

        foregroundActive = true
        val started = dspEngine.start()
        _isServiceRunning.value = started
        if (!started) {
            stopForegroundService()
            return START_NOT_STICKY
        }

        return START_STICKY
    }

    private fun stopForegroundService() {
        dspEngine.stop()
        foregroundActive = false
        _isServiceRunning.value = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        dspEngine.stop()
        foregroundActive = false
        _isServiceRunning.value = false
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "XKB DJ Voice Processing",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active live DJ speech processing for Free Fire"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(params: AudioParameters): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingLaunch = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, VoiceEngineService::class.java).apply {
            action = ACTION_STOP
        }
        val pendingStop = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = Intent(this, VoiceEngineService::class.java).apply {
            action = ACTION_TOGGLE_MASTER
        }
        val pendingToggle = PendingIntent.getService(
            this,
            2,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusText = if (params.isMasterEnabled) {
            "Active • [${params.preset.title}] • Live DJ Beat & Gherr"
        } else {
            "Muted • Processing Standby"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("XKB KHAJA AUTO VOICE")
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_launcher_master)
            .setContentIntent(pendingLaunch)
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_media_pause,
                if (params.isMasterEnabled) "Mute" else "Unmute",
                pendingToggle
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                pendingStop
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun updateNotification(params: AudioParameters) {
        if (!foregroundActive) return
        val canNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            PermissionManager.isGranted(this, Manifest.permission.POST_NOTIFICATIONS)
        if (!canNotify) return
        runCatching {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(NOTIFICATION_ID, buildNotification(params))
        }
    }

    companion object {
        private const val TAG = "VoiceEngineService"
        const val CHANNEL_ID = "xkb_voice_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.example.action.START"
        const val ACTION_STOP = "com.example.action.STOP"
        const val ACTION_TOGGLE_MASTER = "com.example.action.TOGGLE_MASTER"
        const val ACTION_SET_PRESET = "com.example.action.SET_PRESET"
        const val EXTRA_PRESET_NAME = "extra_preset_name"

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

        private val _telemetryFlow = MutableStateFlow(LiveAudioTelemetry())
        val telemetryFlow: StateFlow<LiveAudioTelemetry> = _telemetryFlow.asStateFlow()

        private val _engineStatusFlow = MutableStateFlow(AudioEngineRuntimeStatus())
        val engineStatusFlow: StateFlow<AudioEngineRuntimeStatus> = _engineStatusFlow.asStateFlow()

        fun startService(context: Context) {
            val intent = Intent(context, VoiceEngineService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { err ->
                Log.e(TAG, "Unable to start VoiceEngineService", err)
                _engineStatusFlow.value = AudioEngineRuntimeStatus(
                    isActive = false,
                    audioSourceLabel = "Start Failed",
                    lastError = err.message ?: err::class.java.simpleName
                )
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, VoiceEngineService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                context.startService(intent)
            }.onFailure {
                runCatching {
                    context.stopService(Intent(context, VoiceEngineService::class.java))
                }
            }
        }
    }
}
