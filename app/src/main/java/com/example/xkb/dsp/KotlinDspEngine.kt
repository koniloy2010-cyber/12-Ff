package com.example.xkb.dsp

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-Kotlin mathematical mirror of the C++ NDK DSP engine (xkb_dsp_engine.cpp).
 * Used for:
 *  1. JVM unit testing without requiring an NDK cross-compile.
 *  2. Honest runtime fallback when the APK is built in an NDK-less environment.
 * Zero allocations occur inside processFloatInterleaved() / processInt16Interleaved().
 */
class KotlinDspEngine {

    private class BiquadCoeffs {
        var b0 = 1f; var b1 = 0f; var b2 = 0f; var a1 = 0f; var a2 = 0f
    }

    private class BiquadState {
        var z1 = 0f; var z2 = 0f
        fun reset() { z1 = 0f; z2 = 0f }
        fun process(x: Float, c: BiquadCoeffs): Float {
            val y = c.b0 * x + z1
            z1 = c.b1 * x - c.a1 * y + z2
            z2 = c.b2 * x - c.a2 * y
            return y
        }
    }

    private val sampleRate = AtomicInteger(48000)
    private val channelCount = AtomicInteger(1)
    private val frameSize = AtomicInteger(256)
    private val paramsRef = AtomicReference(DspParams())
    private val filtersDirty = AtomicBoolean(true)

    private val hpCoeffs = BiquadCoeffs()
    private val bassCoeffs = BiquadCoeffs()
    private val presenceCoeffs = BiquadCoeffs()
    private val trebleCoeffs = BiquadCoeffs()

    private val hpState = Array(MAX_CHANNELS) { BiquadState() }
    private val bassState = Array(MAX_CHANNELS) { BiquadState() }
    private val presenceState = Array(MAX_CHANNELS) { BiquadState() }
    private val trebleState = Array(MAX_CHANNELS) { BiquadState() }

    private var noiseGateEnv = 0f
    private var noiseGateGain = 1f
    private var compEnv = 0f
    private var limiterGain = 1f
    private var smoothedMasterLin = 1f
    private var smoothedTrimLin = 1f

    private val scratchFloat = FloatArray(MAX_FRAME_SCRATCH * MAX_CHANNELS)

    private val framesProcessed = AtomicLong(0L)
    private val lastLatencyMicros = AtomicLong(0L)
    private val peakLatencyMicros = AtomicLong(0L)
    private val inputRmsBits = AtomicInteger(0f.toRawBits())
    private val outputRmsBits = AtomicInteger(0f.toRawBits())
    private val limiterGrBits = AtomicInteger(0f.toRawBits())
    private val clippedSamplesPrevented = AtomicLong(0L)

    init {
        recomputeFiltersIfNeeded()
    }

    fun configure(sampleRate: Int, channelCount: Int, frameSize: Int): Boolean {
        if (sampleRate !in 8000..96000) return false
        if (channelCount !in 1..MAX_CHANNELS) return false
        if (frameSize !in 32..MAX_FRAME_SCRATCH) return false
        this.sampleRate.set(sampleRate)
        this.channelCount.set(channelCount)
        this.frameSize.set(frameSize)
        filtersDirty.set(true)
        resetState()
        return true
    }

    fun resetState() {
        for (ch in 0 until MAX_CHANNELS) {
            hpState[ch].reset()
            bassState[ch].reset()
            presenceState[ch].reset()
            trebleState[ch].reset()
        }
        noiseGateEnv = 0f
        noiseGateGain = 1f
        compEnv = 0f
        limiterGain = 1f
    }

    fun resetTelemetry() {
        framesProcessed.set(0L)
        lastLatencyMicros.set(0L)
        peakLatencyMicros.set(0L)
        inputRmsBits.set(0f.toRawBits())
        outputRmsBits.set(0f.toRawBits())
        limiterGrBits.set(0f.toRawBits())
        clippedSamplesPrevented.set(0L)
    }

    fun updateParameters(params: DspParams) {
        paramsRef.set(params.clamped())
        filtersDirty.set(true)
    }

