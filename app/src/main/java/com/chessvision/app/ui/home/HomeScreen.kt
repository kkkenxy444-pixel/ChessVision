package com.chessvision.app.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chessvision.app.capture.CapturePermissionState
import com.chessvision.app.capture.CaptureState
import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.ui.ChessVisionUiState
import com.chessvision.app.ui.components.AnalysisResultCard
import com.chessvision.app.ui.components.CaptureStatusBadge
import com.chessvision.app.ui.components.EngineStatusBadge
import com.chessvision.app.ui.components.InteractiveChessBoard
import com.chessvision.app.ui.components.SelectedSquareInspector
import com.chessvision.app.ui.components.SquareEditorPanel
import com.chessvision.app.ui.settings.SettingsDialog
import com.chessvision.app.ui.theme.BorderSubtle
import com.chessvision.app.ui.theme.PrimaryAccent
import com.chessvision.app.ui.theme.StatusInitializing
import com.chessvision.app.ui.theme.StatusOffline
import com.chessvision.app.ui.theme.SurfaceDark
import com.chessvision.app.ui.theme.TextSecondary

/**
 * Primary home screen connecting MediaProjection capture, offline ONNX board recognition,
 * interactive 8x8 chessboard inspection & manual editor, local Stockfish analysis, and settings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    uiState: ChessVisionUiState,
    onStartCaptureClick: () -> Unit,
    onStopCaptureClick: () -> Unit,
    onRescanClick: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onSquareClick: (Int) -> Unit,
    onEditSquare: (SquareContent) -> Unit,
    onUndoEditClick: () -> Unit,
    onResetEditsClick: () -> Unit,
    onFlipBoardClick: () -> Unit,
    onToggleSideClick: () -> Unit,
    onUseSampleClick: () -> Unit,
    onAnalyzePositionClick: () -> Unit,
    onStopAnalysisClick: () -> Unit,
    onConfirmUnreliableAnalysis: () -> Unit,
    onDismissReviewDialog: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onResetSettings: () -> Unit
) {
    var showSettings by remember { mutableStateOf(false) }

    val isCaptureActive = uiState.captureState == CaptureState.ACTIVE
    val isCaptureBusy = uiState.captureState == CaptureState.REQUESTING_PERMISSION ||
        uiState.captureState == CaptureState.STARTING

    val boardSquares = uiState.recognitionResult?.squares ?: uiState.activeFen.squares
    val boardConfidences = uiState.recognitionResult?.squareConfidences
    val manualMask = uiState.recognitionResult?.manualOverrideMask
    val boardOrientation = uiState.recognitionResult?.orientation ?: uiState.sampleOrientation
    val isBoardPlausible = uiState.recognitionResult?.plausible ?: uiState.activeFen.isPlausibleForChess()

    val permissionLabel = when (uiState.permissionState) {
        CapturePermissionState.NOT_REQUESTED -> "Screen Permission: Not Requested"
        CapturePermissionState.GRANTED -> "Screen Permission: Granted"
        CapturePermissionState.DENIED -> "Screen Permission: Denied"
        CapturePermissionState.REVOKED_BY_SYSTEM -> "Screen Permission: Stopped by System"
    }

    val combinedError = uiState.modelError ?: uiState.captureError ?: uiState.analysisError ?: uiState.engineError

    if (showSettings) {
        SettingsDialog(
            settings = uiState.settings,
            onUpdateSettings = onUpdateSettings,
            onResetDefaults = onResetSettings,
            onDismiss = { showSettings = false }
        )
    }

    if (uiState.pendingReviewConfirmation) {
        val rec = uiState.recognitionResult
        AlertDialog(
            onDismissRequest = onDismissReviewDialog,
            title = { Text("Confirm Board Position") },
            text = {
                Text(
                    "Recognition confidence is below your threshold " +
                        "(min ${((rec?.minConfidence ?: 0f) * 100).toInt()}%) or the board requires review. " +
                        "Inspect or edit highlighted squares and confirm before analyzing with Stockfish."
                )
            },
            dismissButton = {
                TextButton(onClick = onDismissReviewDialog) {
                    Text("Review Board")
                }
            },
            confirmButton = {
                TextButton(onClick = onConfirmUnreliableAnalysis) {
                    Text("Analyze Anyway")
                }
            }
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
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "ChessVision",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    EngineStatusBadge(status = uiState.engineStatus)
                }

                // Capture & Recognition Status Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = permissionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary
                    )
                    CaptureStatusBadge(state = uiState.captureState)
                }

                Text(
                    text = if (isCaptureActive && !uiState.isInBackground && !uiState.hasManualEdits) {
                        "${uiState.recognitionStatus} Switch to a chess app or split-screen to scan."
                    } else {
                        uiState.recognitionStatus
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (uiState.modelError != null || uiState.captureError != null) {
                        StatusOffline
                    } else {
                        TextSecondary
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                // Screen Capture Controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            if (isCaptureActive) onStopCaptureClick() else onStartCaptureClick()
                        },
                        enabled = !isCaptureBusy && uiState.modelError == null,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isCaptureActive) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.secondary
                            },
                            contentColor = MaterialTheme.colorScheme.onSecondary
                        )
                    ) {
                        Icon(
                            imageVector = if (isCaptureActive) Icons.Default.Close else Icons.Default.PlayArrow,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.padding(horizontal = 3.dp))
                        Text(
                            text = if (isCaptureActive) "Stop Capture" else "Start Capture",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    OutlinedButton(
                        onClick = onRescanClick,
                        enabled = isCaptureActive && !uiState.isRecognizing,
                        modifier = Modifier.height(46.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.padding(horizontal = 3.dp))
                        Text("Rescan", style = MaterialTheme.typography.labelLarge)
                    }
                }

                // Floating Overlay Arrow Permission / Live Auto-Analyze Status
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = SurfaceDark,
                    border = BorderStroke(
                        1.dp,
                        if (uiState.settings.floatingOverlayEnabled && !uiState.hasOverlayPermission) {
                            StatusInitializing
                        } else {
                            BorderSubtle
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            val overlayTitle = when {
                                !uiState.settings.floatingOverlayEnabled -> "Floating Arrow: Off"
                                uiState.hasOverlayPermission -> "Floating Arrow: Ready"
                                else -> "Floating Arrow: Permission Needed"
                            }
                            val autoSub = if (uiState.settings.autoAnalyzeOnMove) {
                                "Auto-analyze ON — continuously shows your best move"
                            } else {
                                "Auto-analyze OFF — tap Analyze Position manually"
                            }
                            Text(
                                text = overlayTitle,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = when {
                                    uiState.settings.floatingOverlayEnabled && uiState.hasOverlayPermission -> PrimaryAccent
                                    uiState.settings.floatingOverlayEnabled -> StatusInitializing
                                    else -> TextSecondary
                                }
                            )
                            Text(
                                text = autoSub,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                        if (uiState.settings.floatingOverlayEnabled && !uiState.hasOverlayPermission) {
                            TextButton(onClick = onRequestOverlayPermission) {
                                Text("Enable Overlay")
                            }
                        }
                    }
                }

                // Interactive 8x8 Chessboard
                InteractiveChessBoard(
                    squares = boardSquares,
                    squareConfidences = boardConfidences,
                    manualOverrideMask = manualMask,
                    confidenceThreshold = uiState.settings.confidenceThreshold,
                    orientation = boardOrientation,
                    selectedSquareIndex = uiState.selectedSquareIndex,
                    bestMove = uiState.analysisResult?.bestMove,
                    onSquareClick = onSquareClick
                )

                // Selected Square Inspector & Manual Square Editor
                val selectedIdx = uiState.selectedSquareIndex
                if (selectedIdx != null && selectedIdx in boardSquares.indices) {
                    SelectedSquareInspector(
                        squareIndex = selectedIdx,
                        piece = boardSquares[selectedIdx],
                        confidence = boardConfidences?.getOrNull(selectedIdx),
                        isManuallyEdited = manualMask?.getOrNull(selectedIdx) == true ||
                            (uiState.recognitionResult == null && uiState.hasManualEdits),
                        confidenceThreshold = uiState.settings.confidenceThreshold
                    )
                    SquareEditorPanel(
                        squareIndex = selectedIdx,
                        currentContent = boardSquares[selectedIdx],
                        onSelectContent = onEditSquare
                    )
                }

                // Board Interaction Controls
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = onFlipBoardClick,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Flip Board", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onToggleSideClick,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        val playSideText = if (uiState.sideToMove == FenPosition.Side.WHITE) {
                            "Play: White"
                        } else {
                            "Play: Black"
                        }
                        Text(playSideText, style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onUndoEditClick,
                        enabled = uiState.canUndoEdit,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Undo", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onResetEditsClick,
                        enabled = uiState.hasManualEdits,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Reset Changes", style = MaterialTheme.typography.labelMedium)
                    }
                    if (uiState.recognitionResult != null || uiState.hasManualEdits) {
                        OutlinedButton(
                            onClick = onUseSampleClick,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Sample FEN", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                // Recognition + Stockfish Result Card
                AnalysisResultCard(
                    activeFen = uiState.activeFen,
                    isSamplePosition = uiState.isSamplePosition,
                    hasManualEdits = uiState.hasManualEdits,
                    recognitionResult = uiState.recognitionResult,
                    analysis = uiState.analysisResult,
                    isAnalyzing = uiState.isAnalyzing,
                    errorMessage = combinedError
                )

                // Primary Actions: Analyze Position & Settings
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            if (uiState.isAnalyzing) onStopAnalysisClick() else onAnalyzePositionClick()
                        },
                        enabled = uiState.engineStatus != EngineStatus.INITIALIZING &&
                            (isBoardPlausible || uiState.isAnalyzing),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(
                            imageVector = if (uiState.isAnalyzing) Icons.Default.Close else Icons.Default.PlayArrow,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                        Text(
                            text = if (uiState.isAnalyzing) "Stop Analysis" else "Analyze Position",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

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
                }
            }
        }
    }
}
