package com.example.dsp

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import com.example.data.model.AudioParameters
import com.example.data.model.LiveAudioTelemetry
import com.example.data.model.PresetType
import com.example.xkb.dsp.NativeDspBridge
import com.example.xkb.hardware.HardwareOptimizer
import com.example.xkb.hardware.PerformanceMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

data class AudioEngineRuntimeStatus(
    val isActive: Boolean = false,
    val sampleRate: Int = 0,
    val frameSize: Int = 0,
    val audioSessionId: Int = -1,
    val audioSourceLabel: String = "Idle",
    val lastLatencyMicros: Long = 0L,
    val peakLatencyMicros: Long = 0L,
    val optimizationMode: PerformanceMode = PerformanceMode.BALANCED,
    val nativeLibraryLoaded: Boolean = false,
    val dspBackendLabel: String = "Kotlin 3-Layer DSP",
    val lastError: String? = null
)

data class BiquadCoefficients(
    val b0: Float,
    val b1: Float,
    val b2: Float,
    val a1: Float,
    val a2: Float
) {
    companion object {
        fun highPass(cutoffHz: Float, sampleRateHz: Int, q: Float = 0.7071f): BiquadCoefficients {
            val sr = max(8000, sampleRateHz).toFloat()
            val clampedCutoff = cutoffHz.coerceIn(20f, sr * 0.45f)
            val w0 = (2.0f * PI.toFloat() * clampedCutoff) / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0f * q)
            val a0 = 1.0f + alpha
            return BiquadCoefficients(
                b0 = ((1.0f + cosW0) / 2.0f) / a0,
                b1 = (-(1.0f + cosW0)) / a0,
                b2 = ((1.0f + cosW0) / 2.0f) / a0,
                a1 = (-2.0f * cosW0) / a0,
                a2 = (1.0f - alpha) / a0
            )
        }

        fun peakingEq(
            centerHz: Float,
            gainDb: Float,
            sampleRateHz: Int,
            q: Float = 1.2f
        ): BiquadCoefficients {
            val sr = max(8000, sampleRateHz).toFloat()
            val clampedCenter = centerHz.coerceIn(40f, sr * 0.45f)
            val amp = exp((gainDb / 40.0f) * ln(10.0f))
            val w0 = (2.0f * PI.toFloat() * clampedCenter) / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0f * q)
            val a0 = 1.0f + alpha / amp
            return BiquadCoefficients(
                b0 = (1.0f + alpha * amp) / a0,
                b1 = (-2.0f * cosW0) / a0,
                b2 = (1.0f - alpha * amp) / a0,
                a1 = (-2.0f * cosW0) / a0,
                a2 = (1.0f - alpha / amp) / a0
            )
        }
    }
}

/**
 * Upgraded real-time 3-layer DJ voice DSP engine:
 *  - Layer A: Original Live Voice (80Hz HPF + presence EQ + intelligibility priority)
 *  - Layer B: DJ Gherr-Gherr (subharmonic resonant rumble + soft saturation + sidechain ducking)
 *  - Layer C: Speech-Synchronized Beat-Beat (vocal onset 808-style kick pulse)
 *
 * Key repairs vs. legacy version:
 *  - Cached biquad coefficients (zero sin/cos/exp/ln recomputation per audio frame)
 *  - Pre-allocated silence buffer (zero per-frame allocations when muted)
 *  - Safe stop() with workerThread.join(450L) to prevent overlapping hardware handles
 *  - Adaptive sample rate & frame size from AudioManager + HardwareOptimizer profile
 *  - AudioFocusRequest lifecycle + truthful latency, session ID, and error status telemetry
 */
