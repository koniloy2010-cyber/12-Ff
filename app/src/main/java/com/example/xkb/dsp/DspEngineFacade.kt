package com.example.xkb.dsp

import java.nio.ByteBuffer

/**
 * Facade selecting the real C++ NDK DSP engine when libxkb_dsp_engine.so is packaged,
 * and transparently falling back to KotlinDspEngine when built without NDK/CMake.
 */
class DspEngineFacade(
    private val preferNative: Boolean = true
) {
    val activeBackend: DspBackendType =
        if (preferNative && NativeDspBridge.isLoaded) DspBackendType.NATIVE_CPP_NDK
        else DspBackendType.KOTLIN_FALLBACK

    private val kotlinEngine = KotlinDspEngine()

    fun configure(sampleRate: Int, channelCount: Int, frameSize: Int): Boolean {
        return if (activeBackend == DspBackendType.NATIVE_CPP_NDK) {
            NativeDspBridge.nativeConfigure(sampleRate, channelCount, frameSize)
        } else {
            kotlinEngine.configure(sampleRate, channelCount, frameSize)
        }
    }

    fun reset() {
        if (activeBackend == DspBackendType.NATIVE_CPP_NDK) {
            NativeDspBridge.nativeReset()
        } else {
            kotlinEngine.resetState()
            kotlinEngine.resetTelemetry()
        }
    }

    fun updateParameters(params: DspParams) {
        val p = params.clamped()
        if (activeBackend == DspBackendType.NATIVE_CPP_NDK) {
            NativeDspBridge.nativeUpdateParameters(
                p.masterGain,
                p.loudnessTrim,
                p.bass,
                p.presence,
                p.treble,
                p.saturation,
                p.compressor,
                p.noiseReduction,
                p.bypass
            )
        } else {
            kotlinEngine.updateParameters(p)
        }
    }

    fun processFloat(buffer: FloatArray, frameCount: Int): Int {
        return if (activeBackend == DspBackendType.NATIVE_CPP_NDK) {
            NativeDspBridge.nativeProcessFloat(buffer, frameCount)
        } else {
            kotlinEngine.processFloatInterleaved(buffer, frameCount)
        }
    }

    fun processInt16(buffer: ShortArray, frameCount: Int): Int {
        return if (activeBackend == DspBackendType.NATIVE_CPP_NDK) {
            NativeDspBridge.nativeProcessInt16(buffer, frameCount)
        } else {
            kotlinEngine.processInt16Interleaved(buffer, frameCount)
        }
    }

    fun processDirectFloatBuffer(directBuffer: ByteBuffer, frameCount: Int): Int {
        if (activeBackend == DspBackendType.NATIVE_CPP_NDK && directBuffer.isDirect) {
            return NativeDspBridge.nativeProcessDirectFloatBuffer(directBuffer, frameCount)
        }
        val floatView = directBuffer.asFloatBuffer()
        val count = floatView.remaining()
        if (count <= 0) return 0
        val temp = FloatArray(count)
        floatView.get(temp)
        val processed = kotlinEngine.processFloatInterleaved(temp, frameCount)
        floatView.rewind()
        floatView.put(temp)
        return processed
    }

    fun getTelemetry(): DspTelemetry {
        return if (activeBackend == DspBackendType.NATIVE_CPP_NDK) {
            val arr = NativeDspBridge.nativeGetTelemetry()
            if (arr != null && arr.size >= 9) {
                DspTelemetry(
                    framesProcessed = arr[0].toLong(),
                    lastLatencyMicros = arr[1].toLong(),
                    peakLatencyMicros = arr[2].toLong(),
                    inputRms = arr[3].toFloat(),
                    outputRms = arr[4].toFloat(),
                    limiterGainReductionDb = arr[5].toFloat(),
                    clippedSamplesPrevented = arr[6].toLong(),
                    sampleRate = arr[7].toInt(),
                    channelCount = arr[8].toInt()
                )
            } else {
                DspTelemetry()
            }
        } else {
            kotlinEngine.getTelemetry()
        }
    }

    fun probeNativeApis(): NativeApiProbeResult = NativeDspBridge.probeAudioApisSafe()
}