    fun processFloatInterleaved(buffer: FloatArray, frameCount: Int): Int {
        if (frameCount <= 0) return 0
        val startNs = System.nanoTime()
        val channels = channelCount.get().coerceIn(1, MAX_CHANNELS)
        val sr = sampleRate.get()
        val totalSamples = (frameCount * channels).coerceAtMost(buffer.size)
        val safeFrames = totalSamples / channels
        if (safeFrames <= 0) return 0

        var inSumSq = 0.0
        for (i in 0 until totalSamples) {
            val s = if (buffer[i].isFinite()) buffer[i] else 0f
            buffer[i] = s
            inSumSq += s.toDouble() * s.toDouble()
        }
        val inRms = sqrt(inSumSq / totalSamples).toFloat()
        inputRmsBits.set(inRms.toRawBits())

        val p = paramsRef.get()
        if (p.bypass) {
            outputRmsBits.set(inRms.toRawBits())
            limiterGrBits.set(0f.toRawBits())
            framesProcessed.addAndGet(safeFrames.toLong())
            recordLatency(startNs)
            return safeFrames
        }

        recomputeFiltersIfNeeded()

        val targetMasterLin = if (p.masterGain == 0) 0f
        else dbToLinear(mapSliderNeutralAt20(p.masterGain, -18f, 12f))
        val targetTrimLin = dbToLinear(mapSliderNeutralAt20(p.loudnessTrim, -6f, 8f))

        val nrAmount = p.noiseReduction * 0.01f
        val gateThresh = 0.002f + nrAmount * 0.030f
        val gateFloor = if (p.noiseReduction == 0) 1f else (1f - nrAmount * 0.85f)
        val gateAttack = coeffFromMs(4f, sr)
        val gateRelease = coeffFromMs(95f, sr)

        val satWet = p.saturation * 0.0085f
        val satDrive = 1f + p.saturation * 0.035f
        val satNorm = 1f / max(0.2f, tanh(satDrive.toDouble()).toFloat())

        val compStrength = p.compressor * 0.01f
        val compThreshDb = -10f - compStrength * 20f
        val compRatio = 1f + compStrength * 5f
        val compAttack = coeffFromMs(8f, sr)
        val compRelease = coeffFromMs(120f, sr)

        val limAttack = coeffFromMs(0.35f, sr)
        val limRelease = coeffFromMs(65f, sr)

        var outSumSq = 0.0
        var minLimGain = 1f
        var clippedCount = 0L

        for (f in 0 until safeFrames) {
            smoothedMasterLin += 0.015f * (targetMasterLin - smoothedMasterLin)
            smoothedTrimLin += 0.015f * (targetTrimLin - smoothedTrimLin)

            val base = f * channels
            var framePeak = 0f
            for (ch in 0 until channels) {
                framePeak = max(framePeak, abs(buffer[base + ch]))
            }

            val envCoeff = if (framePeak > noiseGateEnv) gateAttack else gateRelease
            noiseGateEnv = envCoeff * noiseGateEnv + (1f - envCoeff) * framePeak
            val targetGateGain = if (p.noiseReduction == 0 || noiseGateEnv >= gateThresh) 1f
            else max(gateFloor, noiseGateEnv / max(gateThresh, 1e-5f))
            noiseGateGain = 0.96f * noiseGateGain + 0.04f * targetGateGain

            var postEqPeak = 0f
            for (ch in 0 until channels) {
                var s = buffer[base + ch] * noiseGateGain
                s = hpState[ch].process(s, hpCoeffs)
                s = bassState[ch].process(s, bassCoeffs)
                s = presenceState[ch].process(s, presenceCoeffs)
                s = trebleState[ch].process(s, trebleCoeffs)
                if (satWet > 0.001f) {
                    val driven = tanh((s * satDrive).toDouble()).toFloat() * satNorm
                    s = s * (1f - satWet) + driven * satWet
                }
                buffer[base + ch] = s
                postEqPeak = max(postEqPeak, abs(s))
            }

            val cCoeff = if (postEqPeak > compEnv) compAttack else compRelease
            compEnv = cCoeff * compEnv + (1f - cCoeff) * postEqPeak
            var compGainLin = 1f
            if (p.compressor > 0 && compEnv > 1e-5f) {
                val levelDb = linearToDb(compEnv)
                if (levelDb > compThreshDb) {
                    val overDb = levelDb - compThreshDb
                    val reducedDb = overDb / compRatio
                    compGainLin = dbToLinear(reducedDb - overDb)
                }
            }

            val combinedGain = compGainLin * smoothedMasterLin * smoothedTrimLin
            var preLimPeak = 0f
            for (ch in 0 until channels) {
                val s = buffer[base + ch] * combinedGain
                buffer[base + ch] = s
                preLimPeak = max(preLimPeak, abs(s))
            }

            var desiredLimGain = 1f
            if (preLimPeak > LIMITER_CEILING_LINEAR) {
                desiredLimGain = LIMITER_CEILING_LINEAR / preLimPeak
                clippedCount += channels
            }
            val lCoeff = if (desiredLimGain < limiterGain) limAttack else limRelease
            limiterGain = lCoeff * limiterGain + (1f - lCoeff) * desiredLimGain
            minLimGain = min(minLimGain, limiterGain)

            for (ch in 0 until channels) {
                val s = (buffer[base + ch] * limiterGain).coerceIn(-0.995f, 0.995f)
                buffer[base + ch] = s
                outSumSq += s.toDouble() * s.toDouble()
            }
        }

        val outRms = sqrt(outSumSq / totalSamples).toFloat()
        outputRmsBits.set(outRms.toRawBits())
        limiterGrBits.set(min(0f, linearToDb(minLimGain)).toRawBits())
        if (clippedCount > 0L) {
            clippedSamplesPrevented.addAndGet(clippedCount)
        }
        framesProcessed.addAndGet(safeFrames.toLong())
        recordLatency(startNs)
        return safeFrames
    }

