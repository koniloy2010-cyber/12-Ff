package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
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
import com.example.ui.theme.CharcoalBorder
import com.example.ui.theme.CharcoalCard
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.FlameOrange
import com.example.ui.theme.MeterGreen
import com.example.ui.theme.MeterRed
import com.example.ui.theme.MeterYellow
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.xkb.audio.AudioDeviceSummary
import com.example.xkb.audio.AudioSelfTestResult
import com.example.xkb.audio.RouteCompatibilityEntry
import com.example.xkb.audio.RouteSupportLevel
import com.example.xkb.permissions.PermissionRequirement
import com.example.xkb.permissions.PermissionState

@Composable
fun SectionHeader(title: String, subtitle: String? = null) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            color = TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = TextMuted,
                fontSize = 10.sp
            )
        }
    }
}

@Composable
fun KeyValueRow(label: String, value: String, valueColor: Color = TextPrimary) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = TextSecondary,
            fontSize = 10.sp,
            modifier = Modifier.weight(0.45f)
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(0.55f)
        )
    }
}

@Composable
fun StatusBadge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.16f), RoundedCornerShape(4.dp))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun PermissionAuditCard(
    item: PermissionRequirement,
    onAction: (() -> Unit)?
) {
    val (statusColor, statusText) = when (item.state) {
        PermissionState.GRANTED -> MeterGreen to "GRANTED"
        PermissionState.NOT_REQUIRED_ON_API -> ElectricCyan to "NOT REQUIRED"
        PermissionState.SETTINGS_REQUIRED -> FlameOrange to "SETTING REQUIRED"
        PermissionState.DENIED -> MeterRed to "DENIED"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CharcoalCard)
            .border(1.dp, statusColor.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    color = TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.rationale,
                    color = TextSecondary,
                    fontSize = 9.sp,
                    lineHeight = 13.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                StatusBadge(text = statusText, color = statusColor)
            }

            if (onAction != null) {
                Spacer(modifier = Modifier.width(8.dp))
                val label = if (item.isSpecialSettings) "Open" else "Grant"
                OutlinedButton(
                    onClick = onAction,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ElectricCyan),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 64.dp, minHeight = 48.dp)
                        .testTag("perm_action_${item.permission.substringAfterLast('.')}")
                ) {
                    Text(text = label, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun AudioDeviceRowCard(
    device: AudioDeviceSummary,
    icon: ImageVector
) {
    val ratesText = if (device.sampleRates.isEmpty()) {
        "System default"
    } else {
        device.sampleRates.joinToString("/") + " Hz"
    }
    val chText = if (device.channelCounts.isEmpty()) {
        "Default ch"
    } else {
        device.channelCounts.joinToString("/") + " ch"
    }
    val encText = buildList {
        if (device.supportsPcm16) add("PCM16")
        if (device.supportsPcmFloat) add("FLOAT")
    }.ifEmpty { listOf("HAL Default") }.joinToString(", ")

    val accent = when {
        device.typeLabel.contains("USB", ignoreCase = true) -> ElectricCyan
        device.typeLabel.contains("Wired", ignoreCase = true) -> MeterGreen
        device.typeLabel.contains("Bluetooth", ignoreCase = true) ||
            device.typeLabel.contains("BLE", ignoreCase = true) -> MeterYellow
        else -> TextSecondary
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(CharcoalCard)
            .border(1.dp, CharcoalBorder, RoundedCornerShape(10.dp))
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = device.typeLabel,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    color = TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${device.typeLabel} • $ratesText • $chText • $encText",
                    color = TextSecondary,
                    fontSize = 9.sp,
                    lineHeight = 13.sp
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            StatusBadge(text = "ID ${device.id}", color = accent)
        }
    }
}

@Composable
fun RouteCompatibilityCard(entry: RouteCompatibilityEntry) {
    val badgeColor = when (entry.supportLevel) {
        RouteSupportLevel.SUPPORTED -> MeterGreen
        RouteSupportLevel.HARDWARE_REQUIRED -> MeterYellow
        RouteSupportLevel.SYSTEM_RESTRICTED -> FlameOrange
        RouteSupportLevel.UNSUPPORTED -> MeterRed
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CharcoalCard)
            .border(1.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Column {
            Text(
                text = entry.title,
                color = TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusBadge(text = entry.supportLevel.label.uppercase(), color = badgeColor)
                Text(
                    text = entry.requirementCategory,
                    color = TextMuted,
                    fontSize = 9.sp
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = entry.detail,
                color = TextSecondary,
                fontSize = 10.sp,
                lineHeight = 14.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Recommendation: ${entry.recommendation}",
                color = ElectricCyan,
                fontSize = 9.sp,
                lineHeight = 13.sp
            )
        }
    }
}

@Composable
fun SelfTestResultBox(result: AudioSelfTestResult) {
    val color = if (result.passed) MeterGreen else MeterRed
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.1f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .padding(10.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = result.testName,
                    color = TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                StatusBadge(
                    text = if (result.passed) "PASS" else "FAIL",
                    color = color
                )
            }
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = result.detail,
                color = TextSecondary,
                fontSize = 9.sp,
                lineHeight = 13.sp
            )
            if (result.measuredLatencyMicros > 0L) {
                Spacer(modifier = Modifier.height(2.dp))
                val ms = result.measuredLatencyMicros / 1000.0
                Text(
                    text = "Measured latency: %.2f ms (%d µs)".format(ms, result.measuredLatencyMicros),
                    color = color,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
