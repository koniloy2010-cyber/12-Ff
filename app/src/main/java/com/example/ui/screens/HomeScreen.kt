package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.AudioParameters
import com.example.data.model.LiveAudioTelemetry
import com.example.data.model.PresetType
import com.example.service.FloatingOverlayService
import com.example.service.VoiceEngineService
import com.example.ui.components.AudioControlsSection
import com.example.ui.components.AudioSpectrumVisualizer
import com.example.ui.components.CreatorBadgeCard
import com.example.ui.components.PresetSelector
import com.example.ui.theme.BrightGold
import com.example.ui.theme.CarbonBlack
import com.example.ui.theme.CharcoalBorder
import com.example.ui.theme.CharcoalCard
import com.example.ui.theme.CharcoalDark
import com.example.ui.theme.CharcoalElevated
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.FlameOrange
import com.example.ui.theme.MeterGreen
import com.example.ui.theme.MeterRed
import com.example.ui.theme.NeonCrimson
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    isEngineRunning: Boolean,
    isOverlayRunning: Boolean,
    params: AudioParameters,
    telemetry: LiveAudioTelemetry,
    onToggleEngine: () -> Unit,
    onToggleOverlay: () -> Unit,
    onSelectPreset: (PresetType) -> Unit,
    onUpdateParams: (AudioParameters) -> Unit,
    onOpenRoutingScreen: () -> Unit,
    onOpenCreatorDialog: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    // Pulsing animation for the main power button when engine is active
    val infiniteTransition = rememberInfiniteTransition(label = "power_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = if (isEngineRunning) 1.08f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable(onClick = onOpenCreatorDialog)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.khaja_creator_logo),
                            contentDescription = "XKB KHAJA Logo",
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .border(1.5.dp, BrightGold, CircleShape),
                            contentScale = ContentScale.Crop
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "XKB KHAJA",
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .background(NeonCrimson, RoundedCornerShape(3.dp))
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        text = "AUTO VOICE",
                                        color = TextPrimary,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Text(
                                text = "Free Fire Focused Live DJ Mod",
                                color = FlameOrange,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenRoutingScreen) {
                        Icon(
                            imageVector = Icons.Default.SportsEsports,
                            contentDescription = "Free Fire Routing",
                            tint = NeonCrimson
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CharcoalDark)
            )
        },
        containerColor = CarbonBlack
    ) { paddingValues ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 14.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            // Creator acknowledgment card
            CreatorBadgeCard(onOpenCreatorDialog = onOpenCreatorDialog)

            Spacer(modifier = Modifier.height(12.dp))

            // Real-Time Audio Spectrum Visualizer
            AudioSpectrumVisualizer(
                telemetry = telemetry,
                isActive = isEngineRunning
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Hero Master Start / Stop Button Card
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp)),
                colors = CardDefaults.cardColors(containerColor = CharcoalDark),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (isEngineRunning) NeonCrimson else CharcoalBorder
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .scale(pulseScale)
                            .clip(CircleShape)
                            .background(
                                if (isEngineRunning) {
                                    Brush.radialGradient(
                                        colors = listOf(NeonCrimson, Color(0xFF880011))
                                    )
                                } else {
                                    Brush.radialGradient(
                                        colors = listOf(CharcoalElevated, CharcoalCard)
                                    )
                                }
                            )
                            .border(
                                2.5.dp,
                                if (isEngineRunning) BrightGold else CharcoalBorder,
                                CircleShape
                            )
                            .clickable(onClick = onToggleEngine)
                            .testTag("main_power_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PowerSettingsNew,
                            contentDescription = if (isEngineRunning) "Stop Voice Engine" else "Start Voice Engine",
                            tint = if (isEngineRunning) TextPrimary else TextMuted,
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = if (isEngineRunning) "VOICE ENGINE ACTIVE" else "VOICE ENGINE STANDBY",
                        color = if (isEngineRunning) NeonCrimson else TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.sp
                    )

                    Text(
                        text = if (isEngineRunning) {
                            "Preset [${params.preset.title}] • Live Low Latency (~8.7ms)"
                        } else {
                            "Tap to initiate live microphone capture & DJ effects"
                        },
                        color = if (isEngineRunning) FlameOrange else TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Floating Panel Free Fire Button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onToggleOverlay,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isOverlayRunning) MeterGreen else CharcoalElevated
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).testTag("floating_overlay_toggle")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Layers,
                                contentDescription = null,
                                tint = if (isOverlayRunning) CarbonBlack else ElectricCyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isOverlayRunning) "OVERLAY ACTIVE" else "FLOATING OVERLAY",
                                color = if (isOverlayRunning) CarbonBlack else TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        OutlinedButton(
                            onClick = onOpenRoutingScreen,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonCrimson),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).testTag("free_fire_routing_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.SportsEsports,
                                contentDescription = null,
                                tint = NeonCrimson,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "FREE FIRE SETUP",
                                color = TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Sound Presets (NORMAL, MEDIUM, LOUD & CLEAR, EXTREME)
            PresetSelector(
                selectedPreset = params.preset,
                onSelectPreset = onSelectPreset
            )

            Spacer(modifier = Modifier.height(14.dp))

            // 3-Layer Audio Controls
            AudioControlsSection(
                params = params,
                telemetry = telemetry,
                onUpdateParams = onUpdateParams
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Android 10-16 Compatibility & Security badge
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CharcoalCard)
                    .border(1.dp, CharcoalBorder, RoundedCornerShape(12.dp))
                    .padding(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = "Compatibility",
                        tint = MeterGreen,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "ANDROID 10 TO 16 COMPATIBLE ARCHITECTURE",
                            color = TextPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Foreground Service Type: Microphone • Local DSP • Zero data uploaded",
                            color = TextSecondary,
                            fontSize = 9.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}
