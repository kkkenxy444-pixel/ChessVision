package com.chessvision.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.chessvision.app.core.FenPosition
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineAnalysis
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.ui.home.HomeScreen
import com.chessvision.app.ui.theme.ChessVisionTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Entry point activity hosting the ChessVision Compose UI and managing the local engine lifecycle.
 */
class MainActivity : ComponentActivity() {

    private lateinit var chessEngine: ChessEngine
    private var analysisJob: Job? = null

    private var analysisResult by mutableStateOf<EngineAnalysis?>(null)
    private var isAnalyzing by mutableStateOf(false)
    private var analysisError by mutableStateOf<String?>(null)

    private val sampleFen = FenPosition.SAMPLE_ANALYSIS_POSITION

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        chessEngine = ChessEngine.forContext(applicationContext)
        lifecycleScope.launch {
            chessEngine.initialize()
        }

        setContent {
            val engineStatus by chessEngine.status.collectAsState()
            val engineError by chessEngine.lastError.collectAsState()

            ChessVisionTheme {
                HomeScreen(
                    engineStatus = engineStatus,
                    sampleFen = sampleFen,
                    analysisResult = analysisResult,
                    isAnalyzing = isAnalyzing,
                    errorMessage = analysisError ?: engineError,
                    onStartAnalysisClick = { startSampleAnalysis(engineStatus) },
                    onStopAnalysisClick = { stopAnalysis() }
                )
            }
        }
    }

    private fun startSampleAnalysis(currentStatus: EngineStatus) {
        if (isAnalyzing) return
        analysisError = null

        analysisJob = lifecycleScope.launch {
            if (currentStatus != EngineStatus.READY) {
                val initResult = chessEngine.initialize()
                if (initResult.isFailure) {
                    analysisError = initResult.exceptionOrNull()?.message
                    return@launch
                }
            }

            isAnalyzing = true
            try {
                val result = chessEngine.analyze(
                    fen = sampleFen.value,
                    depth = ChessEngine.DEFAULT_ANALYSIS_DEPTH
                )
                result.onSuccess {
                    analysisResult = it
                }.onFailure { err ->
                    analysisError = err.message ?: "Analysis failed."
                }
            } finally {
                isAnalyzing = false
            }
        }
    }

    private fun stopAnalysis() {
        lifecycleScope.launch {
            chessEngine.stop()
        }
    }

    override fun onDestroy() {
        analysisJob?.cancel()
        val engineToClose = chessEngine
        CoroutineScope(Dispatchers.IO).launch {
            engineToClose.close()
        }
        super.onDestroy()
    }
}
