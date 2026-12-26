package com.example.data.model

enum class PresetType(
    val title: String,
    val subtitle: String,
    val description: String,
    val isHighPower: Boolean = false
) {
    NORMAL(
        title = "NORMAL",
        subtitle = "Natural & Balanced",
        description = "Natural voice with light processing, subtle DJ resonance, and gentle speech-synced beat."
    ),
    MEDIUM(
        title = "MEDIUM",
        subtitle = "Punchy & Distinct",
        description = "Moderate loudness with noticeable gherr-gherr rumble and distinct rhythmic beat response."
    ),
    LOUD_AND_CLEAR(
        title = "LOUD & CLEAR",
        subtitle = "High Presence & Cut",
        description = "Elevated perceived loudness, heavy DJ presence, boosted vocal intelligibility and tight bass."
    ),
    EXTREME(
        title = "EXTREME",
        subtitle = "Maximum DJ Power",
        description = "Peak safe loudness, maximum gherr-gherr rumble, heavy speech-synced beat with adaptive anti-clip protection.",
        isHighPower = true
    )
}

data class AudioParameters(
    val preset: PresetType = PresetType.MEDIUM,
    val isMasterEnabled: Boolean = true,
    val isVoiceEnabled: Boolean = true,
    val isGherrEnabled: Boolean = true,
    val isBeatEnabled: Boolean = true,
    val voiceGain: Float = 1.15f,           // 0.5f to 2.5f
    val djIntensity: Float = 0.55f,         // 0.0f to 1.0f
    val beatSensitivity: Float = 0.60f,     // 0.0f to 1.0f
    val bassBoost: Float = 1.15f,           // 0.5f to 2.0f
    val trebleBoost: Float = 1.10f,         // 0.5f to 2.0f
    val compressorRatio: Float = 3.0f,      // 1.0f to 8.0f
    val compressorThresholdDb: Float = -18f,// -40f to -6f
    val adaptiveLimiterActive: Boolean = true,
    val extremeProtectionActive: Boolean = false
) {
    companion object {
        fun fromPreset(preset: PresetType): AudioParameters {
            return when (preset) {
                PresetType.NORMAL -> AudioParameters(
                    preset = PresetType.NORMAL,
                    voiceGain = 1.0f,
                    djIntensity = 0.28f,
                    beatSensitivity = 0.35f,
                    bassBoost = 1.0f,
                    trebleBoost = 1.0f,
                    compressorRatio = 2.0f,
                    compressorThresholdDb = -14f,
                    extremeProtectionActive = false
                )
                PresetType.MEDIUM -> AudioParameters(
                    preset = PresetType.MEDIUM,
                    voiceGain = 1.20f,
                    djIntensity = 0.58f,
                    beatSensitivity = 0.60f,
                    bassBoost = 1.20f,
                    trebleBoost = 1.15f,
                    compressorRatio = 3.5f,
                    compressorThresholdDb = -18f,
                    extremeProtectionActive = false
                )
                PresetType.LOUD_AND_CLEAR -> AudioParameters(
                    preset = PresetType.LOUD_AND_CLEAR,
                    voiceGain = 1.35f,
                    djIntensity = 0.78f,
                    beatSensitivity = 0.75f,
                    bassBoost = 1.30f,
                    trebleBoost = 1.30f,
                    compressorRatio = 4.5f,
                    compressorThresholdDb = -22f,
                    extremeProtectionActive = false
                )
                PresetType.EXTREME -> AudioParameters(
                    preset = PresetType.EXTREME,
                    voiceGain = 1.55f,
                    djIntensity = 0.95f,
                    beatSensitivity = 0.88f,
                    bassBoost = 1.45f,
                    trebleBoost = 1.40f,
                    compressorRatio = 6.0f,
                    compressorThresholdDb = -26f,
                    adaptiveLimiterActive = true,
                    extremeProtectionActive = true
                )
            }
        }
    }
}

data class LiveAudioTelemetry(
    val inputLevelRms: Float = 0f,         // 0.0 to 1.0
    val outputLevelRms: Float = 0f,        // 0.0 to 1.0
    val voiceActivityDetected: Boolean = false,
    val gherrActivityLevel: Float = 0f,    // 0.0 to 1.0
    val beatTriggerPulse: Float = 0f,      // 0.0 to 1.0 decay pulse
    val isLimiterEngaged: Boolean = false,
    val isClippingDetected: Boolean = false,
    val spectrumBands: List<Float> = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
)
