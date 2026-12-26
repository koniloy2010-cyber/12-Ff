package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.AudioParameters
import com.example.data.model.LiveAudioTelemetry
import com.example.ui.theme.CarbonBlack
import com.example.ui.theme.CharcoalBorder
import com.example.ui.theme.CharcoalCard
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.FlameOrange
import com.example.ui.theme.MeterGreen
import com.example.ui.theme.MeterRed
import com.example.ui.theme.MeterYellow
import com.example.ui.theme.NeonCrimson
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.roundToInt

@Composable
fun AudioControlsSection(
    params: AudioParameters,
    telemetry: LiveAudioTelemetry,
    onUpdateParams: (AudioParameters) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("audio_controls_section")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "THREE-LAYER DSP CHAIN",
                color = TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )

            // Limiter & Clip Indicator
            Row(verticalAlignment = Alignment.CenterVertically) {
                val ledColor = when {
                    telemetry.isClippingDetected -> MeterRed
                    telemetry.isLimiterEngaged -> MeterYellow
                    else -> MeterGreen
                }
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(ledColor)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = when {
                        telemetry.isClippingDetected -> "CLIP GUARD"
                        telemetry.isLimiterEngaged -> "LIMITER ENGAGED"
                        else -> "PEAK SAFE"
                    },
                    color = ledColor,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Layer A: Original Live Voice
        LayerControlCard(
            title = "LAYER A: ORIGINAL LIVE VOICE",
            subtitle = "Preserves natural vocal identity & consonants with clarity EQ",
            icon = Icons.Default.Mic,
            accentColor = ElectricCyan,
            isEnabled = params.isVoiceEnabled,
            onToggleEnabled = { onUpdateParams(params.copy(isVoiceEnabled = it)) }
        ) {
            SliderRow(
                label = "Voice Clarity Gain",
                valueText = "${(params.voiceGain * 100).roundToInt()}%",
                value = params.voiceGain,
                range = 0.5f..2.2f,
                accentColor = ElectricCyan,
                onValueChange = { onUpdateParams(params.copy(voiceGain = it)) }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Layer B: DJ Gherr-Gherr
        LayerControlCard(
            title = "LAYER B: DJ GHERR-GHERR",
            subtitle = "Rich gritty subharmonic rumble with sidechain voice ducking",
            icon = Icons.Default.Radio,
            accentColor = FlameOrange,
            isEnabled = params.isGherrEnabled,
            onToggleEnabled = { onUpdateParams(params.copy(isGherrEnabled = it)) }
        ) {
            SliderRow(
                label = "Gherr Rumble Intensity",
                valueText = "${(params.djIntensity * 100).roundToInt()}%",
                value = params.djIntensity,
                range = 0.0f..1.0f,
                accentColor = FlameOrange,
                onValueChange = { onUpdateParams(params.copy(djIntensity = it)) }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Layer C: Speech-Synchronized Beat-Beat
        LayerControlCard(
            title = "LAYER C: SPEECH-SYNC BEAT-BEAT",
            subtitle = "Dynamic DJ punch pulses triggered strictly by speech onset & cadence",
            icon = Icons.Default.MusicNote,
            accentColor = NeonCrimson,
            isEnabled = params.isBeatEnabled,
            onToggleEnabled = { onUpdateParams(params.copy(isBeatEnabled = it)) }
        ) {
            SliderRow(
                label = "Speech Beat Sensitivity",
                valueText = "${(params.beatSensitivity * 100).roundToInt()}%",
                value = params.beatSensitivity,
                range = 0.0f..1.0f,
                accentColor = NeonCrimson,
                onValueChange = { onUpdateParams(params.copy(beatSensitivity = it)) }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Master Tone & EQ
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(CharcoalCard)
                .border(1.dp, CharcoalBorder, RoundedCornerShape(14.dp))
                .padding(12.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "Tone Equalizer",
                        tint = TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "MASTER TONE EQUALIZER",
                        color = TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                SliderRow(
                    label = "Bass Resonance (100Hz)",
                    valueText = "${(params.bassBoost * 100).roundToInt()}%",
                    value = params.bassBoost,
                    range = 0.5f..2.0f,
                    accentColor = FlameOrange,
                    onValueChange = { onUpdateParams(params.copy(bassBoost = it)) }
                )

                SliderRow(
                    label = "Treble Presence (5kHz)",
                    valueText = "${(params.trebleBoost * 100).roundToInt()}%",
                    value = params.trebleBoost,
                    range = 0.5f..2.0f,
                    accentColor = ElectricCyan,
                    onValueChange = { onUpdateParams(params.copy(trebleBoost = it)) }
                )
            }
        }
    }
}

@Composable
private fun LayerControlCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    isEnabled: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(CharcoalCard)
            .border(
                1.dp,
                if (isEnabled) accentColor.copy(alpha = 0.5f) else CharcoalBorder,
                RoundedCornerShape(14.dp)
            )
            .padding(12.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = if (isEnabled) accentColor else TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = title,
                            color = if (isEnabled) TextPrimary else TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = subtitle,
                            color = TextSecondary,
                            fontSize = 9.sp,
                            maxLines = 1
                        )
                    }
                }

                Switch(
                    checked = isEnabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = CarbonBlack,
                        checkedTrackColor = accentColor,
                        uncheckedThumbColor = TextMuted,
                        uncheckedTrackColor = CharcoalBorder
                    )
                )
            }

            if (isEnabled) {
                Spacer(modifier = Modifier.height(4.dp))
                content()
            }
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accentColor: Color,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                color = TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = valueText,
                color = accentColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = CharcoalBorder
            ),
            modifier = Modifier.height(28.dp)
        )
    }
}
