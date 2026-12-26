package com.example.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.example.data.model.AudioParameters
import com.example.data.model.PresetType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences("xkb_voice_prefs", Context.MODE_PRIVATE)

    private val _parameters = MutableStateFlow(loadParameters())
    val parameters: StateFlow<AudioParameters> = _parameters.asStateFlow()

    private fun loadParameters(): AudioParameters {
        val presetName = prefs.getString(KEY_PRESET, PresetType.MEDIUM.name) ?: PresetType.MEDIUM.name
        val preset = try {
            PresetType.valueOf(presetName)
        } catch (e: Exception) {
            PresetType.MEDIUM
        }

        return AudioParameters(
            preset = preset,
            isMasterEnabled = prefs.getBoolean(KEY_MASTER_ENABLED, true),
            isVoiceEnabled = prefs.getBoolean(KEY_VOICE_ENABLED, true),
            isGherrEnabled = prefs.getBoolean(KEY_GHERR_ENABLED, true),
            isBeatEnabled = prefs.getBoolean(KEY_BEAT_ENABLED, true),
            voiceGain = prefs.getFloat(KEY_VOICE_GAIN, 1.20f),
            djIntensity = prefs.getFloat(KEY_DJ_INTENSITY, 0.58f),
            beatSensitivity = prefs.getFloat(KEY_BEAT_SENSITIVITY, 0.60f),
            bassBoost = prefs.getFloat(KEY_BASS_BOOST, 1.20f),
            trebleBoost = prefs.getFloat(KEY_TREBLE_BOOST, 1.15f),
            compressorRatio = prefs.getFloat(KEY_COMP_RATIO, 3.5f),
            compressorThresholdDb = prefs.getFloat(KEY_COMP_THRESH, -18f),
            adaptiveLimiterActive = prefs.getBoolean(KEY_LIMITER_ACTIVE, true),
            extremeProtectionActive = preset == PresetType.EXTREME
        )
    }

    fun applyPreset(preset: PresetType) {
        val newParams = AudioParameters.fromPreset(preset)
        _parameters.value = newParams
        saveParameters(newParams)
    }

    fun updateParameters(params: AudioParameters) {
        _parameters.value = params
        saveParameters(params)
    }

    fun setMasterEnabled(enabled: Boolean) {
        val updated = _parameters.value.copy(isMasterEnabled = enabled)
        _parameters.value = updated
        prefs.edit().putBoolean(KEY_MASTER_ENABLED, enabled).apply()
    }

    fun setVoiceEnabled(enabled: Boolean) {
        val updated = _parameters.value.copy(isVoiceEnabled = enabled)
        _parameters.value = updated
        prefs.edit().putBoolean(KEY_VOICE_ENABLED, enabled).apply()
    }

    fun setGherrEnabled(enabled: Boolean) {
        val updated = _parameters.value.copy(isGherrEnabled = enabled)
        _parameters.value = updated
        prefs.edit().putBoolean(KEY_GHERR_ENABLED, enabled).apply()
    }

    fun setBeatEnabled(enabled: Boolean) {
        val updated = _parameters.value.copy(isBeatEnabled = enabled)
        _parameters.value = updated
        prefs.edit().putBoolean(KEY_BEAT_ENABLED, enabled).apply()
    }

    private fun saveParameters(params: AudioParameters) {
        prefs.edit()
            .putString(KEY_PRESET, params.preset.name)
            .putBoolean(KEY_MASTER_ENABLED, params.isMasterEnabled)
            .putBoolean(KEY_VOICE_ENABLED, params.isVoiceEnabled)
            .putBoolean(KEY_GHERR_ENABLED, params.isGherrEnabled)
            .putBoolean(KEY_BEAT_ENABLED, params.isBeatEnabled)
            .putFloat(KEY_VOICE_GAIN, params.voiceGain)
            .putFloat(KEY_DJ_INTENSITY, params.djIntensity)
            .putFloat(KEY_BEAT_SENSITIVITY, params.beatSensitivity)
            .putFloat(KEY_BASS_BOOST, params.bassBoost)
            .putFloat(KEY_TREBLE_BOOST, params.trebleBoost)
            .putFloat(KEY_COMP_RATIO, params.compressorRatio)
            .putFloat(KEY_COMP_THRESH, params.compressorThresholdDb)
            .putBoolean(KEY_LIMITER_ACTIVE, params.adaptiveLimiterActive)
            .apply()
    }

    companion object {
        private const val KEY_PRESET = "key_preset"
        private const val KEY_MASTER_ENABLED = "key_master_enabled"
        private const val KEY_VOICE_ENABLED = "key_voice_enabled"
        private const val KEY_GHERR_ENABLED = "key_gherr_enabled"
        private const val KEY_BEAT_ENABLED = "key_beat_enabled"
        private const val KEY_VOICE_GAIN = "key_voice_gain"
        private const val KEY_DJ_INTENSITY = "key_dj_intensity"
        private const val KEY_BEAT_SENSITIVITY = "key_beat_sens"
        private const val KEY_BASS_BOOST = "key_bass_boost"
        private const val KEY_TREBLE_BOOST = "key_treble_boost"
        private const val KEY_COMP_RATIO = "key_comp_ratio"
        private const val KEY_COMP_THRESH = "key_comp_thresh"
        private const val KEY_LIMITER_ACTIVE = "key_limiter_active"
    }
}
