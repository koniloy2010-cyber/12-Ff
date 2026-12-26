package com.example.xkb.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.example.xkb.compat.FreeFireCompatibilityModule
import com.example.xkb.compat.FreeFireCompatibilityReport
import com.example.xkb.diag.DiagRingLogger
import com.example.xkb.dsp.NativeDspBridge
import com.example.xkb.hardware.HardwareCapabilityReport
import com.example.xkb.hardware.HardwareOptimizer
import com.example.xkb.hardware.OptimizationProfile
import com.example.xkb.hook.NativeHookRuntimeBridge
import com.example.xkb.permissions.PermissionAuditReport
import com.example.xkb.permissions.PermissionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.sin

enum class RouteSupportLevel(val label: String) {
    SUPPORTED("Supported"),
    HARDWARE_REQUIRED("Hardware Required"),
    SYSTEM_RESTRICTED("System Restricted"),
    UNSUPPORTED("Unsupported")
}

data class AudioDeviceSummary(
    val id: Int,
    val name: String,
    val typeCode: Int,
    val typeLabel: String,
    val isInput: Boolean,
    val isOutput: Boolean,
    val sampleRates: List<Int>,
    val channelCounts: List<Int>,
    val supportsPcm16: Boolean,
    val supportsPcmFloat: Boolean
)

data class RouteCompatibilityEntry(
    val id: String,
    val title: String,
    val supportLevel: RouteSupportLevel,
    val requirementCategory: String,
    val detail: String,
    val recommendation: String
)

data class AudioHalCapabilities(
    val propertyOutputSampleRateHz: Int,
    val propertyFramesPerBuffer: Int,
    val supportsUnprocessedSource: Boolean,
    val supportsMicNearUltrasound: Boolean,
    val supportedInputRatesHz: List<Int>,
    val supportedOutputRatesHz: List<Int>,
    val inputMonoPcm16Supported: Boolean,
    val inputMonoFloatSupported: Boolean,
    val inputStereoPcm16Supported: Boolean,
    val outputMonoPcm16Supported: Boolean,
    val outputMonoFloatSupported: Boolean,
    val aaudioSymbolAvailable: Boolean,
    val openSlEsSymbolAvailable: Boolean,
    val nativeLibraryLoaded: Boolean,
    val recommendedApi: String
)

