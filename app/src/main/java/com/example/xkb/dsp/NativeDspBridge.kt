package com.example.xkb.dsp

import java.nio.ByteBuffer

/**
 * JNI bridge to app/src/main/cpp/xkb_dsp_engine.cpp.
 * Attempts to load libxkb_dsp_engine.so safely and reports exact load failure reasons
 * instead of pretending native code is loaded when built without NDK/CMake.
 */
object NativeDspBridge {

    val isLoaded: Boolean
    val loadError: String?

    init {
        var loaded = false
        var error: String? = null
        try {
            System.loadLibrary("xkb_dsp_engine")
            loaded = true
        } catch (t: Throwable) {
            error = t.message ?: t::class.java.simpleName
        }
        isLoaded = loaded
        loadError = error
    }

    external fun nativeConfigure(sampleRate: Int, channelCount: Int, frameSize: Int): Boolean
    external fun nativeReset()
    external fun nativeUpdateParameters(
        masterGain: Int,
        loudnessTrim: Int,
        bass: Int,
        presence: Int,
        treble: Int,
        saturation: Int,
        compressor: Int,
        noiseReduction: Int,
        bypass: Boolean
    )
    external fun nativeProcessFloat(buffer: FloatArray, frameCount: Int): Int
    external fun nativeProcessInt16(buffer: ShortArray, frameCount: Int): Int
    external fun nativeProcessDirectFloatBuffer(directBuffer: ByteBuffer, frameCount: Int): Int
    external fun nativeGetTelemetry(): DoubleArray?
    external fun nativeProbeAudioApis(): Int

    fun probeAudioApisSafe(): NativeApiProbeResult {
        if (!isLoaded) {
            return NativeApiProbeResult(
                nativeLibraryLoaded = false,
                aaudioLibAvailable = false,
                aaudioSymbolFound = false,
                openSlLibAvailable = false,
                openSlSymbolFound = false,
                detail = "libxkb_dsp_engine.so not loaded (${loadError ?: "NDK not built"}). Build with NDK/CMake to enable native AAudio/OpenSL ES probing."
            )
        }
        val mask = try {
            nativeProbeAudioApis()
        } catch (t: Throwable) {
            return NativeApiProbeResult(
                nativeLibraryLoaded = true,
                aaudioLibAvailable = false,
                aaudioSymbolFound = false,
                openSlLibAvailable = false,
                openSlSymbolFound = false,
                detail = "Native probe failed: ${t.message}"
            )
        }
        val aaLib = (mask and 1) != 0
        val aaSym = (mask and 2) != 0
        val slLib = (mask and 4) != 0
        val slSym = (mask and 8) != 0
        return NativeApiProbeResult(
            nativeLibraryLoaded = true,
            aaudioLibAvailable = aaLib,
            aaudioSymbolFound = aaSym,
            openSlLibAvailable = slLib,
            openSlSymbolFound = slSym,
            detail = "AAudio=${if (aaSym) "OK" else if (aaLib) "NO_SYM" else "MISSING"}, OpenSL ES=${if (slSym) "OK" else if (slLib) "NO_SYM" else "MISSING"}"
        )
    }
}
