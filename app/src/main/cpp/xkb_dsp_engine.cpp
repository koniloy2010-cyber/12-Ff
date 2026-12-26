#include "xkb_dsp_engine.h"

#include <algorithm>
#include <chrono>
#include <cmath>

namespace xkb::dsp {

namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kMinSampleRate = 8000.0f;
constexpr float kMaxSampleRate = 96000.0f;

// Maps a 0..100 slider with neutral point at 20 onto a smooth gain curve.
// 0 -> lowDb, 20 -> 0.0f dB, 100 -> highDb.
inline float mapSliderNeutralAt20(int slider, float lowDb, float highDb) noexcept {
    if (slider <= kDefaultSliderValue) {
        const float t = static_cast<float>(slider) / static_cast<float>(kDefaultSliderValue);
        return lowDb * (1.0f - t);
    }
    const float t = static_cast<float>(slider - kDefaultSliderValue) /
                    static_cast<float>(100 - kDefaultSliderValue);
    return highDb * t;
}

inline float coeffFromMs(float ms, int sampleRate) noexcept {
    if (ms <= 0.01f) return 0.0f;
    const float sr = std::clamp(static_cast<float>(sampleRate), kMinSampleRate, kMaxSampleRate);
    return std::exp(-1000.0f / (ms * sr));
}

} // namespace

XkbDspEngine::XkbDspEngine() noexcept {
    recomputeFiltersIfNeeded();
}

inline int XkbDspEngine::clampSlider(int value) noexcept {
    return std::clamp(value, 0, 100);
}

inline float XkbDspEngine::dbToLinear(float db) noexcept {
    return std::pow(10.0f, db * 0.05f);
}

inline float XkbDspEngine::linearToDb(float lin) noexcept {
    return 20.0f * std::log10(std::max(lin, 1e-6f));
}

bool XkbDspEngine::configure(int sampleRate, int channelCount, int frameSize) noexcept {
    if (sampleRate < 8000 || sampleRate > 96000) return false;
    if (channelCount < 1 || channelCount > kMaxChannels) return false;
    if (frameSize < 32 || frameSize > kMaxFrameScratch) return false;

    sampleRate_.store(sampleRate, std::memory_order_relaxed);
    channelCount_.store(channelCount, std::memory_order_relaxed);
    frameSize_.store(frameSize, std::memory_order_relaxed);
    filtersDirty_.store(true, std::memory_order_release);
    resetState();
    return true;
}

void XkbDspEngine::resetState() noexcept {
    for (int ch = 0; ch < kMaxChannels; ++ch) {
        hpState_[ch].reset();
        bassState_[ch].reset();
        presenceState_[ch].reset();
        trebleState_[ch].reset();
    }
    noiseGateEnv_ = 0.0f;
    noiseGateGain_ = 1.0f;
    compEnv_ = 0.0f;
    limiterGain_ = 1.0f;
}

void XkbDspEngine::updateParameters(const DspParametersSnapshot& params) noexcept {
    masterGain_.store(clampSlider(params.masterGain), std::memory_order_relaxed);
    loudnessTrim_.store(clampSlider(params.loudnessTrim), std::memory_order_relaxed);
    bass_.store(clampSlider(params.bass), std::memory_order_relaxed);
    presence_.store(clampSlider(params.presence), std::memory_order_relaxed);
    treble_.store(clampSlider(params.treble), std::memory_order_relaxed);
    saturation_.store(clampSlider(params.saturation), std::memory_order_relaxed);
    compressor_.store(clampSlider(params.compressor), std::memory_order_relaxed);
    noiseReduction_.store(clampSlider(params.noiseReduction), std::memory_order_relaxed);
    bypass_.store(params.bypass, std::memory_order_relaxed);
    filtersDirty_.store(true, std::memory_order_release);
}