data class AudioSelfTestResult(
    val testName: String,
    val passed: Boolean,
    val measuredLatencyMicros: Long,
    val detail: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class AudioCompatibilityReport(
    val generatedAtMs: Long,
    val permissions: PermissionAuditReport,
    val hal: AudioHalCapabilities,
    val inputDevices: List<AudioDeviceSummary>,
    val outputDevices: List<AudioDeviceSummary>,
    val routes: List<RouteCompatibilityEntry>,
    val hardware: HardwareCapabilityReport?,
    val optimizationProfile: OptimizationProfile,
    val freeFireCompat: FreeFireCompatibilityReport,
    val hasWiredHeadset: Boolean,
    val hasUsbAudio: Boolean,
    val hasBluetoothAudio: Boolean,
    val limitations: List<String>
)

/**
 * Unified, modular Android audio compatibility, device discovery, and routing diagnostic engine.
 *
 * Replaces ad-hoc checks scattered in UI code with real AudioManager, AudioDeviceCallback,
 * AudioRecord, AudioTrack, HardwareOptimizer, PermissionManager, and native probe inspection.
 * Strictly zero fake pass indicators and zero anti-cheat bypasses or virtual-mic deception.
 */
class AudioCompatibilityEngine(
    private val context: Context,
    val logger: DiagRingLogger = DiagRingLogger(capacity = 80)
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    val hardwareOptimizer = HardwareOptimizer(appContext, logger)

    private val _reportFlow = MutableStateFlow<AudioCompatibilityReport?>(null)
    val reportFlow: StateFlow<AudioCompatibilityReport?> = _reportFlow.asStateFlow()

    private val _lastInputTestFlow = MutableStateFlow<AudioSelfTestResult?>(null)
    val lastInputTestFlow: StateFlow<AudioSelfTestResult?> = _lastInputTestFlow.asStateFlow()

    private val _lastOutputTestFlow = MutableStateFlow<AudioSelfTestResult?>(null)
    val lastOutputTestFlow: StateFlow<AudioSelfTestResult?> = _lastOutputTestFlow.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var deviceCallbackRegistered = false
    private var onDevicesChangedListener: (() -> Unit)? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            logger.log("ROUTE", "Audio device added count=${addedDevices.size}; refreshing diagnostics")
            refreshDiagnostics()
            onDevicesChangedListener?.invoke()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            logger.log("ROUTE", "Audio device removed count=${removedDevices.size}; refreshing diagnostics")
            refreshDiagnostics()
            onDevicesChangedListener?.invoke()
        }
    }

    fun startMonitoring(onChanged: (() -> Unit)? = null) {
        onDevicesChangedListener = onChanged
        val am = audioManager
        if (!deviceCallbackRegistered && am != null) {
            runCatching {
                am.registerAudioDeviceCallback(deviceCallback, mainHandler)
                deviceCallbackRegistered = true
                logger.log("ROUTE", "AudioDeviceCallback registered")
            }.onFailure {
                logger.log("WARN", "Failed to register AudioDeviceCallback: ${it.message}")
            }
        }
        hardwareOptimizer.startThermalMonitoring {
            refreshDiagnostics()
        }
    }

    fun stopMonitoring() {
        onDevicesChangedListener = null
        val am = audioManager
        if (deviceCallbackRegistered && am != null) {
            runCatching {
                am.unregisterAudioDeviceCallback(deviceCallback)
            }
            deviceCallbackRegistered = false
            logger.log("ROUTE", "AudioDeviceCallback unregistered")
        }
        hardwareOptimizer.stopThermalMonitoring()
    }

    fun refreshDiagnostics(): AudioCompatibilityReport {
        val permissions = PermissionManager.audit(appContext)
        val profile = hardwareOptimizer.refreshAndOptimize()
        val hwReport = hardwareOptimizer.lastReport()
        val ffCompat = FreeFireCompatibilityModule.inspect(appContext, hwReport)
        val hal = probeAudioHal()
        val inputs = enumerateDevices(AudioManager.GET_DEVICES_INPUTS)
        val outputs = enumerateDevices(AudioManager.GET_DEVICES_OUTPUTS)

        val hasWired = outputs.any {
            it.typeCode == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.typeCode == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        }
        val hasUsb = outputs.any {
            it.typeCode == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.typeCode == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.typeCode == AudioDeviceInfo.TYPE_USB_ACCESSORY
        } || inputs.any {
            it.typeCode == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.typeCode == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val hasBt = outputs.any {
            it.typeCode == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.typeCode == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.typeCode == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }

        val routes = buildRouteMatrix(
            micGranted = permissions.micReady,
            hasWired = hasWired,
            hasUsb = hasUsb,
            hasBt = hasBt,
            hal = hal,
            freeFirePkg = ffCompat.primaryTargetPackage
        )

        val limitations = buildList {
            add("Android 10–16 SELinux & UID sandboxing blocks third-party software from injecting virtual microphone audio directly into Free Fire's private AudioRecord.")
            add("Overlay permission (SYSTEM_ALERT_WINDOW) only renders floating UI controls and does NOT bypass microphone or routing restrictions.")
            if (!hal.nativeLibraryLoaded) {
                add("Native C++ NDK library (libxkb_dsp_engine.so) was not compiled in this environment; running verified Kotlin DSP fallback.")
            }
            if (!hasWired && !hasUsb) {
                add("Built-in speaker output risks acoustic feedback during live monitoring; connect wired headphones, TRRS splitter, or USB audio interface.")
            }
            if (hasBt) {
                add("Bluetooth SCO/A2DP adds higher audio latency (typically 80–250ms) and may drop call audio to narrowband mono (8–16kHz).")
            }
        }

        val report = AudioCompatibilityReport(
            generatedAtMs = System.currentTimeMillis(),
            permissions = permissions,
            hal = hal,
            inputDevices = inputs,
            outputDevices = outputs,
            routes = routes,
            hardware = hwReport,
            optimizationProfile = profile,
            freeFireCompat = ffCompat,
            hasWiredHeadset = hasWired,
            hasUsbAudio = hasUsb,
            hasBluetoothAudio = hasBt,
            limitations = limitations
        )
        _reportFlow.value = report
        logger.log(
            "DIAG",
            "Refreshed in=${inputs.size} out=${outputs.size} sr=${hal.propertyOutputSampleRateHz}Hz buf=${hal.propertyFramesPerBuffer} mode=${profile.mode.name}"
        )
        return report
    }

    fun enumerateDevices(flag: Int): List<AudioDeviceSummary> {
        val devs = audioManager?.getDevices(flag) ?: return emptyList()
        return devs.map { d ->
            val encodings = d.encodings
            val supports16 = encodings.isEmpty() || encodings.contains(AudioFormat.ENCODING_PCM_16BIT)
            val supportsFloat = encodings.contains(AudioFormat.ENCODING_PCM_FLOAT)
            AudioDeviceSummary(
                id = d.id,
                name = d.productName?.toString().orEmpty().ifBlank { deviceTypeLabel(d.type) },
                typeCode = d.type,
                typeLabel = deviceTypeLabel(d.type),
                isInput = d.isSource,
                isOutput = d.isSink,
                sampleRates = d.sampleRates.toList().sorted(),
                channelCounts = d.channelCounts.toList().sorted(),
                supportsPcm16 = supports16,
                supportsPcmFloat = supportsFloat
            )
        }
    }

    fun probeAudioHal(): AudioHalCapabilities {
        val propSr = audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48000
        val propBuf = audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 256
        val unprocessed = audioManager?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val nearUltrasound = audioManager?.getProperty(AudioManager.PROPERTY_SUPPORT_MIC_NEAR_ULTRASOUND) == "true"

        val candidateRates = listOf(16000, 32000, 44100, 48000)
        val inputRates = candidateRates.filter {
            AudioRecord.getMinBufferSize(it, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) > 0
        }
        val outputRates = candidateRates.filter {
            AudioTrack.getMinBufferSize(it, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) > 0
        }

        val testSr = if (propSr in inputRates) propSr else inputRates.lastOrNull() ?: 44100
        val inMono16 = AudioRecord.getMinBufferSize(testSr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) > 0
        val inMonoFloat = runCatching {
            AudioRecord.getMinBufferSize(testSr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT) > 0
        }.getOrDefault(false)
        val inStereo16 = AudioRecord.getMinBufferSize(testSr, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT) > 0
        val outMono16 = AudioTrack.getMinBufferSize(testSr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) > 0
        val outMonoFloat = runCatching {
            AudioTrack.getMinBufferSize(testSr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT) > 0
        }.getOrDefault(false)

        val nativeProbe = NativeDspBridge.probeAudioApisSafe()
        val recommendedApi = when {
            nativeProbe.nativeLibraryLoaded && nativeProbe.aaudioSymbolFound -> "AAudio (Native) / AudioRecord"
            nativeProbe.nativeLibraryLoaded && nativeProbe.openSlSymbolFound -> "OpenSL ES (Native) / AudioRecord"
            inMonoFloat && outMonoFloat -> "AudioRecord / AudioTrack (PCM Float Low-Latency)"
            inMono16 && outMono16 -> "AudioRecord / AudioTrack (PCM 16-bit)"
            else -> "Unavailable"
        }

        return AudioHalCapabilities(
            propertyOutputSampleRateHz = propSr,
            propertyFramesPerBuffer = propBuf,
            supportsUnprocessedSource = unprocessed,
            supportsMicNearUltrasound = nearUltrasound,
            supportedInputRatesHz = inputRates,
            supportedOutputRatesHz = outputRates,
            inputMonoPcm16Supported = inMono16,
            inputMonoFloatSupported = inMonoFloat,
            inputStereoPcm16Supported = inStereo16,
            outputMonoPcm16Supported = outMono16,
            outputMonoFloatSupported = outMonoFloat,
            aaudioSymbolAvailable = nativeProbe.aaudioSymbolFound,
            openSlEsSymbolAvailable = nativeProbe.openSlSymbolFound,
            nativeLibraryLoaded = nativeProbe.nativeLibraryLoaded,
            recommendedApi = recommendedApi
        )
    }

    /**
     * Real input-route probe using AudioRecord (never fakes success).
     * Reads one short frame to measure real initialization + capture latency.
     */
    @SuppressLint("MissingPermission")
    fun runInputRouteSelfTest(): AudioSelfTestResult {
        if (!PermissionManager.isGranted(appContext, android.Manifest.permission.RECORD_AUDIO)) {
            val res = AudioSelfTestResult(
                testName = "Input Route (AudioRecord)",
                passed = false,
                measuredLatencyMicros = 0L,
                detail = "RECORD_AUDIO permission denied. Grant Microphone access to test live capture."
            )
            _lastInputTestFlow.value = res
            return res
        }

        val sr = hardwareOptimizer.currentProfile().recommendedSampleRateHz.coerceIn(16000, 48000)
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            val res = AudioSelfTestResult(
                testName = "Input Route (AudioRecord)",
                passed = false,
                measuredLatencyMicros = 0L,
                detail = "AudioRecord.getMinBufferSize failed ($minBuf) at ${sr}Hz."
            )
            _lastInputTestFlow.value = res
            return res
        }

        var record: AudioRecord? = null
        val res = try {
            val startNs = System.nanoTime()
            record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sr,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, 2048)
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                record = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sr,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, 2048)
                )
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                AudioSelfTestResult(
                    testName = "Input Route (AudioRecord)",
                    passed = false,
                    measuredLatencyMicros = 0L,
                    detail = "AudioRecord failed to initialize (microphone may be held by another app/call)."
                )
            } else {
                val frame = ShortArray(256)
                record.startRecording()
                val read = record.read(frame, 0, frame.size)
                val elapsedUs = (System.nanoTime() - startNs) / 1000L
                val passed = read > 0
                val srcName = if (record.audioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION) "VOICE_COMMUNICATION" else "MIC"
                AudioSelfTestResult(
                    testName = "Input Route (AudioRecord)",
                    passed = passed,
                    measuredLatencyMicros = elapsedUs,
                    detail = if (passed) {
                        "Captured $read samples at ${sr}Hz ($srcName, session=${record.audioSessionId}, init+read=${elapsedUs / 1000.0}ms)."
                    } else {
                        "AudioRecord.read returned error code $read."
                    }
                )
            }
        } catch (se: SecurityException) {
            AudioSelfTestResult("Input Route (AudioRecord)", false, 0L, "SecurityException: ${se.message}")
        } catch (t: Throwable) {
            AudioSelfTestResult("Input Route (AudioRecord)", false, 0L, "Failure: ${t.message ?: t::class.java.simpleName}")
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
        }

        logger.log("TEST", "InputTest passed=${res.passed} ${res.detail}")
        _lastInputTestFlow.value = res
        return res
    }

    /**
     * Real output-route probe using AudioTrack (plays a gentle 120ms 440Hz confirmation tone).
     */
    fun runOutputRouteSelfTest(): AudioSelfTestResult {
        val sr = hardwareOptimizer.currentProfile().recommendedSampleRateHz.coerceIn(16000, 48000)
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            val res = AudioSelfTestResult(
                testName = "Output Route (AudioTrack)",
                passed = false,
                measuredLatencyMicros = 0L,
                detail = "AudioTrack.getMinBufferSize failed ($minBuf) at ${sr}Hz."
            )
            _lastOutputTestFlow.value = res
            return res
        }

        var track: AudioTrack? = null
        val res = try {
            val sampleCount = (sr * 0.12).toInt()
            val tone = ShortArray(sampleCount)
            for (i in 0 until sampleCount) {
                val env = (1.0 - i.toDouble() / sampleCount)
                tone[i] = (sin(2.0 * PI * 440.0 * i / sr) * env * 6000.0).toInt().toShort()
            }

            val startNs = System.nanoTime()
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, sampleCount * 2))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                AudioSelfTestResult(
                    testName = "Output Route (AudioTrack)",
                    passed = false,
                    measuredLatencyMicros = 0L,
                    detail = "AudioTrack failed to initialize."
                )
            } else {
                track.play()
                val written = track.write(tone, 0, tone.size)
                val elapsedUs = (System.nanoTime() - startNs) / 1000L
                val passed = written > 0
                AudioSelfTestResult(
                    testName = "Output Route (AudioTrack)",
                    passed = passed,
                    measuredLatencyMicros = elapsedUs,
                    detail = if (passed) {
                        "Wrote $written samples (440Hz tone) at ${sr}Hz (session=${track.audioSessionId}, write=${elapsedUs / 1000.0}ms)."
                    } else {
                        "AudioTrack.write returned error code $written."
                    }
                )
            }
        } catch (t: Throwable) {
            AudioSelfTestResult("Output Route (AudioTrack)", false, 0L, "Failure: ${t.message ?: t::class.java.simpleName}")
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }

        logger.log("TEST", "OutputTest passed=${res.passed} ${res.detail}")
        _lastOutputTestFlow.value = res
        return res
    }

    fun getNativeRuntimeStatusSummary(): String {
        return NativeHookRuntimeBridge.getRuntimeStatusJsonSafe()
            ?: "Native runtime offline (Kotlin DSP/hook fallback active)"
    }

    companion object {
        fun buildRouteMatrix(
            micGranted: Boolean,
            hasWired: Boolean,
            hasUsb: Boolean,
            hasBt: Boolean,
            hal: AudioHalCapabilities,
            freeFirePkg: String
        ): List<RouteCompatibilityEntry> {
            return listOf(
                RouteCompatibilityEntry(
                    id = "local_dsp_capture",
                    title = "Local Mic Capture → 3-Layer DSP",
                    supportLevel = when {
                        !hal.inputMonoPcm16Supported -> RouteSupportLevel.UNSUPPORTED
                        micGranted -> RouteSupportLevel.SUPPORTED
                        else -> RouteSupportLevel.SYSTEM_RESTRICTED
                    },
                    requirementCategory = "Standard Android Permissions",
                    detail = if (micGranted) {
                        "Own-process AudioRecord (${hal.supportedInputRatesHz.joinToString("/")} Hz) processes your voice locally with Gherr-Gherr & speech-synced beat."
                    } else {
                        "Requires user-granted RECORD_AUDIO permission."
                    },
                    recommendation = if (micGranted) "Ready for live monitoring & hardware loopback." else "Tap Grant on Microphone permission."
                ),
                RouteCompatibilityEntry(
                    id = "wired_monitoring",
                    title = "Wired Headset Monitoring (3.5mm)",
                    supportLevel = if (hasWired) RouteSupportLevel.SUPPORTED else RouteSupportLevel.HARDWARE_REQUIRED,
                    requirementCategory = "Supported External Hardware",
                    detail = if (hasWired) {
                        "Wired headset detected. Low-latency local voice monitoring active with reduced feedback risk."
                    } else {
                        "No wired 3.5mm headset currently connected."
                    },
                    recommendation = "Connect wired earphones to avoid speaker-to-mic feedback loops."
                ),
                RouteCompatibilityEntry(
                    id = "trrs_loopback",
                    title = "TRRS Splitter Hardware Loopback → Free Fire",
                    supportLevel = RouteSupportLevel.HARDWARE_REQUIRED,
                    requirementCategory = "Supported External Hardware",
                    detail = "Android allows processed audio to reach Free Fire voice chat physically via an external TRRS Y-splitter/audio attenuator routing headphone-out into mic-in (verify levels carefully).",
                    recommendation = "Use a dedicated TRRS loopback cable or attenuator; confirm clarity with a squadmate before matches."
                ),
                RouteCompatibilityEntry(
                    id = "usb_audio",
                    title = "USB-C / OTG Audio Interface",
                    supportLevel = if (hasUsb) RouteSupportLevel.SUPPORTED else RouteSupportLevel.HARDWARE_REQUIRED,
                    requirementCategory = "Supported External Hardware",
                    detail = if (hasUsb) {
                        "USB audio device detected. Suitable for low-latency monitoring or dual-device streaming/loopback routing."
                    } else {
                        "No USB audio interface or sound card connected."
                    },
                    recommendation = "Optional USB-C audio interface gives cleaner signal and lower noise than analog splitters."
                ),
                RouteCompatibilityEntry(
                    id = "bluetooth_audio",
                    title = "Bluetooth Headset (A2DP / SCO)",
                    supportLevel = if (hasBt) RouteSupportLevel.SYSTEM_RESTRICTED else RouteSupportLevel.HARDWARE_REQUIRED,
                    requirementCategory = "User-Enabled System Setting / Hardware",
                    detail = if (hasBt) {
                        "Bluetooth audio connected. Android SCO call routing adds ~80–250ms latency and narrowband mono limits; A2DP cannot capture mic simultaneously."
                    } else {
                        "No Bluetooth headset connected."
                    },
                    recommendation = "Avoid Bluetooth for real-time DJ feedback; use wired or USB-C audio for lowest latency."
                ),
                RouteCompatibilityEntry(
                    id = "direct_sw_virtual_mic",
                    title = "Direct Software Virtual Mic into $freeFirePkg",
                    supportLevel = RouteSupportLevel.SYSTEM_RESTRICTED,
                    requirementCategory = "OEM / Root / OS Sandbox Restriction",
                    detail = "Android 10–16 SELinux, UID isolation, and Free Fire's audio architecture block unprivileged apps from replacing another app's AudioRecord stream in software.",
                    recommendation = "Not achievable without OEM system integration or privileged OS routing; use hardware loopback or solo monitoring."
                )
            )
        }

        fun deviceTypeLabel(type: Int): String = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in Mic"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in Speaker"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset (Mic + Out)"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB Audio Device"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset"
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB Audio Accessory"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO (Voice)"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP (Media)"
            AudioDeviceInfo.TYPE_TELEPHONY -> "Telephony"
            AudioDeviceInfo.TYPE_FM -> "FM"
            AudioDeviceInfo.TYPE_AUX_LINE -> "AUX Line"
            else -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                    "BLE Audio Headset"
                } else {
                    "Audio Device (#$type)"
                }
            }
        }
    }
}
