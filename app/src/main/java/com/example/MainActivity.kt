package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.AudioParameters
import com.example.data.model.PresetType
import com.example.service.FloatingOverlayService
import com.example.service.VoiceEngineService
import com.example.ui.dialogs.CreatorInfoDialog
import com.example.ui.screens.FreeFireRoutingScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.CarbonBlack
import com.example.ui.theme.MyApplicationTheme

enum class ScreenState {
    HOME,
    ROUTING_DIAGNOSTICS
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val settingsRepo = (application as XkbApplication).settingsRepository

        setContent {
            MyApplicationTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = CarbonBlack
                ) {
                    var currentScreen by remember { mutableStateOf(ScreenState.HOME) }
                    var showCreatorDialog by remember { mutableStateOf(false) }

                    val isEngineRunning by VoiceEngineService.isServiceRunning.collectAsStateWithLifecycle()
                    val isOverlayRunning by FloatingOverlayService.isOverlayRunning.collectAsStateWithLifecycle()
                    val telemetry by VoiceEngineService.telemetryFlow.collectAsStateWithLifecycle()
                    val params by settingsRepo.parameters.collectAsStateWithLifecycle()

                    // Permissions launcher
                    val permissionsLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestMultiplePermissions()
                    ) { results ->
                        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true
                        if (micGranted) {
                            VoiceEngineService.startService(this)
                        } else {
                            Toast.makeText(
                                this,
                                "Microphone permission required for real-time voice processing",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }

                    // Overlay launcher
                    val overlayLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.StartActivityForResult()
                    ) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Settings.canDrawOverlays(this)) {
                            FloatingOverlayService.start(this)
                        } else {
                            Toast.makeText(
                                this,
                                "Floating overlay permission required for in-game controls",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }

                    fun toggleVoiceEngine() {
                        if (isEngineRunning) {
                            VoiceEngineService.stopService(this)
                        } else {
                            val hasMic = ContextCompat.checkSelfPermission(
                                this,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED

                            val permissionsToRequest = mutableListOf(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
                            }

                            if (hasMic) {
                                VoiceEngineService.startService(this)
                            } else {
                                permissionsLauncher.launch(permissionsToRequest.toTypedArray())
                            }
                        }
                    }

                    fun toggleFloatingOverlay() {
                        if (isOverlayRunning) {
                            FloatingOverlayService.stop(this)
                        } else {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                if (Settings.canDrawOverlays(this)) {
                                    FloatingOverlayService.start(this)
                                } else {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:$packageName")
                                    )
                                    overlayLauncher.launch(intent)
                                }
                            } else {
                                FloatingOverlayService.start(this)
                            }
                        }
                    }

                    when (currentScreen) {
                        ScreenState.HOME -> {
                            HomeScreen(
                                isEngineRunning = isEngineRunning,
                                isOverlayRunning = isOverlayRunning,
                                params = params,
                                telemetry = telemetry,
                                onToggleEngine = { toggleVoiceEngine() },
                                onToggleOverlay = { toggleFloatingOverlay() },
                                onSelectPreset = { preset -> settingsRepo.applyPreset(preset) },
                                onUpdateParams = { updated -> settingsRepo.updateParameters(updated) },
                                onOpenRoutingScreen = { currentScreen = ScreenState.ROUTING_DIAGNOSTICS },
                                onOpenCreatorDialog = { showCreatorDialog = true }
                            )
                        }

                        ScreenState.ROUTING_DIAGNOSTICS -> {
                            BackHandler {
                                currentScreen = ScreenState.HOME
                            }
                            FreeFireRoutingScreen(
                                onNavigateBack = { currentScreen = ScreenState.HOME }
                            )
                        }
                    }

                    if (showCreatorDialog) {
                        CreatorInfoDialog(onDismiss = { showCreatorDialog = false })
                    }
                }
            }
        }
    }
}
