package com.example.xkb.ipc;

import com.example.xkb.ipc.IXkbEngineCallback;

interface IXkbAudioEngine {
    boolean startEngine(int sampleRate, int channelCount, int frameSize, boolean useTestTone);
    void stopEngine();
    void setDspEnabled(boolean enabled);
    void updateParameters(
        int masterGain,
        int loudnessTrim,
        int bass,
        int presence,
        int treble,
        int saturation,
        int compressor,
        int noiseReduction,
        boolean bypass
    );
    String getStatusJson();
    String getDiagnosticsLog();
    long ping();
    void registerCallback(IXkbEngineCallback callback);
    void unregisterCallback(IXkbEngineCallback callback);
}
