package com.example.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import com.example.MainActivity
import com.example.R
import com.example.XkbApplication
import com.example.data.model.AudioParameters
import com.example.data.model.PresetType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

class FloatingOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var windowManager: WindowManager? = null

    private var bubbleView: View? = null
    private var panelView: View? = null

    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelParams: WindowManager.LayoutParams? = null

    private var isPanelExpanded = false
    private val settingsRepo by lazy { (application as XkbApplication).settingsRepository }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createFloatingBubble()
        createFloatingPanel()

        // Observe telemetry to animate mini meter in floating panel
        serviceScope.launch {
            VoiceEngineService.telemetryFlow.collect { telemetry ->
                updatePanelTelemetry(telemetry.outputLevelRms, telemetry.isLimiterEngaged, telemetry.isClippingDetected)
            }
        }

        _isOverlayRunning.value = true
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createFloatingBubble() {
        val size = dp(58)
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        bubbleParams = WindowManager.LayoutParams(
            size,
            size,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = dp(160)
        }

        val frame = FrameLayout(this).apply {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#0E0E14"))
                setStroke(dp(2), Color.parseColor("#FF2B44"))
            }
            background = bg
            elevation = dp(8).toFloat()
        }

        val icon = ImageView(this).apply {
            setImageResource(R.drawable.khaja_creator_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            val padding = dp(4)
            setPadding(padding, padding, padding, padding)
        }
        frame.addView(icon, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var hasMoved = false

        frame.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = bubbleParams?.x ?: 0
                    initialY = bubbleParams?.y ?: 0
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    hasMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        hasMoved = true
                        bubbleParams?.x = initialX + dx
                        bubbleParams?.y = initialY + dy
                        bubbleParams?.let { windowManager?.updateViewLayout(frame, it) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!hasMoved) {
                        // Tapped! Expand floating control panel
                        togglePanel()
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = frame
        windowManager?.addView(bubbleView, bubbleParams)
    }

    private var meterBar: ProgressBar? = null
    private var limiterLed: View? = null

    private fun createFloatingPanel() {
        val width = dp(330)
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        panelParams = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#141620"))
                setStroke(dp(1), Color.parseColor("#343A4D"))
            }
            background = bg
            setPadding(dp(14), dp(12), dp(14), dp(14))
            elevation = dp(16).toFloat()
        }

        // Header with Creator title and buttons
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val creatorIcon = ImageView(this).apply {
            setImageResource(R.drawable.khaja_creator_logo)
            val iconBg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FF2B44"))
            }
            background = iconBg
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        header.addView(creatorIcon, LinearLayout.LayoutParams(dp(28), dp(28)))

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        val titleText = TextView(this).apply {
            text = "XKB KHAJA AUTO VOICE"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val subText = TextView(this).apply {
            text = "Free Fire In-Game Overlay"
            setTextColor(Color.parseColor("#FF851B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        }
        titleCol.addView(titleText)
        titleCol.addView(subText)
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val btnMinimize = TextView(this).apply {
            text = "─"
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { togglePanel() }
        }
        val btnClose = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#EF4444"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { stopSelf() }
        }
        header.addView(btnMinimize)
        header.addView(btnClose)
        card.addView(header)

        // Master Audio ON/OFF switch button
        val masterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(6))
        }
        val btnMaster = TextView(this).apply {
            val isEnabled = settingsRepo.parameters.value.isMasterEnabled
            text = if (isEnabled) "⚡ MASTER AUDIO: LIVE" else "⏸ MASTER AUDIO: MUTED"
            setTextColor(if (isEnabled) Color.parseColor("#10B981") else Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            val bg = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(if (isEnabled) Color.parseColor("#1B3326") else Color.parseColor("#222530"))
                setStroke(dp(1), if (isEnabled) Color.parseColor("#10B981") else Color.parseColor("#3F475E"))
            }
            background = bg
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                val next = !settingsRepo.parameters.value.isMasterEnabled
                settingsRepo.setMasterEnabled(next)
                text = if (next) "⚡ MASTER AUDIO: LIVE" else "⏸ MASTER AUDIO: MUTED"
                setTextColor(if (next) Color.parseColor("#10B981") else Color.parseColor("#9CA3AF"))
                bg.setColor(if (next) Color.parseColor("#1B3326") else Color.parseColor("#222530"))
                bg.setStroke(dp(1), if (next) Color.parseColor("#10B981") else Color.parseColor("#3F475E"))
            }
        }
        masterRow.addView(btnMaster, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // Limiter LED
        val ledBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, 0, 0)
        }
        limiterLed = View(this).apply {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#374151"))
            }
            background = bg
        }
        val ledLabel = TextView(this).apply {
            text = "LIMITER"
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            setPadding(dp(4), 0, 0, 0)
        }
        ledBox.addView(limiterLed, LinearLayout.LayoutParams(dp(8), dp(8)))
        ledBox.addView(ledLabel)
        masterRow.addView(ledBox)
        card.addView(masterRow)

        // Presets Row
        val presetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(6))
        }
        val presets = listOf(
            PresetType.NORMAL to "NORM",
            PresetType.MEDIUM to "MED",
            PresetType.LOUD_AND_CLEAR to "LOUD",
            PresetType.EXTREME to "EXTREME"
        )
        val presetButtons = mutableListOf<TextView>()
        val currentPreset = settingsRepo.parameters.value.preset

        for ((p, label) in presets) {
            val btn = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                val isSelected = p == currentPreset
                setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#9CA3AF"))
                val bg = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(if (isSelected) Color.parseColor("#FF2B44") else Color.parseColor("#202330"))
                    if (p == PresetType.EXTREME && isSelected) {
                        setStroke(dp(1), Color.parseColor("#FFD700"))
                    }
                }
                background = bg
                setPadding(dp(4), dp(6), dp(4), dp(6))
                setOnClickListener {
                    settingsRepo.applyPreset(p)
                    for (b in presetButtons) {
                        val sel = b.tag == p
                        b.setTextColor(if (sel) Color.WHITE else Color.parseColor("#9CA3AF"))
                        (b.background as? GradientDrawable)?.setColor(if (sel) Color.parseColor("#FF2B44") else Color.parseColor("#202330"))
                    }
                }
                tag = p
            }
            presetButtons.add(btn)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            }
            presetsRow.addView(btn, lp)
        }
        card.addView(presetsRow)

        // Toggles row: BEAT ON/OFF, GHERR ON/OFF, VOICE ON/OFF
        val togglesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(4))
        }

        fun makeToggle(label: String, initial: Boolean, onToggle: (Boolean) -> Unit): TextView {
            return TextView(this).apply {
                var state = initial
                text = "$label: ${if (state) "ON" else "OFF"}"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(if (state) Color.parseColor("#00E5FF") else Color.parseColor("#6B7280"))
                val bg = GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(Color.parseColor("#1B1F2D"))
                }
                background = bg
                setPadding(dp(4), dp(4), dp(4), dp(4))
                setOnClickListener {
                    state = !state
                    onToggle(state)
                    text = "$label: ${if (state) "ON" else "OFF"}"
                    setTextColor(if (state) Color.parseColor("#00E5FF") else Color.parseColor("#6B7280"))
                }
            }
        }

        val toggleBeat = makeToggle("BEAT-BEAT", settingsRepo.parameters.value.isBeatEnabled) { settingsRepo.setBeatEnabled(it) }
        val toggleGherr = makeToggle("GHERR", settingsRepo.parameters.value.isGherrEnabled) { settingsRepo.setGherrEnabled(it) }
        val toggleVoice = makeToggle("VOICE", settingsRepo.parameters.value.isVoiceEnabled) { settingsRepo.setVoiceEnabled(it) }

        val toggleLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(2), 0, dp(2), 0)
        }
        togglesRow.addView(toggleBeat, toggleLp)
        togglesRow.addView(toggleGherr, toggleLp)
        togglesRow.addView(toggleVoice, toggleLp)
        card.addView(togglesRow)

        // Sliders: DJ Intensity & Beat Sensitivity
        fun addSlider(label: String, progressVal: Int, onProgress: (Float) -> Unit): SeekBar {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(2))
            }
            val lbl = TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#D1D5DB"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            }
            row.addView(lbl, LinearLayout.LayoutParams(dp(90), LinearLayout.LayoutParams.WRAP_CONTENT))

            val sb = SeekBar(this).apply {
                max = 100
                progress = progressVal
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(p0: SeekBar?, p1: Int, p2: Boolean) {
                        onProgress(p1 / 100f)
                    }
                    override fun onStartTrackingTouch(p0: SeekBar?) {}
                    override fun onStopTrackingTouch(p0: SeekBar?) {}
                })
            }
            row.addView(sb, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(row)
            return sb
        }

        val currentP = settingsRepo.parameters.value
        addSlider("DJ Gherr:", (currentP.djIntensity * 100).toInt()) {
            val updated = settingsRepo.parameters.value.copy(djIntensity = it)
            settingsRepo.updateParameters(updated)
        }
        addSlider("Beat Sens:", (currentP.beatSensitivity * 100).toInt()) {
            val updated = settingsRepo.parameters.value.copy(beatSensitivity = it)
            settingsRepo.updateParameters(updated)
        }
        addSlider("Voice Gain:", ((currentP.voiceGain / 2.0f) * 100).toInt()) {
            val gain = it * 2.0f
            val updated = settingsRepo.parameters.value.copy(voiceGain = gain)
            settingsRepo.updateParameters(updated)
        }

        // Live VU Meter bar
        meterBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            val bg = GradientDrawable().apply {
                cornerRadius = dp(3).toFloat()
                setColor(Color.parseColor("#222736"))
            }
            background = bg
        }
        card.addView(meterBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6)).apply {
            setMargins(0, dp(6), 0, dp(6))
        })

        // Footer with Open App button
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        val btnOpenApp = TextView(this).apply {
            text = "⚡ OPEN FULL APP / ROUTING"
            setTextColor(Color.parseColor("#FF2B44"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener {
                val launch = Intent(this@FloatingOverlayService, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                startActivity(launch)
                togglePanel()
            }
        }
        footer.addView(btnOpenApp)
        card.addView(footer)

        panelView = card
    }

    private fun togglePanel() {
        if (!isPanelExpanded) {
            // Expand panel
            try {
                windowManager?.addView(panelView, panelParams)
                bubbleView?.visibility = View.GONE
                isPanelExpanded = true
            } catch (e: Exception) {}
        } else {
            // Minimize panel back to bubble
            try {
                windowManager?.removeView(panelView)
                bubbleView?.visibility = View.VISIBLE
                isPanelExpanded = false
            } catch (e: Exception) {}
        }
    }

    private fun updatePanelTelemetry(rms: Float, isLimiter: Boolean, isClip: Boolean) {
        if (!isPanelExpanded) return
        meterBar?.progress = (rms * 100).toInt()

        val ledColor = when {
            isClip -> Color.parseColor("#EF4444")
            isLimiter -> Color.parseColor("#F59E0B")
            else -> Color.parseColor("#374151")
        }
        (limiterLed?.background as? GradientDrawable)?.setColor(ledColor)
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        _isOverlayRunning.value = false
        try {
            if (isPanelExpanded && panelView != null) {
                windowManager?.removeView(panelView)
            }
            if (bubbleView != null) {
                windowManager?.removeView(bubbleView)
            }
        } catch (e: Exception) {}
    }

    companion object {
        private val _isOverlayRunning = MutableStateFlow(false)
        val isOverlayRunning: StateFlow<Boolean> = _isOverlayRunning.asStateFlow()

        fun start(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
                return
            }
            val intent = Intent(context, FloatingOverlayService::class.java)
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingOverlayService::class.java)
            context.stopService(intent)
        }
    }
}
