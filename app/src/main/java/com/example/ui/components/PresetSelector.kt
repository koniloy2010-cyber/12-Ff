package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.PresetType
import com.example.ui.theme.BrightGold
import com.example.ui.theme.CarbonBlack
import com.example.ui.theme.CharcoalBorder
import com.example.ui.theme.CharcoalCard
import com.example.ui.theme.CharcoalElevated
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.FlameOrange
import com.example.ui.theme.NeonCrimson
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun PresetSelector(
    selectedPreset: PresetType,
    onSelectPreset: (PresetType) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("preset_selector_section")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "SOUND PRESETS",
                color = TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            Text(
                text = "4 TUNED PROFILES",
                color = FlameOrange,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 2x2 Grid of Presets
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PresetCard(
                    preset = PresetType.NORMAL,
                    icon = Icons.Default.GraphicEq,
                    isSelected = selectedPreset == PresetType.NORMAL,
                    accentColor = ElectricCyan,
                    onClick = { onSelectPreset(PresetType.NORMAL) },
                    modifier = Modifier.weight(1f)
                )
                PresetCard(
                    preset = PresetType.MEDIUM,
                    icon = Icons.Default.Equalizer,
                    isSelected = selectedPreset == PresetType.MEDIUM,
                    accentColor = FlameOrange,
                    onClick = { onSelectPreset(PresetType.MEDIUM) },
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PresetCard(
                    preset = PresetType.LOUD_AND_CLEAR,
                    icon = Icons.Default.VolumeUp,
                    isSelected = selectedPreset == PresetType.LOUD_AND_CLEAR,
                    accentColor = NeonCrimson,
                    onClick = { onSelectPreset(PresetType.LOUD_AND_CLEAR) },
                    modifier = Modifier.weight(1f)
                )
                PresetCard(
                    preset = PresetType.EXTREME,
                    icon = Icons.Default.ElectricBolt,
                    isSelected = selectedPreset == PresetType.EXTREME,
                    accentColor = BrightGold,
                    isExtreme = true,
                    onClick = { onSelectPreset(PresetType.EXTREME) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun PresetCard(
    preset: PresetType,
    icon: ImageVector,
    isSelected: Boolean,
    accentColor: Color,
    isExtreme: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor = when {
        isSelected && isExtreme -> BrightGold
        isSelected -> accentColor
        else -> CharcoalBorder
    }

    val backgroundBrush = if (isSelected) {
        if (isExtreme) {
            Brush.verticalGradient(
                colors = listOf(
                    CharcoalElevated,
                    Color(0xFF2C1518)
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    CharcoalElevated,
                    accentColor.copy(alpha = 0.15f)
                )
            )
        }
    } else {
        Brush.verticalGradient(
            colors = listOf(CharcoalCard, CharcoalCard)
        )
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(backgroundBrush)
            .border(if (isSelected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(10.dp)
            .testTag("preset_${preset.name.lowercase()}")
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = icon,
                        contentDescription = preset.title,
                        tint = if (isSelected) accentColor else TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = preset.title,
                        color = if (isSelected) TextPrimary else TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (isSelected) {
                    Box(
                        modifier = Modifier
                            .background(accentColor, RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = "ACTIVE",
                            color = CarbonBlack,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = preset.subtitle,
                color = if (isSelected) accentColor else TextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )

            Spacer(modifier = Modifier.height(2.dp))

            Text(
                text = preset.description,
                color = TextSecondary,
                fontSize = 9.sp,
                maxLines = 2,
                lineHeight = 12.sp
            )

            if (isExtreme) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = "Limiter Protection",
                        tint = BrightGold,
                        modifier = Modifier.size(10.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = "Auto Anti-Clip Limiter Shield",
                        color = BrightGold,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}
