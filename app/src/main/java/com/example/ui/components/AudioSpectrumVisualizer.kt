package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

@Composable
fun AudioSpectrumVisualizer(
    telemetry: LiveAudioTelemetry,
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val bandCount = 8
    val bandAnimatables = remember {
        List(bandCount) { Animatable(0.05f) }
    }

    LaunchedEffect(telemetry.spectrumBands, isActive) {
        if (isActive) {
            telemetry.spectrumBands.forEachIndexed { index, targetValue ->
                if (index < bandAnimatables.size) {
                    val safeTarget = targetValue.coerceIn(0.05f, 1.0f)
                    bandAnimatables[index].animateTo(
                        targetValue = safeTarget,
                        animationSpec = tween(durationMillis = 65, easing = FastOutSlowInEasing)
                    )
                }
            }
        } else {
            bandAnimatables.forEach {
                it.animateTo(0.04f, animationSpec = tween(durationMillis = 200))
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(CharcoalCard, RoundedCornerShape(16.dp))
            .border(1.dp, CharcoalBorder, RoundedCornerShape(16.dp))
            .padding(14.dp)
            .testTag("audio_spectrum_visualizer")
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .background(
                                if (telemetry.voiceActivityDetected) MeterGreen else TextMuted,
                                RoundedCornerShape(4.dp)
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = if (telemetry.voiceActivityDetected) "SPEECH VAD: ACTIVE" else "VAD: QUIET",
                            color = CarbonBlack,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (telemetry.beatTriggerPulse > 0.2f) {
                        Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                        Box(
                            modifier = Modifier
                                .background(ElectricCyan, RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "BEAT SYNC",
                                color = CarbonBlack,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (telemetry.gherrActivityLevel > 0.15f) {
                        Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                        Box(
                            modifier = Modifier
                                .background(FlameOrange, RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "GHERR",
                                color = CarbonBlack,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Text(
                    text = if (isActive) "REAL-TIME DSP" else "DSP IDLE",
                    color = if (isActive) NeonCrimson else TextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Canvas drawing real spectrum bars
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(95.dp)
            ) {
                val canvasWidth = size.width
                val canvasHeight = size.height
                val spacing = 6.dp.toPx()
                val totalSpacing = spacing * (bandCount - 1)
                val barWidth = (canvasWidth - totalSpacing) / bandCount

                // Background grid lines
                val gridY1 = canvasHeight * 0.25f
                val gridY2 = canvasHeight * 0.50f
                val gridY3 = canvasHeight * 0.75f
                drawLine(Color(0xFF222634), Offset(0f, gridY1), Offset(canvasWidth, gridY1), strokeWidth = 1f)
                drawLine(Color(0xFF222634), Offset(0f, gridY2), Offset(canvasWidth, gridY2), strokeWidth = 1f)
                drawLine(Color(0xFF222634), Offset(0f, gridY3), Offset(canvasWidth, gridY3), strokeWidth = 1f)

                bandAnimatables.forEachIndexed { i, anim ->
                    val barHeight = (anim.value * canvasHeight).coerceAtLeast(4f)
                    val x = i * (barWidth + spacing)
                    val y = canvasHeight - barHeight

                    val gradient = Brush.verticalGradient(
                        colors = listOf(
                            NeonCrimson,
                            FlameOrange,
                            ElectricCyan
                        ),
                        startY = y,
                        endY = canvasHeight
                    )

                    drawRoundRect(
                        brush = gradient,
                        topLeft = Offset(x, y),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )

                    // Peak dot
                    drawCircle(
                        color = TextPrimary,
                        radius = 2.dp.toPx(),
                        center = Offset(x + barWidth / 2f, (y - 3.dp.toPx()).coerceAtLeast(2.dp.toPx()))
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Band frequency labels
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val labels = listOf("SUB", "BASS", "L-MID", "MID", "U-MID", "PRES", "BRILL", "AIR")
                labels.forEach { label ->
                    Text(
                        text = label,
                        color = TextSecondary,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
