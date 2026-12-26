package com.example.xkb.ipc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.RemoteCallbackList
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.xkb.dsp.DspParams
import com.example.xkb.hook.AudioHookEngine

/**
 * Non-exported AIDL bound + foreground audio engine service.
 * Enforces caller UID verification (same-UID authorized callers only — no unrestricted privileges).
 * Foreground microphone promotion happens only when live mic processing is started by the user.
 */
class XkbAudioEngineService : Service() {

    lateinit var engine: AudioHookEngine
        private set

    private val callbacks = RemoteCallbackList<IXkbEngineCallback>()
    @Volatile private var foregroundActive = false

    private val binder = object : IXkbAudioEngine.Stub() {

        private fun enforceAuthorizedCaller() {
            val callingUid = Binder.getCallingUid()
            if (callingUid != Process.myUid()) {
                throw SecurityException("Unauthorized IPC caller UID=$callingUid; expected ${Process.myUid()}")
            }
        }

        override fun startEngine(
            sampleRate: Int,
            channelCount: Int,
            frameSize: Int,
            useTestTone: Boolean
        ): Boolean {
            enforceAuthorizedCaller()
            if (!useTestTone) {
                promoteToForeground()
            }
            val started = engine.start(sampleRate, channelCount, frameSize, useTestTone)
            if (!started) {
                if (foregroundActive) demoteForeground()
                broadcastError(ERROR_INIT_FAILED, engine.getStatusSnapshot().lastError ?: "Start failed")
            }
            broadcastStatus()
            return started
        }

        override fun stopEngine() {
            enforceAuthorizedCaller()
            engine.stop()
            if (foregroundActive) {
                demoteForeground()
            }
            broadcastStatus()
        }

        override fun setDspEnabled(enabled: Boolean) {
            enforceAuthorizedCaller()
            engine.setDspEnabled(enabled)
            broadcastStatus()
        }

        override fun updateParameters(
            masterGain: Int,
            loudnessTrim: Int,
            bass: Int,
            presence: Int,
            treble: Int,
            saturation: Int,
            compressor: Int,
            noiseReduction: Int,
            bypass: Boolean
        ) {
            enforceAuthorizedCaller()
            engine.updateParameters(
                DspParams(
                    masterGain = masterGain,
                    loudnessTrim = loudnessTrim,
                    bass = bass,
                    presence = presence,
                    treble = treble,
                    saturation = saturation,
                    compressor = compressor,
                    noiseReduction = noiseReduction,
                    bypass = bypass
                )
            )
            broadcastStatus()
        }

        override fun getStatusJson(): String {
            enforceAuthorizedCaller()
            return engine.getStatusJson()
        }

        override fun getDiagnosticsLog(): String {
            enforceAuthorizedCaller()
            return engine.getDiagnosticsLog()
        }

        override fun ping(): Long {
            enforceAuthorizedCaller()
            return SystemClock.elapsedRealtime()
        }

        override fun registerCallback(callback: IXkbEngineCallback?) {
            enforceAuthorizedCaller()
            if (callback != null) callbacks.register(callback)
        }

        override fun unregisterCallback(callback: IXkbEngineCallback?) {
            enforceAuthorizedCaller()
            if (callback != null) callbacks.unregister(callback)
        }
    }

    override fun onCreate() {
        super.onCreate()
        engine = AudioHookEngine(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                engine.stop()
                demoteForeground()
                broadcastStatus()
                stopSelf()
            }
            ACTION_TOGGLE_BYPASS -> {
                val current = engine.getParams()
                engine.updateParameters(current.copy(bypass = !current.bypass))
                broadcastStatus()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        engine.shutdown()
        if (foregroundActive) demoteForeground()
        callbacks.kill()
        super.onDestroy()
    }

    private fun promoteToForeground() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foregroundActive = true
        } catch (t: Throwable) {
            foregroundActive = false
            broadcastError(ERROR_FOREGROUND_DENIED, t.message ?: "Foreground microphone start denied")
        }
    }

    private fun demoteForeground() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        foregroundActive = false
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, XkbAudioEngineService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val bypassIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, XkbAudioEngineService::class.java).apply { action = ACTION_TOGGLE_BYPASS },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText("Local owned-process DSP • No recording • No network")
            .setSmallIcon(R.drawable.ic_launcher_master)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, getString(R.string.notification_action_bypass), bypassIntent)
            .addAction(0, getString(R.string.notification_action_stop), stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun broadcastStatus() {
        val json = engine.getStatusJson()
        val count = callbacks.beginBroadcast()
        try {
            for (i in 0 until count) {
                try {
                    callbacks.getBroadcastItem(i).onStatusChanged(json)
                } catch (_: Throwable) {
                }
            }
        } finally {
            callbacks.finishBroadcast()
        }
    }

    private fun broadcastError(code: Int, message: String) {
        val count = callbacks.beginBroadcast()
        try {
            for (i in 0 until count) {
                try {
                    callbacks.getBroadcastItem(i).onError(code, message)
                } catch (_: Throwable) {
                }
            }
        } finally {
            callbacks.finishBroadcast()
        }
    }

    companion object {
        const val CHANNEL_ID = "xkb_audio_engine_channel"
        const val NOTIFICATION_ID = 2001
        const val ACTION_STOP = "com.example.xkb.ipc.ACTION_STOP"
        const val ACTION_TOGGLE_BYPASS = "com.example.xkb.ipc.ACTION_TOGGLE_BYPASS"
        const val ERROR_INIT_FAILED = 1001
        const val ERROR_FOREGROUND_DENIED = 1002
    }
}