    fun processInt16Interleaved(buffer: ShortArray, frameCount: Int): Int {
        if (frameCount <= 0) return 0
        val channels = channelCount.get().coerceIn(1, MAX_CHANNELS)
        val safeFrames = min(frameCount, buffer.size / channels)
        if (safeFrames <= 0) return 0

        var processed = 0
        while (processed < safeFrames) {
            val chunkFrames = min(safeFrames - processed, MAX_FRAME_SCRATCH)
            val chunkSamples = chunkFrames * channels
            val offset = processed * channels
            for (i in 0 until chunkSamples) {
                scratchFloat[i] = buffer[offset + i] * (1f / 32768f)
            }
            processFloatInterleaved(scratchFloat, chunkFrames)
            for (i in 0 until chunkSamples) {
                val clamped = scratchFloat[i].coerceIn(-1f, 1f)
                buffer[offset + i] = (clamped * 32767f).roundToInt().toShort()
            }
            processed += chunkFrames
        }
        return processed
    }

    fun getTelemetry(): DspTelemetry = DspTelemetry(
        framesProcessed = framesProcessed.get(),
        lastLatencyMicros = lastLatencyMicros.get(),
        peakLatencyMicros = peakLatencyMicros.get(),
        inputRms = Float.fromBits(inputRmsBits.get()),
        outputRms = Float.fromBits(outputRmsBits.get()),
        limiterGainReductionDb = Float.fromBits(limiterGrBits.get()),
        clippedSamplesPrevented = clippedSamplesPrevented.get(),
        sampleRate = sampleRate.get(),
        channelCount = channelCount.get()
    )

    private fun recordLatency(startNs: Long) {
        val us = (System.nanoTime() - startNs) / 1000L
        lastLatencyMicros.set(us)
        while (true) {
            val prev = peakLatencyMicros.get()
            if (us <= prev || peakLatencyMicros.compareAndSet(prev, us)) break
        }
    }

    private fun recomputeFiltersIfNeeded() {
        if (!filtersDirty.compareAndSet(true, false)) return
        val p = paramsRef.get()
        val sr = sampleRate.get().toFloat().coerceIn(8000f, 96000f)
        computeHighPass(hpCoeffs, sr, 65f, 0.7071f)
        computeLowShelf(bassCoeffs, sr, 115f, mapSliderNeutralAt20(p.bass, -4f, 9f), 0.85f)
        computePeaking(presenceCoeffs, sr, 2800f, mapSliderNeutralAt20(p.presence, -3f, 8f), 1.15f)
        computeHighShelf(trebleCoeffs, sr, 6500f, mapSliderNeutralAt20(p.treble, -4f, 8f), 0.85f)
    }

