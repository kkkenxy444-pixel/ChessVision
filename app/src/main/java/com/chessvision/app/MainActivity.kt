package com.chessvision.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.ui.home.HomeScreen
import com.chessvision.app.ui.theme.ChessVisionTheme

/**
 * Entry point activity hosting the ChessVision Compose UI.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ChessVisionTheme {
                HomeScreen(engineStatus = EngineStatus.OFFLINE)
            }
        }
    }
}
