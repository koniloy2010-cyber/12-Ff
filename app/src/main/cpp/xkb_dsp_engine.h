#pragma once

#include <atomic>
#include <cstdint>

namespace xkb::dsp {

constexpr int kMaxChannels = 2;
constexpr int kMaxFrameScratch = 4096;
constexpr int kDefaultSliderValue = 20;
constexpr float kLimiterCeilingLinear = 0.8912509f; // -1.0 dBFS safe ceiling

struct DspParametersSnapshot {
    int masterGain;       // 0..100, default 20
    int loudnessTrim;     // 0..100, default 20
    int bass;             // 0..100, default 20
    int presence;         // 0..100, default 20
    int treble;           // 0..100, default 20
    int saturation;       // 0..100, default 20
    int compressor;       // 0..100, default 20
    int noiseReduction;   // 0..100, default 20
    bool bypass;          // true = direct passthrough
};

struct DspTelemetrySnapshot {
    int64_t framesProcessed;
    int64_t lastLatencyMicros;
    int64_t peakLatencyMicros;
    float inputRms;
    float outputRms;
    float limiterGainReductionDb;
    int64_t clippedSamplesPrevented;
    int sampleRate;
    int channelCount;
};

struct BiquadCoeffs {
    float b0 = 1.0f;
    float b1 = 0.0f;
    float b2 = 0.0f;
    float a1 = 0.0f;
    float a2 = 0.0f;
};

struct BiquadState {
    float z1 = 0.0f;
    float z2 = 0.0f;

    void reset() noexcept {
        z1 = 0.0f;
        z2 = 0.0f;
    }

    inline float process(float x, const BiquadCoeffs& c) noexcept {
        // Transposed Direct Form II for numerical stability on ARM32/ARM64
        const float y = c.b0 * x + z1;
        z1 = c.b1 * x - c.a1 * y + z2;
        z2 = c.b2 * x - c.a2 * y;
        return y;
    }
};

/**
 * Lock-free, zero-allocation real-time C++ DSP engine.
 * Designed for low-RAM Android devices (Redmi A1+, Android 12, 2GB RAM).
 */
class XkbDspEngine {
public:
    XkbDspEngine() noexcept;

    bool configure(int sampleRate, int channelCount, int frameSize) noexcept;
    void resetState() noexcept;
    void updateParameters(const DspParametersSnapshot& params) noexcept;

    // Interleaved float PCM processing (in-place supported). Returns frames processed.
    int processFloatInterleaved(float* buffer, int frameCount) noexcept;

    // Interleaved signed 16-bit PCM processing (in-place supported). Returns frames processed.
    int processInt16Interleaved(int16_t* buffer, int frameCount) noexcept;

    DspTelemetrySnapshot getTelemetry() const noexcept;
    void resetTelemetry() noexcept;

private:
    static inline int clampSlider(int value) noexcept;
    static inline float dbToLinear(float db) noexcept;
    static inline float linearToDb(float lin) noexcept;

    void recomputeFiltersIfNeeded() noexcept;
    void computeLowShelf(BiquadCoeffs& out, float freqHz, float gainDb, float slope) const noexcept;
    void computePeaking(BiquadCoeffs& out, float freqHz, float gainDb, float q) const noexcept;
    void computeHighShelf(BiquadCoeffs& out, float freqHz, float gainDb, float slope) const noexcept;
    void computeHighPass(BiquadCoeffs& out, float freqHz, float q) const noexcept;

    // Atomic configuration & parameters (written from control/IPC thread, read from audio thread)
    std::atomic<int> sampleRate_{48000};
    std::atomic<int> channelCount_{1};
    std::atomic<int> frameSize_{256};

    std::atomic<int> masterGain_{kDefaultSliderValue};
    std::atomic<int> loudnessTrim_{kDefaultSliderValue};
    std::atomic<int> bass_{kDefaultSliderValue};
    std::atomic<int> presence_{kDefaultSliderValue};
    std::atomic<int> treble_{kDefaultSliderValue};
    std::atomic<int> saturation_{kDefaultSliderValue};
    std::atomic<int> compressor_{kDefaultSliderValue};
    std::atomic<int> noiseReduction_{kDefaultSliderValue};
    std::atomic<bool> bypass_{false};
    std::atomic<bool> filtersDirty_{true};

    // Audio-thread-only filter coefficients & state (no mutexes, no allocations)
    BiquadCoeffs hpCoeffs_;
    BiquadCoeffs bassCoeffs_;
    BiquadCoeffs presenceCoeffs_;
    BiquadCoeffs trebleCoeffs_;

    BiquadState hpState_[kMaxChannels];
    BiquadState bassState_[kMaxChannels];
    BiquadState presenceState_[kMaxChannels];
    BiquadState trebleState_[kMaxChannels];

    // Envelope followers (audio-thread-only)
    float noiseGateEnv_ = 0.0f;
    float noiseGateGain_ = 1.0f;
    float compEnv_ = 0.0f;
    float limiterGain_ = 1.0f;
    float smoothedMasterLin_ = 1.0f;
    float smoothedTrimLin_ = 1.0f;

    // Pre-allocated conversion scratch buffer for PCM16 <-> Float
    float scratchFloat_[kMaxFrameScratch * kMaxChannels]{};

    // Lock-free telemetry atomics
    std::atomic<int64_t> framesProcessed_{0};
    std::atomic<int64_t> lastLatencyMicros_{0};
    std::atomic<int64_t> peakLatencyMicros_{0};
    std::atomic<float> inputRms_{0.0f};
    std::atomic<float> outputRms_{0.0f};
    std::atomic<float> limiterGainReductionDb_{0.0f};
    std::atomic<int64_t> clippedSamplesPrevented_{0};
};

} // namespace xkb::dsp