void XkbDspEngine::computeHighPass(BiquadCoeffs& out, float freqHz, float q) const noexcept {
    const float sr = std::clamp(static_cast<float>(sampleRate_.load(std::memory_order_relaxed)),
                                kMinSampleRate, kMaxSampleRate);
    const float clampedFreq = std::clamp(freqHz, 20.0f, sr * 0.42f);
    const float w0 = 2.0f * kPi * clampedFreq / sr;
    const float cosW0 = std::cos(w0);
    const float alpha = std::sin(w0) / (2.0f * q);
    const float a0 = 1.0f + alpha;

    out.b0 = ((1.0f + cosW0) * 0.5f) / a0;
    out.b1 = (-(1.0f + cosW0)) / a0;
    out.b2 = ((1.0f + cosW0) * 0.5f) / a0;
    out.a1 = (-2.0f * cosW0) / a0;
    out.a2 = (1.0f - alpha) / a0;
}

void XkbDspEngine::computeLowShelf(BiquadCoeffs& out, float freqHz, float gainDb, float slope) const noexcept {
    const float sr = std::clamp(static_cast<float>(sampleRate_.load(std::memory_order_relaxed)),
                                kMinSampleRate, kMaxSampleRate);
    const float clampedFreq = std::clamp(freqHz, 20.0f, sr * 0.42f);
    const float a = std::pow(10.0f, gainDb / 40.0f);
    const float w0 = 2.0f * kPi * clampedFreq / sr;
    const float cosW0 = std::cos(w0);
    const float sinW0 = std::sin(w0);
    const float alpha = sinW0 * 0.5f * std::sqrt(std::max(0.0f, (a + 1.0f / a) * (1.0f / slope - 1.0f) + 2.0f));
    const float twoSqrtAAlpha = 2.0f * std::sqrt(a) * alpha;
    const float a0 = (a + 1.0f) + (a - 1.0f) * cosW0 + twoSqrtAAlpha;

    out.b0 = (a * ((a + 1.0f) - (a - 1.0f) * cosW0 + twoSqrtAAlpha)) / a0;
    out.b1 = (2.0f * a * ((a - 1.0f) - (a + 1.0f) * cosW0)) / a0;
    out.b2 = (a * ((a + 1.0f) - (a - 1.0f) * cosW0 - twoSqrtAAlpha)) / a0;
    out.a1 = (-2.0f * ((a - 1.0f) + (a + 1.0f) * cosW0)) / a0;
    out.a2 = ((a + 1.0f) + (a - 1.0f) * cosW0 - twoSqrtAAlpha) / a0;
}

void XkbDspEngine::computePeaking(BiquadCoeffs& out, float freqHz, float gainDb, float q) const noexcept {
    const float sr = std::clamp(static_cast<float>(sampleRate_.load(std::memory_order_relaxed)),
                                kMinSampleRate, kMaxSampleRate);
    const float clampedFreq = std::clamp(freqHz, 40.0f, sr * 0.42f);
    const float a = std::pow(10.0f, gainDb / 40.0f);
    const float w0 = 2.0f * kPi * clampedFreq / sr;
    const float cosW0 = std::cos(w0);
    const float alpha = std::sin(w0) / (2.0f * q);
    const float a0 = 1.0f + alpha / a;

    out.b0 = (1.0f + alpha * a) / a0;
    out.b1 = (-2.0f * cosW0) / a0;
    out.b2 = (1.0f - alpha * a) / a0;
    out.a1 = (-2.0f * cosW0) / a0;
    out.a2 = (1.0f - alpha / a) / a0;
}

void XkbDspEngine::computeHighShelf(BiquadCoeffs& out, float freqHz, float gainDb, float slope) const noexcept {
    const float sr = std::clamp(static_cast<float>(sampleRate_.load(std::memory_order_relaxed)),
                                kMinSampleRate, kMaxSampleRate);
    const float clampedFreq = std::clamp(freqHz, 100.0f, sr * 0.44f);
    const float a = std::pow(10.0f, gainDb / 40.0f);
    const float w0 = 2.0f * kPi * clampedFreq / sr;
    const float cosW0 = std::cos(w0);
    const float sinW0 = std::sin(w0);
    const float alpha = sinW0 * 0.5f * std::sqrt(std::max(0.0f, (a + 1.0f / a) * (1.0f / slope - 1.0f) + 2.0f));
    const float twoSqrtAAlpha = 2.0f * std::sqrt(a) * alpha;
    const float a0 = (a + 1.0f) - (a - 1.0f) * cosW0 + twoSqrtAAlpha;

    out.b0 = (a * ((a + 1.0f) + (a - 1.0f) * cosW0 + twoSqrtAAlpha)) / a0;
    out.b1 = (-2.0f * a * ((a - 1.0f) + (a + 1.0f) * cosW0)) / a0;
    out.b2 = (a * ((a + 1.0f) + (a - 1.0f) * cosW0 - twoSqrtAAlpha)) / a0;
    out.a1 = (2.0f * ((a - 1.0f) - (a + 1.0f) * cosW0)) / a0;
    out.a2 = ((a + 1.0f) - (a - 1.0f) * cosW0 - twoSqrtAAlpha) / a0;
}