    private fun computeHighPass(out: BiquadCoeffs, sr: Float, freqHz: Float, q: Float) {
        val f = freqHz.coerceIn(20f, sr * 0.42f)
        val w0 = (2.0 * PI * f / sr).toFloat()
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2f * q)
        val a0 = 1f + alpha
        out.b0 = ((1f + cosW0) * 0.5f) / a0
        out.b1 = (-(1f + cosW0)) / a0
        out.b2 = ((1f + cosW0) * 0.5f) / a0
        out.a1 = (-2f * cosW0) / a0
        out.a2 = (1f - alpha) / a0
    }

    private fun computeLowShelf(out: BiquadCoeffs, sr: Float, freqHz: Float, gainDb: Float, slope: Float) {
        val f = freqHz.coerceIn(20f, sr * 0.42f)
        val a = 10.0.pow(gainDb / 40.0).toFloat()
        val w0 = (2.0 * PI * f / sr).toFloat()
        val cosW0 = cos(w0)
        val alpha = sin(w0) * 0.5f * sqrt(max(0f, (a + 1f / a) * (1f / slope - 1f) + 2f))
        val twoSqrtAAlpha = 2f * sqrt(a) * alpha
        val a0 = (a + 1f) + (a - 1f) * cosW0 + twoSqrtAAlpha
        out.b0 = (a * ((a + 1f) - (a - 1f) * cosW0 + twoSqrtAAlpha)) / a0
        out.b1 = (2f * a * ((a - 1f) - (a + 1f) * cosW0)) / a0
        out.b2 = (a * ((a + 1f) - (a - 1f) * cosW0 - twoSqrtAAlpha)) / a0
        out.a1 = (-2f * ((a - 1f) + (a + 1f) * cosW0)) / a0
        out.a2 = ((a + 1f) + (a - 1f) * cosW0 - twoSqrtAAlpha) / a0
    }

    private fun computePeaking(out: BiquadCoeffs, sr: Float, freqHz: Float, gainDb: Float, q: Float) {
        val f = freqHz.coerceIn(40f, sr * 0.42f)
        val a = 10.0.pow(gainDb / 40.0).toFloat()
        val w0 = (2.0 * PI * f / sr).toFloat()
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2f * q)
        val a0 = 1f + alpha / a
        out.b0 = (1f + alpha * a) / a0
        out.b1 = (-2f * cosW0) / a0
        out.b2 = (1f - alpha * a) / a0
        out.a1 = (-2f * cosW0) / a0
        out.a2 = (1f - alpha / a) / a0
    }

    private fun computeHighShelf(out: BiquadCoeffs, sr: Float, freqHz: Float, gainDb: Float, slope: Float) {
        val f = freqHz.coerceIn(100f, sr * 0.44f)
        val a = 10.0.pow(gainDb / 40.0).toFloat()
        val w0 = (2.0 * PI * f / sr).toFloat()
        val cosW0 = cos(w0)
        val alpha = sin(w0) * 0.5f * sqrt(max(0f, (a + 1f / a) * (1f / slope - 1f) + 2f))
        val twoSqrtAAlpha = 2f * sqrt(a) * alpha
        val a0 = (a + 1f) - (a - 1f) * cosW0 + twoSqrtAAlpha
        out.b0 = (a * ((a + 1f) + (a - 1f) * cosW0 + twoSqrtAAlpha)) / a0
        out.b1 = (-2f * a * ((a - 1f) + (a + 1f) * cosW0)) / a0
        out.b2 = (a * ((a + 1f) + (a - 1f) * cosW0 - twoSqrtAAlpha)) / a0
        out.a1 = (2f * ((a - 1f) - (a + 1f) * cosW0)) / a0
        out.a2 = ((a + 1f) - (a - 1f) * cosW0 - twoSqrtAAlpha) / a0
    }

    companion object {
        const val MAX_CHANNELS = 2
        const val MAX_FRAME_SCRATCH = 4096
        const val LIMITER_CEILING_LINEAR = 0.8912509f // -1.0 dBFS

        internal fun mapSliderNeutralAt20(slider: Int, lowDb: Float, highDb: Float): Float {
            return if (slider <= DspParams.DEFAULT_SLIDER) {
                lowDb * (1f - slider.toFloat() / DspParams.DEFAULT_SLIDER.toFloat())
            } else {
                highDb * ((slider - DspParams.DEFAULT_SLIDER).toFloat() / (100 - DspParams.DEFAULT_SLIDER).toFloat())
            }
        }

        private fun dbToLinear(db: Float): Float = exp((db * 0.05f * ln(10.0)).toFloat())
        private fun linearToDb(lin: Float): Float = 20f * log10(max(lin, 1e-6f))
        private fun coeffFromMs(ms: Float, sampleRate: Int): Float {
            if (ms <= 0.01f) return 0f
            return exp(-1000f / (ms * sampleRate.coerceIn(8000, 96000)))
        }
    }
}
