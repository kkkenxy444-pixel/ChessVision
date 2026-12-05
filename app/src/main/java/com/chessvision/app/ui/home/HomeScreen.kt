package com.chessvision.app.ui.home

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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chessvision.app.core.FenPosition
import com.chessvision.app.engine.EngineAnalysis
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.ui.components.AnalysisResultCard
import com.chessvision.app.ui.components.ChessBoardPlaceholder
import com.chessvision.app.ui.components.EngineStatusBadge
import kotlinx.coroutines.launch

/**
 * Primary home screen with app header, engine status indicator, 8x8 board placeholder,
 * local Stockfish analysis readout, and primary action controls.
 */
@Composable
fun HomeScreen(
    engineStatus: EngineStatus = EngineStatus.OFFLINE,
    sampleFen: FenPosition = FenPosition.SAMPLE_ANALYSIS_POSITION,
    analysisResult: EngineAnalysis? = null,
    isAnalyzing: Boolean = false,
    errorMessage: String? = null,
    onStartAnalysisClick: () -> Unit = {},
    onStopAnalysisClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {}
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.SpaceBetween,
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
                    EngineStatusBadge(status = engineStatus)
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 8x8 Empty Chessboard Placeholder
                ChessBoardPlaceholder()

                Spacer(modifier = Modifier.height(16.dp))

                // Engine Analysis Output
                AnalysisResultCard(
                    sampleFen = sampleFen,
                    analysis = analysisResult,
                    isAnalyzing = isAnalyzing,
                    errorMessage = errorMessage
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Action Controls
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = {
                            if (isAnalyzing) {
                                onStopAnalysisClick()
                            } else {
                                onStartAnalysisClick()
                            }
                        },
                        enabled = engineStatus != EngineStatus.INITIALIZING,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(
                            imageVector = if (isAnalyzing) Icons.Default.Close else Icons.Default.PlayArrow,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                        Text(
                            text = if (isAnalyzing) "Stop Analysis" else "Start Analysis",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            onSettingsClick()
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar("Settings coming soon.")
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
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