class AudioDspEngine(
    private val context: Context,
    private val hardwareOptimizer: HardwareOptimizer? = null
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val isRunning = AtomicBoolean(false)

    @Volatile
    private var workerThread: Thread? = null

    private val currentParams = AtomicReference(AudioParameters())
    private val statusRef = AtomicReference(
        AudioEngineRuntimeStatus(nativeLibraryLoaded = NativeDspBridge.isLoaded)
    )

    @Volatile
    private var telemetryListener: ((LiveAudioTelemetry) -> Unit)? = null

    @Volatile
    private var statusListener: ((AudioEngineRuntimeStatus) -> Unit)? = null

    private var sampleRate = 48000
    private var frameSize = 256
    private var bufferSizeInBytes = 0
    private var autoGainReduction = 1.0f
    private var activeFocusRequest: AudioFocusRequest? = null

    fun setTelemetryListener(listener: ((LiveAudioTelemetry) -> Unit)?) {
        this.telemetryListener = listener
    }

    fun setStatusListener(listener: ((AudioEngineRuntimeStatus) -> Unit)?) {
        this.statusListener = listener
        listener?.invoke(statusRef.get())
    }

    fun currentStatus(): AudioEngineRuntimeStatus = statusRef.get()

    fun updateParameters(params: AudioParameters) {
        currentParams.set(params)
    }

    fun start(): Boolean {
        if (isRunning.get()) return true

        // Ensure any previous worker has exited cleanly before opening audio hardware again
        val previous = workerThread
        if (previous != null && previous.isAlive) {
            runCatching { previous.join(450L) }
        }

        val profile = hardwareOptimizer?.refreshAndOptimize()
            ?: HardwareOptimizer.defaultBalancedProfile()

        sampleRate = resolveOptimalSampleRate(profile.recommendedSampleRateHz)
        val minRecordBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minRecordBuf <= 0) {
            val msg = "AudioRecord.getMinBufferSize failed ($minRecordBuf) at ${sampleRate}Hz."
            Log.e(TAG, msg)
            publishStatus(
                AudioEngineRuntimeStatus(
                    isActive = false,
                    sampleRate = sampleRate,
                    optimizationMode = profile.mode,
                    nativeLibraryLoaded = NativeDspBridge.isLoaded,
                    lastError = msg
                )
            )
            return false
        }

        frameSize = profile.recommendedFrameSize.coerceIn(128, 1024)
        bufferSizeInBytes = max(minRecordBuf, frameSize * 4)
        autoGainReduction = 1.0f

        isRunning.set(true)
        publishStatus(
            AudioEngineRuntimeStatus(
                isActive = true,
                sampleRate = sampleRate,
                frameSize = frameSize,
                audioSourceLabel = "Initializing...",
                optimizationMode = profile.mode,
                nativeLibraryLoaded = NativeDspBridge.isLoaded,
                dspBackendLabel = if (NativeDspBridge.isLoaded) {
                    "Kotlin 3-Layer DSP (Native Probe Ready)"
                } else {
                    "Kotlin 3-Layer DSP"
                },
                lastError = null
            )
        )

        val thread = Thread(
            { runAudioLoop(profile.mode, profile.telemetrySampleIntervalFrames, profile.threadPriorityOffset) },
            "XkbDspAudioThread"
        )
        thread.priority = Thread.MAX_PRIORITY
        workerThread = thread
        thread.start()
        return true
    }

    fun stop() {
        isRunning.set(false)
        val thread = workerThread
        if (thread != null) {
            thread.interrupt()
            if (Thread.currentThread() != thread) {
                runCatching { thread.join(450L) }
            }
        }
        workerThread = null
        abandonAudioFocus()
        val prev = statusRef.get()
        publishStatus(
            prev.copy(
                isActive = false,
                audioSessionId = -1,
                audioSourceLabel = "Stopped"
            )
        )
    }

    fun isActive(): Boolean = isRunning.get()

    private fun publishStatus(status: AudioEngineRuntimeStatus) {
        statusRef.set(status)
        statusListener?.invoke(status)
    }

    private fun resolveOptimalSampleRate(preferredHz: Int): Int {
        val hwRate = audioManager
            ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull()
        val orderedCandidates = buildList {
            if (hwRate != null && hwRate in 16000..48000) add(hwRate)
            if (preferredHz in 16000..48000 && !contains(preferredHz)) add(preferredHz)
            for (r in intArrayOf(48000, 44100, 32000, 16000)) {
                if (!contains(r)) add(r)
            }
        }
        for (rate in orderedCandidates) {
            val minRec = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val minTrk = AudioTrack.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minRec > 0 && minTrk > 0) return rate
        }
        return 44100
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { /* Keep processing responsive for monitoring */ }
            .build()
        activeFocusRequest = req
        runCatching { am.requestAudioFocus(req) }
    }

    private fun abandonAudioFocus() {
        val req = activeFocusRequest ?: return
        activeFocusRequest = null
        runCatching { audioManager?.abandonAudioFocusRequest(req) }
    }

    @SuppressLint("MissingPermission")
    private fun runAudioLoop(
        optimizationMode: PerformanceMode,
        telemetryInterval: Int,
        threadPriorityOffset: Int
    ) {
        runCatching {
            val targetPriority = (Process.THREAD_PRIORITY_AUDIO + threadPriorityOffset)
                .coerceIn(Process.THREAD_PRIORITY_URGENT_AUDIO, Process.THREAD_PRIORITY_DEFAULT)
            Process.setThreadPriority(targetPriority)
        }

        var audioRecord: AudioRecord? = null
        var audioTrack: AudioTrack? = null
        var lastError: String? = null
        var peakLatencyMicros = 0L

        val localFrameSize = frameSize
        val localSampleRate = sampleRate

        // Pre-allocated buffers — zero allocation inside hot DSP loop
        val inBuffer = ShortArray(localFrameSize)
        val outBuffer = ShortArray(localFrameSize)
        val silenceBuffer = ShortArray(localFrameSize)
        val floatVoice = FloatArray(localFrameSize)
        val floatGherr = FloatArray(localFrameSize)
        val floatBeat = FloatArray(localFrameSize)

        // Cached biquad filter coefficients (recomputed only on preset change)
        val hpfCoeffs = BiquadCoefficients.highPass(cutoffHz = 80.0f, sampleRateHz = localSampleRate)
        var cachedPreset: PresetType? = null
        var presenceCoeffs = BiquadCoefficients.peakingEq(3200.0f, 4.0f, localSampleRate)

        // DSP filter delay states
        var hpfX1 = 0f
        var hpfX2 = 0f
        var hpfY1 = 0f
        var hpfY2 = 0f

        var presenceX1 = 0f
        var presenceX2 = 0f
        var presenceY1 = 0f
        var presenceY2 = 0f

        var bassShelfY1 = 0f

        // Envelope followers & oscillators
        var speechEnv = 0f
        var prevEnergy = 0f
        var gherrPhase = 0.0
        var gherrSubPhase = 0.0
        val gherrFundamental = 65.0
        val gherrStep1 = (2.0 * PI * gherrFundamental) / localSampleRate
        val gherrStepSub = (2.0 * PI * (gherrFundamental * 1.45)) / localSampleRate

        var beatPhase = 0.0
        var beatEnvelope = 0f
        var beatCooldownSamples = 0
        val minBeatIntervalSamples = (localSampleRate * 0.18f).toInt()
        val beatFreqStep = (2.0 * PI * 62.0) / localSampleRate

        var frameCounter = 0
        val safeTelemetryInterval = max(2, telemetryInterval)
        val backendLabel = if (NativeDspBridge.isLoaded) {
            "Kotlin 3-Layer DSP (Native Probe Ready)"
        } else {
            "Kotlin 3-Layer DSP"
        }

        try {
            requestAudioFocus()

            audioRecord = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    localSampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSizeInBytes
                )
            } catch (_: IllegalArgumentException) {
                null
            }

            if (audioRecord == null || audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { audioRecord?.release() }
                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    localSampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSizeInBytes
                )
            }

            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                lastError = "AudioRecord failed to initialize (microphone busy or unavailable)."
                Log.e(TAG, lastError)
                return
            }

            val sourceLabel = when (audioRecord.audioSource) {
                MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
                MediaRecorder.AudioSource.MIC -> "MIC"
                else -> "SRC_${audioRecord.audioSource}"
            }

            val audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val audioFormat = AudioFormat.Builder()
                .setSampleRate(localSampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()

            val minTrackBuf = AudioTrack.getMinBufferSize(
                localSampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )

            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(audioAttributes)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(max(minTrackBuf, bufferSizeInBytes))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (audioTrack.state != AudioTrack.STATE_INITIALIZED) {
                lastError = "AudioTrack failed to initialize at ${localSampleRate}Hz."
                Log.e(TAG, lastError)
                return
            }

            audioRecord.startRecording()
            audioTrack.play()

            val sessionId = audioRecord.audioSessionId
            publishStatus(
                AudioEngineRuntimeStatus(
                    isActive = true,
                    sampleRate = localSampleRate,
                    frameSize = localFrameSize,
                    audioSessionId = sessionId,
                    audioSourceLabel = sourceLabel,
                    optimizationMode = optimizationMode,
                    nativeLibraryLoaded = NativeDspBridge.isLoaded,
                    dspBackendLabel = backendLabel,
                    lastError = null
                )
            )

            while (isRunning.get() && !Thread.currentThread().isInterrupted) {
                val readCount = audioRecord.read(inBuffer, 0, localFrameSize)
                if (readCount <= 0) {
                    if (readCount < 0) {
                        lastError = "AudioRecord.read error code=$readCount"
                    }
                    continue
                }

                val dspStartNs = System.nanoTime()
                val params = currentParams.get()

                // Recompute presence EQ coefficients only when preset changes
                if (params.preset != cachedPreset) {
                    cachedPreset = params.preset
                    val presenceGainDb = when (params.preset) {
                        PresetType.NORMAL -> 2.5f
                        PresetType.MEDIUM -> 4.0f
                        PresetType.LOUD_AND_CLEAR -> 6.0f
                        PresetType.EXTREME -> 7.5f
                    }
                    presenceCoeffs = BiquadCoefficients.peakingEq(
                        centerHz = 3200.0f,
                        gainDb = presenceGainDb,
                        sampleRateHz = localSampleRate,
                        q = 1.2f
                    )
                }

                // 1. Input RMS & normalize PCM16 -> Float [-1..1]
                var inputSumSquare = 0.0
                for (i in 0 until readCount) {
                    val rawSample = inBuffer[i] / 32768.0f
                    floatVoice[i] = rawSample
                    inputSumSquare += (rawSample * rawSample)
                }
                val inputRms = sqrt(inputSumSquare / readCount).toFloat()
                val isVadActive = inputRms > 0.015f

                // 2. High-pass filter (cached coefficients)
                val hb0 = hpfCoeffs.b0
                val hb1 = hpfCoeffs.b1
                val hb2 = hpfCoeffs.b2
                val ha1 = hpfCoeffs.a1
                val ha2 = hpfCoeffs.a2
                for (i in 0 until readCount) {
                    val x = floatVoice[i]
                    val y = hb0 * x + hb1 * hpfX1 + hb2 * hpfX2 - ha1 * hpfY1 - ha2 * hpfY2
                    hpfX2 = hpfX1
                    hpfX1 = x
                    hpfY2 = hpfY1
                    hpfY1 = y
                    floatVoice[i] = y
                }

                // 3. Voice Presence EQ Boost (cached coefficients)
                val pb0 = presenceCoeffs.b0
                val pb1 = presenceCoeffs.b1
                val pb2 = presenceCoeffs.b2
                val pa1 = presenceCoeffs.a1
                val pa2 = presenceCoeffs.a2
                for (i in 0 until readCount) {
                    val x = floatVoice[i]
                    val y = pb0 * x + pb1 * presenceX1 + pb2 * presenceX2 - pa1 * presenceY1 - pa2 * presenceY2
                    presenceX2 = presenceX1
                    presenceX1 = x
                    presenceY2 = presenceY1
                    presenceY1 = y
                    floatVoice[i] = y
                }

                // Smooth speech envelope
                val envCoeff = if (inputRms > speechEnv) 0.25f else 0.05f
                speechEnv += envCoeff * (inputRms - speechEnv)

                // 4. Layer C: Speech-Synchronized Beat-Beat Generator
                val energyDelta = inputRms - prevEnergy
                prevEnergy = inputRms
                if (beatCooldownSamples > 0) {
                    beatCooldownSamples -= readCount
                }

                val beatTriggerThreshold = max(0.005f, 0.035f * (1.0f - params.beatSensitivity * 0.7f))
                var beatTriggeredThisFrame = false
                if (params.isBeatEnabled && isVadActive && energyDelta > beatTriggerThreshold && beatCooldownSamples <= 0) {
                    beatTriggeredThisFrame = true
                    beatEnvelope = 1.0f
                    beatPhase = 0.0
                    beatCooldownSamples = minBeatIntervalSamples
                }

                val beatDecayRate = 0.992f - (params.beatSensitivity * 0.004f)
                for (i in 0 until readCount) {
                    if (params.isBeatEnabled && beatEnvelope > 0.001f) {
                        val currentPitchMult = 1.0 + (beatEnvelope * 1.8)
                        val sampleVal = sin(beatPhase) * beatEnvelope
                        beatPhase += beatFreqStep * currentPitchMult
                        beatEnvelope *= beatDecayRate
                        floatBeat[i] = (sampleVal * params.beatSensitivity * 0.65f).toFloat()
                    } else {
                        floatBeat[i] = 0f
                    }
                }

                // 5. Layer B: DJ Gherr-Gherr Generator with sidechain ducking
                val sidechainDucking = if (speechEnv > 0.15f) {
                    max(0.35f, 1.0f - (speechEnv - 0.15f) * 1.8f)
                } else {
                    1.0f
                }

                for (i in 0 until readCount) {
                    if (params.isGherrEnabled && speechEnv > 0.008f) {
                        gherrPhase += gherrStep1
                        gherrSubPhase += gherrStepSub
                        val rawRumble = sin(gherrPhase) + 0.45 * sin(gherrSubPhase) + 0.25 * sin(gherrPhase * 3.0)
                        val grittyTexture = tanh(rawRumble * 2.2).toFloat()
                        val gherrGain = params.djIntensity * speechEnv * 1.6f * sidechainDucking
                        floatGherr[i] = grittyTexture * gherrGain
                    } else {
                        floatGherr[i] = 0f
                    }
                }

                // 6. Bass/Treble EQ + Dynamic Limiter & 3-Layer Mix
                val bassMult = params.bassBoost
                val trebleScale = 0.85f + 0.15f * params.trebleBoost
                val voiceGainSetting = if (params.isVoiceEnabled) params.voiceGain else 0f
                var clippingCount = 0
                var outputSumSquare = 0.0

                for (i in 0 until readCount) {
                    var mixed = floatVoice[i] * voiceGainSetting + floatGherr[i] + floatBeat[i]

                    bassShelfY1 += 0.15f * (mixed - bassShelfY1)
                    mixed += (bassMult - 1.0f) * bassShelfY1
                    mixed *= trebleScale

                    if (params.extremeProtectionActive) {
                        mixed *= autoGainReduction
                    }

                    if (mixed > 0.95f || mixed < -0.95f) {
                        clippingCount++
                        mixed = tanh(mixed * 0.92f)
                    }

                    val clamped = max(-1.0f, min(1.0f, mixed))
                    outBuffer[i] = (clamped * 32767.0f).toInt().toShort()
                    outputSumSquare += (clamped * clamped)
                }

                val outputRms = sqrt(outputSumSquare / readCount).toFloat()

                if (params.extremeProtectionActive) {
                    if (clippingCount > 8) {
                        autoGainReduction = max(0.70f, autoGainReduction - 0.03f)
                    } else if (autoGainReduction < 1.0f) {
                        autoGainReduction = min(1.0f, autoGainReduction + 0.002f)
                    }
                }

                val processLatencyUs = (System.nanoTime() - dspStartNs) / 1000L
                if (processLatencyUs > peakLatencyMicros) {
                    peakLatencyMicros = processLatencyUs
                }

                // Write using pre-allocated silence buffer when muted
                if (params.isMasterEnabled) {
                    audioTrack.write(outBuffer, 0, readCount)
                } else {
                    audioTrack.write(silenceBuffer, 0, readCount)
                }

                frameCounter++
                if (frameCounter >= safeTelemetryInterval) {
                    frameCounter = 0

                    val bands = calculateSpectrumBands(floatVoice, floatGherr, floatBeat, readCount)
                    telemetryListener?.invoke(
                        LiveAudioTelemetry(
                            inputLevelRms = min(1.0f, inputRms * 3.5f),
                            outputLevelRms = min(1.0f, outputRms * 2.2f),
                            voiceActivityDetected = isVadActive,
                            gherrActivityLevel = min(1.0f, speechEnv * params.djIntensity * 2.0f),
                            beatTriggerPulse = if (beatTriggeredThisFrame) 1.0f else beatEnvelope,
                            isLimiterEngaged = outputRms > 0.75f,
                            isClippingDetected = clippingCount > 0,
                            spectrumBands = bands
                        )
                    )

                    publishStatus(
                        AudioEngineRuntimeStatus(
                            isActive = true,
                            sampleRate = localSampleRate,
                            frameSize = localFrameSize,
                            audioSessionId = sessionId,
                            audioSourceLabel = sourceLabel,
                            lastLatencyMicros = processLatencyUs,
                            peakLatencyMicros = peakLatencyMicros,
                            optimizationMode = optimizationMode,
                            nativeLibraryLoaded = NativeDspBridge.isLoaded,
                            dspBackendLabel = backendLabel,
                            lastError = lastError
                        )
                    )
                }
            }
        } catch (se: SecurityException) {
            lastError = "Microphone permission rejected by Android OS: ${se.message}"
            Log.e(TAG, lastError, se)
        } catch (e: Exception) {
            if (isRunning.get()) {
                lastError = "Audio loop failure: ${e.message ?: e::class.java.simpleName}"
                Log.e(TAG, lastError, e)
            }
        } finally {
            isRunning.set(false)
            runCatching { audioRecord?.stop() }
            runCatching { audioRecord?.release() }
            runCatching { audioTrack?.stop() }
            runCatching { audioTrack?.release() }
            abandonAudioFocus()
            publishStatus(
                AudioEngineRuntimeStatus(
                    isActive = false,
                    sampleRate = localSampleRate,
                    frameSize = localFrameSize,
                    audioSessionId = -1,
                    audioSourceLabel = if (lastError != null) "Error" else "Stopped",
                    lastLatencyMicros = 0L,
                    peakLatencyMicros = peakLatencyMicros,
                    optimizationMode = optimizationMode,
                    nativeLibraryLoaded = NativeDspBridge.isLoaded,
                    dspBackendLabel = backendLabel,
                    lastError = lastError
                )
            )
        }
    }

    private fun calculateSpectrumBands(
        voice: FloatArray,
        gherr: FloatArray,
        beat: FloatArray,
        length: Int
    ): List<Float> {
        var gherrEnergy = 0f
        var beatEnergy = 0f
        var voiceEnergy = 0f
        var highFreqEnergy = 0f

        val step = max(1, length / 64)
        var count = 0
        var i = 0
        while (i < length) {
            gherrEnergy += abs(gherr[i])
            beatEnergy += abs(beat[i])
            voiceEnergy += abs(voice[i])
            if (i > 0) {
                highFreqEnergy += abs(voice[i] - voice[i - 1])
            }
            count++
            i += step
        }

        if (count == 0) count = 1
        val gherrNorm = min(1.0f, (gherrEnergy / count) * 4.0f)
        val beatNorm = min(1.0f, (beatEnergy / count) * 4.5f)
        val voiceNorm = min(1.0f, (voiceEnergy / count) * 3.5f)
        val highNorm = min(1.0f, (highFreqEnergy / count) * 3.0f)

        return listOf(
            min(1.0f, gherrNorm * 0.9f + beatNorm * 0.6f),
            min(1.0f, beatNorm * 1.1f + gherrNorm * 0.4f),
            min(1.0f, voiceNorm * 0.85f + gherrNorm * 0.3f),
            min(1.0f, voiceNorm * 1.0f),
            min(1.0f, voiceNorm * 1.15f + highNorm * 0.3f),
            min(1.0f, voiceNorm * 1.25f + highNorm * 0.5f),
            min(1.0f, highNorm * 0.9f + voiceNorm * 0.4f),
            min(1.0f, highNorm * 0.7f)
        )
    }

    companion object {
        private const val TAG = "AudioDspEngine"
    }
}