void XkbDspEngine::recomputeFiltersIfNeeded() noexcept {
    if (!filtersDirty_.exchange(false, std::memory_order_acq_rel)) {
        return;
    }
    const float bassDb = mapSliderNeutralAt20(bass_.load(std::memory_order_relaxed), -4.0f, 9.0f);
    const float presDb = mapSliderNeutralAt20(presence_.load(std::memory_order_relaxed), -3.0f, 8.0f);
    const float trebDb = mapSliderNeutralAt20(treble_.load(std::memory_order_relaxed), -4.0f, 8.0f);

    computeHighPass(hpCoeffs_, 65.0f, 0.7071f);
    computeLowShelf(bassCoeffs_, 115.0f, bassDb, 0.85f);
    computePeaking(presenceCoeffs_, 2800.0f, presDb, 1.15f);
    computeHighShelf(trebleCoeffs_, 6500.0f, trebDb, 0.85f);
}

int XkbDspEngine::processFloatInterleaved(float* buffer, int frameCount) noexcept {
    if (buffer == nullptr || frameCount <= 0) return 0;

    const auto start = std::chrono::steady_clock::now();
    const int channels = std::clamp(channelCount_.load(std::memory_order_relaxed), 1, kMaxChannels);
    const int sr = sampleRate_.load(std::memory_order_relaxed);
    const int totalSamples = frameCount * channels;

    // Input RMS calculation
    double inSumSq = 0.0;
    for (int i = 0; i < totalSamples; ++i) {
        const float s = std::isfinite(buffer[i]) ? buffer[i] : 0.0f;
        buffer[i] = s;
        inSumSq += static_cast<double>(s) * static_cast<double>(s);
    }
    const float inRms = static_cast<float>(std::sqrt(inSumSq / static_cast<double>(totalSamples)));
    inputRms_.store(inRms, std::memory_order_relaxed);

    if (bypass_.load(std::memory_order_relaxed)) {
        outputRms_.store(inRms, std::memory_order_relaxed);
        limiterGainReductionDb_.store(0.0f, std::memory_order_relaxed);
        framesProcessed_.fetch_add(frameCount, std::memory_order_relaxed);
        const auto elapsedUs = std::chrono::duration_cast<std::chrono::microseconds>(
            std::chrono::steady_clock::now() - start).count();
        lastLatencyMicros_.store(elapsedUs, std::memory_order_relaxed);
        if (elapsedUs > peakLatencyMicros_.load(std::memory_order_relaxed)) {
            peakLatencyMicros_.store(elapsedUs, std::memory_order_relaxed);
        }
        return frameCount;
    }

    recomputeFiltersIfNeeded();

    const int masterSlider = masterGain_.load(std::memory_order_relaxed);
    const int trimSlider = loudnessTrim_.load(std::memory_order_relaxed);
    const int satSlider = saturation_.load(std::memory_order_relaxed);
    const int compSlider = compressor_.load(std::memory_order_relaxed);
    const int nrSlider = noiseReduction_.load(std::memory_order_relaxed);

    const float targetMasterLin = (masterSlider == 0)
        ? 0.0f
        : dbToLinear(mapSliderNeutralAt20(masterSlider, -18.0f, 12.0f));
    const float targetTrimLin = dbToLinear(mapSliderNeutralAt20(trimSlider, -6.0f, 8.0f));

    // Noise reduction gate parameters (0 = off, 20 = subtle, 100 = strong)
    const float nrAmount = static_cast<float>(nrSlider) * 0.01f;
    const float gateThresh = 0.002f + nrAmount * 0.030f; // linear RMS-ish threshold
    const float gateFloor = (nrSlider == 0) ? 1.0f : (1.0f - nrAmount * 0.85f);
    const float gateAttackCoeff = coeffFromMs(4.0f, sr);
    const float gateReleaseCoeff = coeffFromMs(95.0f, sr);

    // Saturation drive (0 = clean, 20 = mild warmth, 100 = rich harmonics)
    const float satWet = static_cast<float>(satSlider) * 0.0085f;
    const float satDrive = 1.0f + static_cast<float>(satSlider) * 0.035f;
    const float satNorm = 1.0f / std::max(0.2f, std::tanh(satDrive));

    // Soft-knee compressor parameters
    const float compStrength = static_cast<float>(compSlider) * 0.01f;
    const float compThreshDb = -10.0f - compStrength * 20.0f; // -10..-30 dBFS
    const float compRatio = 1.0f + compStrength * 5.0f;       // 1:1 .. 6:1
    const float compAttackCoeff = coeffFromMs(8.0f, sr);
    const float compReleaseCoeff = coeffFromMs(120.0f, sr);

    // Safe internal peak limiter (always active, ceiling -1.0 dBFS)
    const float limAttackCoeff = coeffFromMs(0.35f, sr);
    const float limReleaseCoeff = coeffFromMs(65.0f, sr);

    double outSumSq = 0.0;
    float minLimGain = 1.0f;
    int64_t clippedCount = 0;

    for (int f = 0; f < frameCount; ++f) {
        // Smooth gain ramps to avoid zipper noise
        smoothedMasterLin_ += 0.015f * (targetMasterLin - smoothedMasterLin_);
        smoothedTrimLin_ += 0.015f * (targetTrimLin - smoothedTrimLin_);

        // Linked stereo/mono level detection
        float framePeak = 0.0f;
        const int base = f * channels;
        for (int ch = 0; ch < channels; ++ch) {
            framePeak = std::max(framePeak, std::abs(buffer[base + ch]));
        }

        // 1. Noise Reduction (smooth downward expander)
        const float envCoeff = (framePeak > noiseGateEnv_) ? gateAttackCoeff : gateReleaseCoeff;
        noiseGateEnv_ = envCoeff * noiseGateEnv_ + (1.0f - envCoeff) * framePeak;
        const float targetGateGain = (nrSlider == 0 || noiseGateEnv_ >= gateThresh)
            ? 1.0f
            : std::max(gateFloor, noiseGateEnv_ / std::max(gateThresh, 1e-5f));
        noiseGateGain_ = 0.96f * noiseGateGain_ + 0.04f * targetGateGain;

        float postEqPeak = 0.0f;
        for (int ch = 0; ch < channels; ++ch) {
            float s = buffer[base + ch] * noiseGateGain_;

            // 2. DC / Sub-rumble HPF + 3-band EQ
            s = hpState_[ch].process(s, hpCoeffs_);
            s = bassState_[ch].process(s, bassCoeffs_);
            s = presenceState_[ch].process(s, presenceCoeffs_);
            s = trebleState_[ch].process(s, trebleCoeffs_);

            // 3. Controlled Saturation
            if (satWet > 0.001f) {
                const float driven = std::tanh(s * satDrive) * satNorm;
                s = s * (1.0f - satWet) + driven * satWet;
            }

            buffer[base + ch] = s;
            postEqPeak = std::max(postEqPeak, std::abs(s));
        }

        // 4. Linked Compressor
        const float cCoeff = (postEqPeak > compEnv_) ? compAttackCoeff : compReleaseCoeff;
        compEnv_ = cCoeff * compEnv_ + (1.0f - cCoeff) * postEqPeak;
        float compGainLin = 1.0f;
        if (compSlider > 0 && compEnv_ > 1e-5f) {
            const float levelDb = linearToDb(compEnv_);
            if (levelDb > compThreshDb) {
                const float overDb = levelDb - compThreshDb;
                const float reducedDb = overDb / compRatio;
                compGainLin = dbToLinear(reducedDb - overDb);
            }
        }

        // 5. Gain staging (Master + Loudness Trim) + Safe Peak Limiter
        const float combinedGain = compGainLin * smoothedMasterLin_ * smoothedTrimLin_;
        float preLimPeak = 0.0f;
        for (int ch = 0; ch < channels; ++ch) {
            const float s = buffer[base + ch] * combinedGain;
            buffer[base + ch] = s;
            preLimPeak = std::max(preLimPeak, std::abs(s));
        }

        float desiredLimGain = 1.0f;
        if (preLimPeak > kLimiterCeilingLinear) {
            desiredLimGain = kLimiterCeilingLinear / preLimPeak;
            clippedCount += channels;
        }
        const float lCoeff = (desiredLimGain < limiterGain_) ? limAttackCoeff : limReleaseCoeff;
        limiterGain_ = lCoeff * limiterGain_ + (1.0f - lCoeff) * desiredLimGain;
        minLimGain = std::min(minLimGain, limiterGain_);

        for (int ch = 0; ch < channels; ++ch) {
            float s = buffer[base + ch] * limiterGain_;
            // Absolute digital safety rail
            s = std::clamp(s, -0.995f, 0.995f);
            buffer[base + ch] = s;
            outSumSq += static_cast<double>(s) * static_cast<double>(s);
        }
    }

    const float outRms = static_cast<float>(std::sqrt(outSumSq / static_cast<double>(totalSamples)));
    outputRms_.store(outRms, std::memory_order_relaxed);
    limiterGainReductionDb_.store(std::min(0.0f, linearToDb(minLimGain)), std::memory_order_relaxed);
    if (clippedCount > 0) {
        clippedSamplesPrevented_.fetch_add(clippedCount, std::memory_order_relaxed);
    }
    framesProcessed_.fetch_add(frameCount, std::memory_order_relaxed);

    const auto elapsedUs = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now() - start).count();
    lastLatencyMicros_.store(elapsedUs, std::memory_order_relaxed);
    if (elapsedUs > peakLatencyMicros_.load(std::memory_order_relaxed)) {
        peakLatencyMicros_.store(elapsedUs, std::memory_order_relaxed);
    }

    return frameCount;
}

