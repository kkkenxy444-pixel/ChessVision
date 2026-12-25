package com.chessvision.app.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chessvision.app.capture.CaptureState
import com.chessvision.app.core.AppSettings
import com.chessvision.app.ui.ChessVisionUiState
import com.chessvision.app.ui.components.CaptureStatusBadge
import com.chessvision.app.ui.components.EngineStatusBadge
import com.chessvision.app.ui.settings.SettingsDialog
import com.chessvision.app.ui.theme.BorderSubtle
import com.chessvision.app.ui.theme.StatusOffline
import com.chessvision.app.ui.theme.SurfaceDark
import com.chessvision.app.ui.theme.TextSecondary

/**
 * Simplified home screen for launching screen capture, floating overlay assistant, and settings.
 */
@Composable
fun HomeScreen(
    uiState: ChessVisionUiState,
    onStartCaptureClick: () -> Unit,
    onStopCaptureClick: () -> Unit,
    onStartOverlayClick: () -> Unit,
    onStopOverlayClick: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onResetSettings: () -> Unit
) {
    var showSettings by remember { mutableStateOf(false) }

    val isCaptureActive = uiState.captureState == CaptureState.ACTIVE
    val isCaptureBusy = uiState.captureState == CaptureState.REQUESTING_PERMISSION ||
        uiState.captureState == CaptureState.STARTING
    val activeError = uiState.modelError ?: uiState.captureError ?: uiState.engineError

    if (showSettings) {
        SettingsDialog(
            settings = uiState.settings,
            onUpdateSettings = onUpdateSettings,
            onResetDefaults = onResetSettings,
            onDismiss = { showSettings = false }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Title
                Text(
                    text = "ChessVision v3",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground
                )

                // Engine & Capture Status Chips
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    EngineStatusBadge(status = uiState.engineStatus)
                    CaptureStatusBadge(state = uiState.captureState)
                }

                if (activeError != null) {
                    Text(
                        text = activeError,
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusOffline,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Start / Stop Capture
                Button(
                    onClick = {
                        if (isCaptureActive) onStopCaptureClick() else onStartCaptureClick()
                    },
                    enabled = !isCaptureBusy && uiState.modelError == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isCaptureActive) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        contentColor = if (isCaptureActive) {
                            MaterialTheme.colorScheme.onSecondary
                        } else {
                            MaterialTheme.colorScheme.onPrimary
                        }
                    )
                ) {
                    Icon(
                        imageVector = if (isCaptureActive) Icons.Default.Close else Icons.Default.PlayArrow,
                        contentDescription = null
                    )
                    Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                    Text(
                        text = if (isCaptureActive) "Stop Capture" else "Start Capture",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // Start / Stop Floating Overlay
                Button(
                    onClick = {
                        if (uiState.isOverlayActive) onStopOverlayClick() else onStartOverlayClick()
                    },
                    enabled = uiState.modelError == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (uiState.isOverlayActive) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.secondary
                        },
                        contentColor = MaterialTheme.colorScheme.onSecondary
                    )
                ) {
                    Text(
                        text = if (uiState.isOverlayActive) {
                            "Stop Floating Overlay"
                        } else if (uiState.hasOverlayPermission) {
                            "Start Floating Overlay"
                        } else {
                            "Grant & Start Overlay"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // Settings
                OutlinedButton(
                    onClick = { showSettings = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = null
                    )
                    Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                }

                // 3-line usage guide
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = SurfaceDark,
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "1. Tekan Start Capture dan setujui izin rekam layar.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Text(
                            text = "2. Tekan Start Floating Overlay lalu buka aplikasi catur.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Text(
                            text = "3. Panah muncul otomatis saat giliranmu; tap bubble untuk scan ulang, tahan lama untuk menu.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }
    }
}
