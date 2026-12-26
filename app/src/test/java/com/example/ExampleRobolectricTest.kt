package com.example

import com.example.data.model.AudioParameters
import com.example.data.model.PresetType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleRobolectricTest {

  @Test
  fun `verify audio presets configuration`() {
    val normal = AudioParameters.fromPreset(PresetType.NORMAL)
    assertEquals(PresetType.NORMAL, normal.preset)
    assertTrue(normal.voiceGain >= 1.0f)

    val medium = AudioParameters.fromPreset(PresetType.MEDIUM)
    assertEquals(PresetType.MEDIUM, medium.preset)
    assertTrue(medium.djIntensity > normal.djIntensity)

    val loud = AudioParameters.fromPreset(PresetType.LOUD_AND_CLEAR)
    assertEquals(PresetType.LOUD_AND_CLEAR, loud.preset)
    assertTrue(loud.voiceGain > medium.voiceGain)

    val extreme = AudioParameters.fromPreset(PresetType.EXTREME)
    assertEquals(PresetType.EXTREME, extreme.preset)
    assertTrue(extreme.extremeProtectionActive)
    assertTrue(extreme.djIntensity >= 0.9f)
  }

  @Test
  fun `verify audio parameters default state`() {
    val params = AudioParameters()
    assertTrue(params.isMasterEnabled)
    assertTrue(params.isVoiceEnabled)
    assertTrue(params.isGherrEnabled)
    assertTrue(params.isBeatEnabled)
    assertNotNull(params.preset)
  }
}
