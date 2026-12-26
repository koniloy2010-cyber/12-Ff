#include <jni.h>
#include <cstdint>
#include <cstdio>
#include "xkb_dsp_engine.h"
#include "xkb_hardware_optimizer.h"
#include "xkb_runtime_hook_engine.h"

namespace {
// Single cohesive native runtime instances (no duplicate global engines).
xkb::dsp::XkbDspEngine gDspEngine;
xkb::hook::XkbHookRuntimeEngine gHookRuntime;

jstring makeJString(JNIEnv* env, const char* text) noexcept {
    if (text == nullptr) return env->NewStringUTF("");
    return env->NewStringUTF(text);
}

xkb::hw::ThermalTier toThermalTier(jint raw) noexcept {
    switch (raw) {
        case 1:  return xkb::hw::ThermalTier::LIGHT;
        case 2:  return xkb::hw::ThermalTier::MODERATE;
        case 3:  return xkb::hw::ThermalTier::SEVERE;
        case 4:  return xkb::hw::ThermalTier::CRITICAL;
        default: return xkb::hw::ThermalTier::NONE;
    }
}

xkb::hook::HookTargetKind toHookKind(jint raw) noexcept {
    switch (raw) {
        case 1:  return xkb::hook::HookTargetKind::OWNED_AUDIO_STREAM;
        case 3:  return xkb::hook::HookTargetKind::SYMBOL_PROBE;
        case 4:  return xkb::hook::HookTargetKind::AUTHORIZED_HOST_BRIDGE;
        default: return xkb::hook::HookTargetKind::OWNED_CALLBACK;
    }
}

} // namespace