int XkbDspEngine::processInt16Interleaved(int16_t* buffer, int frameCount) noexcept {
    if (buffer == nullptr || frameCount <= 0) return 0;
    const int channels = std::clamp(channelCount_.load(std::memory_order_relaxed), 1, kMaxChannels);

    int processed = 0;
    while (processed < frameCount) {
        const int chunkFrames = std::min(frameCount - processed, kMaxFrameScratch);
        const int chunkSamples = chunkFrames * channels;
        const int offsetSamples = processed * channels;

        for (int i = 0; i < chunkSamples; ++i) {
            scratchFloat_[i] = static_cast<float>(buffer[offsetSamples + i]) * (1.0f / 32768.0f);
        }

        processFloatInterleaved(scratchFloat_, chunkFrames);

        for (int i = 0; i < chunkSamples; ++i) {
            const float clamped = std::clamp(scratchFloat_[i], -1.0f, 1.0f);
            buffer[offsetSamples + i] = static_cast<int16_t>(std::lrintf(clamped * 32767.0f));
        }
        processed += chunkFrames;
    }
    return processed;
}

DspTelemetrySnapshot XkbDspEngine::getTelemetry() const noexcept {
    return DspTelemetrySnapshot{
        framesProcessed_.load(std::memory_order_relaxed),
        lastLatencyMicros_.load(std::memory_order_relaxed),
        peakLatencyMicros_.load(std::memory_order_relaxed),
        inputRms_.load(std::memory_order_relaxed),
        outputRms_.load(std::memory_order_relaxed),
        limiterGainReductionDb_.load(std::memory_order_relaxed),
        clippedSamplesPrevented_.load(std::memory_order_relaxed),
        sampleRate_.load(std::memory_order_relaxed),
        channelCount_.load(std::memory_order_relaxed)
    };
}

void XkbDspEngine::resetTelemetry() noexcept {
    framesProcessed_.store(0, std::memory_order_relaxed);
    lastLatencyMicros_.store(0, std::memory_order_relaxed);
    peakLatencyMicros_.store(0, std::memory_order_relaxed);
    inputRms_.store(0.0f, std::memory_order_relaxed);
    outputRms_.store(0.0f, std::memory_order_relaxed);
    limiterGainReductionDb_.store(0.0f, std::memory_order_relaxed);
    clippedSamplesPrevented_.store(0, std::memory_order_relaxed);
}

} // namespace xkb::dsp
