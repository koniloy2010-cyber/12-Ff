package com.example.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.XkbApplication
import com.example.service.VoiceEngineService
import com.example.ui.theme.CarbonBlack
import com.example.ui.theme.CharcoalBorder
import com.example.ui.theme.CharcoalCard
import com.example.ui.theme.CharcoalDark
import com.example.ui.theme.CharcoalElevated
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.FlameOrange
import com.example.ui.theme.MeterGreen
import com.example.ui.theme.MeterRed
import com.example.ui.theme.MeterYellow
import com.example.ui.theme.NeonCrimson
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.xkb.compat.CompatStatus
import com.example.xkb.permissions.PermissionManager
import com.example.xkb.permissions.PermissionRequirement
import com.example.xkb.permissions.PermissionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreeFireRoutingScreen(
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val compatEngine = remember {
        (context.applicationContext as XkbApplication).audioCompatibilityEngine
    }
    val scope = rememberCoroutineScope()

    val report by compatEngine.reportFlow.collectAsStateWithLifecycle()
    val lastInputTest by compatEngine.lastInputTestFlow.collectAsStateWithLifecycle()
    val lastOutputTest by compatEngine.lastOutputTestFlow.collectAsStateWithLifecycle()
    val isServiceRunning by VoiceEngineService.isServiceRunning.collectAsStateWithLifecycle()
    val engineStatus by VoiceEngineService.engineStatusFlow.collectAsStateWithLifecycle()
    val telemetry by VoiceEngineService.telemetryFlow.collectAsStateWithLifecycle()

    var isRunningProbe by remember { mutableStateOf(false) }

    fun refreshAsync() {
        scope.launch(Dispatchers.IO) {
            compatEngine.refreshDiagnostics()
        }
    }

    DisposableEffect(compatEngine) {
        compatEngine.startMonitoring()
        refreshAsync()
        onDispose {
            compatEngine.stopMonitoring()
        }
    }

    val runtimePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshAsync()
    }

    val settingsReturnLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        refreshAsync()
    }

    fun handlePermissionAction(item: PermissionRequirement) {
        when {
            item.isSpecialSettings -> {
                settingsReturnLauncher.launch(PermissionManager.createOverlaySettingsIntent(context))
            }
            item.permission == Manifest.permission.RECORD_AUDIO && item.isRuntimePromptable -> {
                runtimePermLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            }
            item.permission == Manifest.permission.POST_NOTIFICATIONS &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                item.isRuntimePromptable -> {
                runtimePermLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            }
            item.permission == Manifest.permission.POST_NOTIFICATIONS -> {
                settingsReturnLauncher.launch(PermissionManager.createNotificationSettingsIntent(context))
            }
            else -> {
                settingsReturnLauncher.launch(PermissionManager.createAppDetailsIntent(context))
            }
        }
    }

    fun runInputProbe() {
        if (isRunningProbe) return
        scope.launch {
            isRunningProbe = true
            withContext(Dispatchers.IO) {
                compatEngine.runInputRouteSelfTest()
                compatEngine.refreshDiagnostics()
            }
            isRunningProbe = false
        }
    }

    fun runOutputProbe() {
        if (isRunningProbe) return
        scope.launch {
            isRunningProbe = true
            withContext(Dispatchers.IO) {
                compatEngine.runOutputRouteSelfTest()
            }
            isRunningProbe = false
        }
    }

    fun runFullCompatibilityTest() {
        if (isRunningProbe) return
        scope.launch {
            isRunningProbe = true
            withContext(Dispatchers.IO) {
                compatEngine.refreshDiagnostics()
                compatEngine.runInputRouteSelfTest()
                compatEngine.runOutputRouteSelfTest()
                compatEngine.refreshDiagnostics()
            }
            isRunningProbe = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.SportsEsports,
                            contentDescription = "Free Fire Diagnostics",
                            tint = NeonCrimson,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "AUDIO COMPATIBILITY & ROUTING",
                                color = TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Live Hardware, HAL & Free Fire Diagnostics",
                                color = FlameOrange,
                                fontSize = 10.sp
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = TextPrimary
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { refreshAsync() },
                        modifier = Modifier.testTag("diag_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh Diagnostics",
                            tint = ElectricCyan
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CharcoalDark)
            )
        },
        containerColor = CarbonBlack
    ) { paddingValues ->
        val currentReport = report

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Architecture & Sandbox Disclosure Banner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(CharcoalCard)
                    .border(1.dp, FlameOrange.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Android Sandbox Disclosure",
                        tint = FlameOrange,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "ANDROID 10–16 AUDIO SANDBOX DISCLOSURE",
                            color = FlameOrange,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = "All results below are measured live from Android AudioManager, AudioRecord, AudioTrack, and system APIs. Stock Android prevents software-only virtual mic injection into Free Fire; no fake pass states or anti-cheat bypasses are used.",
                            color = TextSecondary,
                            fontSize = 10.sp,
                            lineHeight = 14.sp
                        )
                    }
                }
            }

            // 2. Live Engine & Hardware Optimization Card
            SectionHeader(
                title = "LIVE ENGINE & HARDWARE STATUS",
                subtitle = "Real-time telemetry from VoiceEngineService & HardwareOptimizer"
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CharcoalCard)
                    .border(
                        1.dp,
                        if (engineStatus.lastError != null) MeterRed.copy(alpha = 0.6f)
                        else if (isServiceRunning) MeterGreen.copy(alpha = 0.5f)
                        else CharcoalBorder,
                        RoundedCornerShape(12.dp)
                    )
                    .padding(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Memory,
                                contentDescription = "Engine Status",
                                tint = if (isServiceRunning) MeterGreen else ElectricCyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "DSP Engine Runtime",
                                color = TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        StatusBadge(
                            text = if (isServiceRunning) "ACTIVE" else "STANDBY",
                            color = if (isServiceRunning) MeterGreen else MeterYellow
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    KeyValueRow("DSP Backend", engineStatus.dspBackendLabel)
                    KeyValueRow(
                        "Native Library (.so)",
                        if (engineStatus.nativeLibraryLoaded) "Loaded (libxkb_dsp_engine.so)" else "Not Built (Kotlin DSP Active)",
                        if (engineStatus.nativeLibraryLoaded) MeterGreen else MeterYellow
                    )
                    KeyValueRow("Audio Source", engineStatus.audioSourceLabel)
                    KeyValueRow(
                        "Session ID",
                        if (engineStatus.audioSessionId > 0) engineStatus.audioSessionId.toString() else "Inactive"
                    )
                    KeyValueRow(
                        "Active Rate / Frame",
                        if (engineStatus.sampleRate > 0) "${engineStatus.sampleRate} Hz / ${engineStatus.frameSize} samples" else "Not running"
                    )
                    KeyValueRow(
                        "DSP Latency (Last / Peak)",
                        if (engineStatus.lastLatencyMicros > 0L || engineStatus.peakLatencyMicros > 0L) {
                            "%.2f / %.2f ms".format(
                                engineStatus.lastLatencyMicros / 1000.0,
                                engineStatus.peakLatencyMicros / 1000.0
                            )
                        } else {
                            "Idle"
                        }
                    )
                    if (currentReport != null) {
                        val hw = currentReport.hardware
                        KeyValueRow(
                            "Optimization Mode",
                            currentReport.optimizationProfile.mode.label,
                            ElectricCyan
                        )
                        if (hw != null) {
                            KeyValueRow(
                                "CPU / ABI",
                                "${hw.cpu.primaryArch.abiName} • ${hw.cpu.coreCount} cores"
                            )
                            KeyValueRow(
                                "RAM (Free / Total)",
                                "${hw.memory.availableRamMb} / ${hw.memory.totalRamMb} MB" +
                                    if (hw.memory.isLowRamDevice) " (Low-RAM)" else ""
                            )
                            KeyValueRow(
                                "Thermal State",
                                hw.thermalBattery.thermalState.label,
                                when {
                                    hw.thermalBattery.thermalState.severity >= 3 -> MeterRed
                                    hw.thermalBattery.thermalState.severity == 2 -> FlameOrange
                                    else -> MeterGreen
                                }
                            )
                        }
                    }
                    if (!engineStatus.lastError.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Last Error: ${engineStatus.lastError}",
                            color = MeterRed,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 14.sp
                        )
                    }
                }
            }

            if (currentReport == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = ElectricCyan)
                }
            } else {
                // 3. Permissions & System Access
                SectionHeader(
                    title = "PERMISSIONS & SYSTEM ACCESS",
                    subtitle = "Android ${currentReport.freeFireCompat.runtimeAndroidVersion} (API ${currentReport.freeFireCompat.runtimeSdkInt}) least-privilege audit"
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    currentReport.permissions.items.forEach { perm ->
                        val needsAction = perm.state == PermissionState.DENIED ||
                            perm.state == PermissionState.SETTINGS_REQUIRED
                        PermissionAuditCard(
                            item = perm,
                            onAction = if (needsAction) ({ handlePermissionAction(perm) }) else null
                        )
                    }
                }

                // 4. Detected Audio Input & Output Devices (Live AudioDeviceCallback)
                SectionHeader(
                    title = "AUDIO INPUT DEVICES (${currentReport.inputDevices.size})",
                    subtitle = "Auto-updates when headsets or USB interfaces connect/disconnect"
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (currentReport.inputDevices.isEmpty()) {
                        Text(
                            text = "No input devices reported by AudioManager.",
                            color = MeterYellow,
                            fontSize = 10.sp
                        )
                    } else {
                        currentReport.inputDevices.forEach { dev ->
                            AudioDeviceRowCard(device = dev, icon = Icons.Default.Mic)
                        }
                    }
                }

                SectionHeader(
                    title = "AUDIO OUTPUT DEVICES (${currentReport.outputDevices.size})",
                    subtitle = "Detected hardware paths for monitoring & loopback"
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (currentReport.outputDevices.isEmpty()) {
                        Text(
                            text = "No output devices reported by AudioManager.",
                            color = MeterYellow,
                            fontSize = 10.sp
                        )
                    } else {
                        currentReport.outputDevices.forEach { dev ->
                            AudioDeviceRowCard(device = dev, icon = Icons.Default.Headphones)
                        }
                    }
                }

                // 5. Audio HAL & Format Compatibility
                SectionHeader(
                    title = "AUDIO HAL & FORMAT COMPATIBILITY",
                    subtitle = "Hardware capability probe across AudioRecord, AudioTrack & native symbols"
                )
                val hal = currentReport.hal
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CharcoalCard)
                        .border(1.dp, CharcoalBorder, RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        KeyValueRow("HAL Output Rate", "${hal.propertyOutputSampleRateHz} Hz")
                        KeyValueRow("HAL Frames / Buffer", "${hal.propertyFramesPerBuffer} frames")
                        KeyValueRow("Supported Input Rates", hal.supportedInputRatesHz.ifEmpty { listOf() }.joinToString("/") + " Hz")
                        KeyValueRow("Supported Output Rates", hal.supportedOutputRatesHz.ifEmpty { listOf() }.joinToString("/") + " Hz")
                        KeyValueRow(
                            "Input Formats",
                            buildList {
                                if (hal.inputMonoPcm16Supported) add("Mono PCM16")
                                if (hal.inputStereoPcm16Supported) add("Stereo PCM16")
                                if (hal.inputMonoFloatSupported) add("Mono Float")
                            }.ifEmpty { listOf("None") }.joinToString(", ")
                        )
                        KeyValueRow(
                            "Output Formats",
                            buildList {
                                if (hal.outputMonoPcm16Supported) add("Mono PCM16")
                                if (hal.outputMonoFloatSupported) add("Mono Float")
                            }.ifEmpty { listOf("None") }.joinToString(", ")
                        )
                        KeyValueRow("Unprocessed Source", if (hal.supportsUnprocessedSource) "Supported" else "No")
                        KeyValueRow(
                            "AAudio / OpenSL Symbols",
                            when {
                                !hal.nativeLibraryLoaded -> "Unprobed (NDK .so not loaded)"
                                else -> "AAudio=${if (hal.aaudioSymbolAvailable) "OK" else "No"}, OpenSL=${if (hal.openSlEsSymbolAvailable) "OK" else "No"}"
                            },
                            if (hal.nativeLibraryLoaded) MeterGreen else MeterYellow
                        )
                        KeyValueRow("Recommended API", hal.recommendedApi, ElectricCyan)
                    }
                }

                // 6. Free Fire Compatibility Card
                SectionHeader(
                    title = "FREE FIRE TARGET COMPATIBILITY",
                    subtitle = "Decoupled inspection — zero game patching or anti-cheat bypass"
                )
                val ff = currentReport.freeFireCompat
                val ffColor = when (ff.status) {
                    CompatStatus.COMPATIBLE_LIMITED_SANDBOX -> MeterGreen
                    CompatStatus.TARGET_NOT_INSTALLED -> MeterYellow
                    CompatStatus.UNSUPPORTED_ANDROID_VERSION,
                    CompatStatus.UNSUPPORTED_ABI -> MeterRed
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CharcoalCard)
                        .border(1.dp, ffColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Compatibility Status",
                                color = TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            StatusBadge(text = ff.status.name.replace('_', ' '), color = ffColor)
                        }
                        ff.installedVariants.forEach { variant ->
                            val text = if (variant.installed) {
                                "Installed • v${variant.versionName ?: "?"} (${variant.versionCode})"
                            } else {
                                "Not detected"
                            }
                            KeyValueRow(
                                variant.displayName,
                                text,
                                if (variant.installed) MeterGreen else TextMuted
                            )
                        }
                        KeyValueRow("Primary Target", ff.primaryTargetPackage)
                        KeyValueRow("Anti-Cheat Bypass", "None (Safe)", MeterGreen)
                    }
                }

                // 7. Routing Compatibility Matrix
                SectionHeader(
                    title = "ROUTING COMPATIBILITY MATRIX",
                    subtitle = "Distinguishes permissions, hardware, and OS sandbox restrictions"
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    currentReport.routes.forEach { route ->
                        RouteCompatibilityCard(entry = route)
                    }
                }

                // Limitations summary
                if (currentReport.limitations.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(CharcoalCard)
                            .border(1.dp, CharcoalBorder, RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "MEASURED PLATFORM LIMITATIONS",
                                color = TextSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                            currentReport.limitations.forEach { lim ->
                                Text(
                                    text = "• $lim",
                                    color = TextMuted,
                                    fontSize = 9.sp,
                                    lineHeight = 13.sp
                                )
                            }
                        }
                    }
                }
            }

            // 8. Interactive Real Self-Test Suite
            SectionHeader(
                title = "INTERACTIVE HARDWARE SELF-TEST SUITE",
                subtitle = "Runs actual AudioRecord / AudioTrack probes with measured latency"
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(CharcoalElevated)
                    .border(1.dp, NeonCrimson.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Speed,
                            contentDescription = "Self Tests",
                            tint = NeonCrimson,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Real Audio Route Verification",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Button(
                        onClick = { runFullCompatibilityTest() },
                        enabled = !isRunningProbe,
                        colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = CarbonBlack),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("run_full_compat_test_button")
                    ) {
                        if (isRunningProbe) {
                            CircularProgressIndicator(
                                color = CarbonBlack,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("RUNNING REAL PROBES...", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        } else {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("RUN FULL COMPATIBILITY TEST", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { runInputProbe() },
                            enabled = !isRunningProbe,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("test_input_route_button")
                        ) {
                            Text("TEST INPUT (MIC)", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { runOutputProbe() },
                            enabled = !isRunningProbe,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("test_output_route_button")
                        ) {
                            Text("TEST OUTPUT (TONE)", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    lastInputTest?.let { SelfTestResultBox(it) }
                    lastOutputTest?.let { SelfTestResultBox(it) }

                    // Live loopback bound directly to VoiceEngineService.isServiceRunning
                    Button(
                        onClick = {
                            if (!isServiceRunning) {
                                if (PermissionManager.isGranted(context, Manifest.permission.RECORD_AUDIO)) {
                                    VoiceEngineService.startService(context)
                                } else {
                                    runtimePermLauncher.launch(PermissionManager.requiredRuntimePermissionsForEngine())
                                }
                            } else {
                                VoiceEngineService.stopService(context)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isServiceRunning) MeterRed else NeonCrimson
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("loopback_test_button")
                    ) {
                        Icon(
                            imageVector = if (isServiceRunning) Icons.Default.Stop else Icons.Default.Mic,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isServiceRunning) "STOP LIVE MIC LOOPBACK TEST" else "START LIVE MIC LOOPBACK TEST",
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        )
                    }

                    if (isServiceRunning) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Input RMS: ${(telemetry.inputLevelRms * 100).toInt()}%",
                                color = ElectricCyan,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Output RMS: ${(telemetry.outputLevelRms * 100).toInt()}%",
                                color = MeterGreen,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (telemetry.voiceActivityDetected) "VAD: SPEECH" else "VAD: SILENT",
                                color = if (telemetry.voiceActivityDetected) MeterGreen else TextMuted,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