extern "C" {

// =========================================================================
// Preserved NativeDspBridge JNI entry points
// =========================================================================

JNIEXPORT jboolean JNICALL
Java_com_example_xkb_dsp_NativeDspBridge_nativeConfigure(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint sampleRate,
    jint channelCount,
    jint frameSize
) {
    return gDspEngine.configure(sampleRate, channelCount, frameSize) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_example_xkb_dsp_NativeDspBridge_nativeReset(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    gDspEngine.resetState();
    gDspEngine.resetTelemetry();
}

JNIEXPORT void JNICALL
Java_com_example_xkb_dsp_NativeDspBridge_nativeUpdateParameters(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint masterGain,
    jint loudnessTrim,
    jint bass,
    jint presence,
    jint treble,
    jint saturation,
    jint compressor,
    jint noiseReduction,
    jboolean bypass
) {
    xkb::dsp::DspParametersSnapshot params{
        masterGain,
        loudnessTrim,
        bass,
        presence,
        treble,
        saturation,
        compressor,
        noiseReduction,
        bypass == JNI_TRUE
    };
    gDspEngine.updateParameters(params);
}

JNIEXPORT jint JNICALL
Java_com_example_xkb_dsp_NativeDspBridge_nativeProcessFloat(
    JNIEnv* env,
    jobject /*thiz*/,
    jfloatArray buffer,
    jint frameCount
) {
    if (buffer == nullptr || frameCount <= 0) return 0;
    jfloat* ptr = static_cast<jfloat*>(env->GetPrimitiveArrayCritical(buffer, nullptr));
    if (ptr == nullptr) return 0;
    const int processed = gDspEngine.processFloatInterleaved(ptr, frameCount);
    env->ReleasePrimitiveArrayCritical(buffer, ptr, 0);
    return processed;
}

JNIEXPORT jint JNICALL
Java_com_example_xkb_dsp_NativeDspBridge_nativeProcessInt16(
    JNIEnv* env,
    jobject /*thiz*/,
    jshortArray buffer,
    jint frameCount
) {
    if (buffer == nullptr || frameCount <= 0) return 0;
    jshort* ptr = static_cast<jshort*>(env->GetPrimitiveArrayCritical(buffer, nullptr));
    if (ptr == nullptr) return 0;
    const int processed = gDspEngine.processInt16Interleaved(ptr, frameCount);
    env->ReleasePrimitiveArrayCritical(buffer, ptr, 0);
    return processed;
}

JNIEXPORT jint JNICALL
Java_com_example_xkb_dsp_NativeDspBridge_nativeProcessDirectFloatBuffer(
    JNIEnv* env,
    jobject /*thiz*/,
    jobject directBuffer,
    jint frameCount
) {
    if (directBuffer == nullptr || frameCount <= 0) return 0;
    void* addr = env->GetDirectBufferAddress(directBuffer);
    if (addr == nullptr) return 0;
    return gDspEngine.processFloatInterleaved(static_cast<float*>(addr), frameCount);
}

JNIEXPORT jdoubleArray JNICALL
Java_com_example_xkb_dsp_NativeDspBridge_nativeGetTelemetry(
    JNIEnv* env,
    jobject /*thiz*/
) {
    const auto t = gDspEngine.getTelemetry();
    jdoubleArray out = env->NewDoubleArray(9);
    if (out == nullptr) return nullptr;
    const jdouble values[9] = {
        static_cast<jdouble>(t.framesProcessed),
        static_cast<jdouble>(t.lastLatencyMicros),
        static_cast<jdouble>(t.peakLatencyMicros),
        static_cast<jdouble>(t.inputRms),
        static_cast<jdouble>(t.outputRms),
        static_cast<jdouble>(t.limiterGainReductionDb),
        static_cast<jdouble>(t.clippedSamplesPrevented),
        static_cast<jdouble>(t.sampleRate),
        static_cast<jdouble>(t.channelCount)
    };
    env->SetDoubleArrayRegion(out, 0, 9, values);
    return out;
}

JNIEXPORT jint JNICALL
Java_com_example_xkb_dsp_NativeDspBridge_nativeProbeAudioApis(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    const auto r = gHookRuntime.probeSystemApis();
    int mask = 0;
    if (r.aaudioAvailable) mask |= 1;
    if (r.aaudioBuilderSymbolFound) mask |= 2;
    if (r.openSlEsAvailable) mask |= 4;
    if (r.openSlEngineSymbolFound) mask |= 8;
    if (r.vulkanAvailable) mask |= 16;
    if (r.vulkanCreateInstanceFound) mask |= 32;
    if (r.gles3Available) mask |= 64;
    if (r.eglAvailable) mask |= 128;
    return mask;
}

// =========================================================================
// Replacement NativeHookRuntimeBridge JNI entry points
// =========================================================================

JNIEXPORT jint JNICALL
Java_com_example_xkb_hook_NativeHookRuntimeBridge_nativeInitRuntime(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    return static_cast<jint>(gHookRuntime.initialize());
}

JNIEXPORT void JNICALL
Java_com_example_xkb_hook_NativeHookRuntimeBridge_nativeShutdownRuntime(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    gHookRuntime.shutdown();
}

JNIEXPORT jboolean JNICALL
Java_com_example_xkb_hook_NativeHookRuntimeBridge_nativeIsRuntimeInitialized(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    return gHookRuntime.isInitialized() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_example_xkb_hook_NativeHookRuntimeBridge_nativeRegisterHook(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring id,
    jstring targetSymbol,
    jint kind,
    jint priority
) {
    if (id == nullptr) return static_cast<jint>(xkb::hook::HookStatusCode::ERR_INVALID_ARGUMENT);
    const char* idChars = env->GetStringUTFChars(id, nullptr);
    const char* symChars = (targetSymbol != nullptr) ? env->GetStringUTFChars(targetSymbol, nullptr) : nullptr;
    const auto code = gHookRuntime.registerHook(idChars, symChars, toHookKind(kind), priority, 0);
    if (symChars != nullptr) env->ReleaseStringUTFChars(targetSymbol, symChars);
    env->ReleaseStringUTFChars(id, idChars);
    return static_cast<jint>(code);
}

JNIEXPORT jint JNICALL
Java_com_example_xkb_hook_NativeHookRuntimeBridge_nativeUnregisterHook(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring id
) {
    if (id == nullptr) return static_cast<jint>(xkb::hook::HookStatusCode::ERR_INVALID_ARGUMENT);
    const char* idChars = env->GetStringUTFChars(id, nullptr);
    const auto code = gHookRuntime.unregisterHook(idChars);
    env->ReleaseStringUTFChars(id, idChars);
    return static_cast<jint>(code);
}

JNIEXPORT jint JNICALL
Java_com_example_xkb_hook_NativeHookRuntimeBridge_nativeSetHookEnabled(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring id,
    jboolean enabled
) {
    if (id == nullptr) return static_cast<jint>(xkb::hook::HookStatusCode::ERR_INVALID_ARGUMENT);
    const char* idChars = env->GetStringUTFChars(id, nullptr);
    const auto code = gHookRuntime.setHookEnabled(idChars, enabled == JNI_TRUE);
    env->ReleaseStringUTFChars(id, idChars);
    return static_cast<jint>(code);
}

JNIEXPORT void JNICALL
Java_com_example_xkb_hook_NativeHookRuntimeBridge_nativeRecordHookExecution(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring id,
    jlong elapsedNanos,
    jboolean succeeded
) {
    if (id == nullptr) return;
    const char* idChars = env->GetStringUTFChars(id, nullptr);
    const uint64_t safeNanos = (elapsedNanos > 0) ? static_cast<uint64_t>(elapsedNanos) : 0ULL;
    gHookRuntime.recordHookExecution(idChars, safeNanos, succeeded == JNI_TRUE);
    env->ReleaseStringUTFChars(id, idChars);
}

JNIEXPORT jstring JNICALL
Java_com_example_xkb_hook_NativeHookRuntimeBridge_nativeResolveSymbolJson(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring libraryName,
    jstring symbolName
) {
    if (libraryName == nullptr || symbolName == nullptr) {
        return makeJString(env, "{\"found\":false,\"status\":-3,\"error\":\"Null argument\"}");
    }
    const char* libChars = env->GetStringUTFChars(libraryName, nullptr);
    const char* symChars = env->GetStringUTFChars(symbolName, nullptr);
    const auto r = gHookRuntime.resolveDocumentedSymbol(libChars, symChars);
    env->ReleaseStringUTFChars(symbolName, symChars);
    env->ReleaseStringUTFChars(libraryName, libChars);

    char out[256];
    std::snprintf(
        out,
        sizeof(out),
        "{\"found\":%s,\"status\":%d,\"error\":\"%s\"}",
        r.found ? "true" : "false",
        static_cast<int>(r.status),
        r.error
    );
    return makeJString(env, out);
}

JNIEXPORT jstring JNICALL
Java_com_example_xkb_hook_NativeHookRuntimeBridge_nativeGetRuntimeStatusJson(
    JNIEnv* env,
    jobject /*thiz*/
) {
    char out[512];
    gHookRuntime.serializeStatusJson(out, static_cast<int32_t>(sizeof(out)));
    return makeJString(env, out);
}

JNIEXPORT jstring JNICALL
Java_com_example_xkb_hook_NativeHookRuntimeBridge_nativeDetectHardwareJson(
    JNIEnv* env,
    jobject /*thiz*/,
    jint thermalTier
) {
    char out[512];
    xkb::hw::serializeHardwareCapabilitiesJson(
        toThermalTier(thermalTier),
        out,
        static_cast<int32_t>(sizeof(out))
    );
    return makeJString(env, out);
}

} // extern "C"
