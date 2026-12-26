package com.example

import android.media.AudioDeviceInfo
import com.example.dsp.AudioEngineRuntimeStatus
import com.example.dsp.BiquadCoefficients
import com.example.xkb.audio.AudioCompatibilityEngine
import com.example.xkb.audio.AudioHalCapabilities
import com.example.xkb.audio.RouteSupportLevel
import com.example.xkb.permissions.PermissionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioCompatEngineTest {

    private fun sampleHal(inputMono16: Boolean = true): AudioHalCapabilities = AudioHalCapabilities(
        propertyOutputSampleRateHz = 48000,
        propertyFramesPerBuffer = 256,
        supportsUnprocessedSource = false,
        supportsMicNearUltrasound = false,
        supportedInputRatesHz = if (inputMono16) listOf(16000, 44100, 48000) else emptyList(),
        supportedOutputRatesHz = listOf(44100, 48000),
        inputMonoPcm16Supported = inputMono16,
        inputMonoFloatSupported = inputMono16,
        inputStereoPcm16Supported = false,
        outputMonoPcm16Supported = true,
        outputMonoFloatSupported = true,
        aaudioSymbolAvailable = false,
        openSlEsSymbolAvailable = false,
        nativeLibraryLoaded = false,
        recommendedApi = if (inputMono16) "AudioRecord / AudioTrack (PCM Float Low-Latency)" else "Unavailable"
    )

    @Test
    fun buildRouteMatrix_alwaysMarksSoftwareVirtualMicSystemRestricted() {
        val routes = AudioCompatibilityEngine.buildRouteMatrix(
            micGranted = true,
            hasWired = true,
            hasUsb = true,
            hasBt = false,
            hal = sampleHal(inputMono16 = true),
            freeFirePkg = "com.dts.freefireth"
        )
        val virtualMic = routes.first { it.id == "direct_sw_virtual_mic" }
        assertEquals(RouteSupportLevel.SYSTEM_RESTRICTED, virtualMic.supportLevel)
        assertTrue(virtualMic.title.contains("com.dts.freefireth"))

        val localDsp = routes.first { it.id == "local_dsp_capture" }
        assertEquals(RouteSupportLevel.SUPPORTED, localDsp.supportLevel)

        val wired = routes.first { it.id == "wired_monitoring" }
        assertEquals(RouteSupportLevel.SUPPORTED, wired.supportLevel)

        val usb = routes.first { it.id == "usb_audio" }
        assertEquals(RouteSupportLevel.SUPPORTED, usb.supportLevel)

        val trrs = routes.first { it.id == "trrs_loopback" }
        assertEquals(RouteSupportLevel.HARDWARE_REQUIRED, trrs.supportLevel)
    }

    @Test
    fun buildRouteMatrix_reflectsDeniedMicAndMissingHardwareHonestly() {
        val routes = AudioCompatibilityEngine.buildRouteMatrix(
            micGranted = false,
            hasWired = false,
            hasUsb = false,
            hasBt = true,
            hal = sampleHal(inputMono16 = true),
            freeFirePkg = "com.dts.freefiremax"
        )
        assertEquals(
            RouteSupportLevel.SYSTEM_RESTRICTED,
            routes.first { it.id == "local_dsp_capture" }.supportLevel
        )
        assertEquals(
            RouteSupportLevel.HARDWARE_REQUIRED,
            routes.first { it.id == "wired_monitoring" }.supportLevel
        )
        assertEquals(
            RouteSupportLevel.HARDWARE_REQUIRED,
            routes.first { it.id == "usb_audio" }.supportLevel
        )
        assertEquals(
            RouteSupportLevel.SYSTEM_RESTRICTED,
            routes.first { it.id == "bluetooth_audio" }.supportLevel
        )
    }

    @Test
    fun buildRouteMatrix_marksLocalCaptureUnsupportedWhenPcm16Missing() {
        val routes = AudioCompatibilityEngine.buildRouteMatrix(
            micGranted = true,
            hasWired = false,
            hasUsb = false,
            hasBt = false,
            hal = sampleHal(inputMono16 = false),
            freeFirePkg = "com.dts.freefireth"
        )
        assertEquals(
            RouteSupportLevel.UNSUPPORTED,
            routes.first { it.id == "local_dsp_capture" }.supportLevel
        )
    }

    @Test
    fun deviceTypeLabel_mapsCommonAudioTypes() {
        assertEquals("Built-in Mic", AudioCompatibilityEngine.deviceTypeLabel(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertEquals("Built-in Speaker", AudioCompatibilityEngine.deviceTypeLabel(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals("Wired Headset (Mic + Out)", AudioCompatibilityEngine.deviceTypeLabel(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals("USB Audio Device", AudioCompatibilityEngine.deviceTypeLabel(AudioDeviceInfo.TYPE_USB_DEVICE))
        assertEquals("Bluetooth SCO (Voice)", AudioCompatibilityEngine.deviceTypeLabel(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
    }

    @Test
    fun biquadCoefficients_produceFiniteValuesAcrossSampleRates() {
        listOf(16000, 32000, 44100, 48000).forEach { sr ->
            val hpf = BiquadCoefficients.highPass(cutoffHz = 80f, sampleRateHz = sr)
            assertTrue(hpf.b0.isFinite() && hpf.b1.isFinite() && hpf.b2.isFinite())
            assertTrue(hpf.a1.isFinite() && hpf.a2.isFinite())

            val eq = BiquadCoefficients.peakingEq(centerHz = 3200f, gainDb = 6.0f, sampleRateHz = sr)
            assertTrue(eq.b0.isFinite() && eq.b1.isFinite() && eq.b2.isFinite())
            assertTrue(eq.a1.isFinite() && eq.a2.isFinite())
        }
    }

    @Test
    fun runtimeStatusAndPermissionState_defaultsAreHonest() {
        val status = AudioEngineRuntimeStatus()
        assertFalse(status.isActive)
        assertEquals(-1, status.audioSessionId)
        assertEquals("Granted", PermissionState.GRANTED.label)
        assertEquals("System Setting Required", PermissionState.SETTINGS_REQUIRED.label)
    }
}
