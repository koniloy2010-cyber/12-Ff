package com.example.xkb.dsp

/**
 * User-facing DSP parameters.
 * All sliders operate on a 0..100 integer scale with default value 20 (neutral reference point).
 * The peak limiter is always configured internally at a safe -1.0 dBFS ceiling.
 */
data class DspParams(
    val masterGain: Int = DEFAULT_SLIDER,
    val loudnessTrim: Int = DEFAULT_SLIDER,
    val bass: Int = DEFAULT_SLIDER,
    val presence: Int = DEFAULT_SLIDER,
    val treble: Int = DEFAULT_SLIDER,
    val saturation: Int = DEFAULT_SLIDER,
    val compressor: Int = DEFAULT_SLIDER,
    val noiseReduction: Int = DEFAULT_SLIDER,
    val bypass: Boolean = false
) {
    fun clamped(): DspParams = copy(
        masterGain = masterGain.coerceIn(0, 100),
        loudnessTrim = loudnessTrim.coerceIn(0, 100),
        bass = bass.coerceIn(0, 100),
        presence = presence.coerceIn(0, 100),
        treble = treble.coerceIn(0, 100),
        saturation = saturation.coerceIn(0, 100),
        compressor = compressor.coerceIn(0, 100),
        noiseReduction = noiseReduction.coerceIn(0, 100)
    )

    companion object {
        const val DEFAULT_SLIDER = 20
        const val LIMITER_CEILING_DBFS = -1.0f
    }
}

enum class DspBackendType(val label: String) {
    NATIVE_CPP_NDK("C++ NDK (libxkb_dsp_engine.so)"),
    KOTLIN_FALLBACK("Kotlin Mirror (NDK .so not built)")
}

data class DspTelemetry(
    val framesProcessed: Long = 0L,
    val lastLatencyMicros: Long = 0L,
    val peakLatencyMicros: Long = 0L,
    val inputRms: Float = 0f,
    val outputRms: Float = 0f,
    val limiterGainReductionDb: Float = 0f,
    val clippedSamplesPrevented: Long = 0L,
    val sampleRate: Int = 48000,
    val channelCount: Int = 1
)

data class NativeApiProbeResult(
    val nativeLibraryLoaded: Boolean,
    val aaudioLibAvailable: Boolean,
    val aaudioSymbolFound: Boolean,
    val openSlLibAvailable: Boolean,
    val openSlSymbolFound: Boolean,
    val detail: String
)
