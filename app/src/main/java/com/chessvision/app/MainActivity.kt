package com.chessvision.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chessvision.app.ui.ChessVisionController
import com.chessvision.app.ui.home.HomeScreen
import com.chessvision.app.ui.theme.ChessVisionTheme

/**
 * Entry point activity hosting the ChessVision Compose UI and coordinating screen capture,
 * offline ONNX board recognition, floating overlay arrow, manual board editing, and Stockfish lifecycle.
 */
class MainActivity : ComponentActivity() {

    private lateinit var controller: ChessVisionController

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        controller.onCapturePermissionResult(result.resultCode, result.data)
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        controller.refreshOverlayPermission()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        launchScreenCaptureConsent()
    }

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> controller.onForeground()
            Lifecycle.Event.ON_STOP -> controller.onBackground()
            else -> Unit
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        controller = ChessVisionController.create(applicationContext)
        lifecycle.addObserver(lifecycleObserver)

        setContent {
            val uiState by controller.uiState.collectAsState()

            ChessVisionTheme {
                HomeScreen(
                    uiState = uiState,
                    onStartCaptureClick = { requestScreenCaptureWithNotificationCheck() },
                    onStopCaptureClick = { controller.stopCapture() },
                    onRescanClick = { controller.rescanNow() },
                    onRequestOverlayPermission = { requestOverlayPermission() },
                    onSquareClick = { idx -> controller.selectSquare(idx) },
                    onEditSquare = { content -> controller.editSelectedSquare(content) },
                    onUndoEditClick = { controller.undoEdit() },
                    onResetEditsClick = { controller.resetEdits() },
                    onFlipBoardClick = { controller.flipBoardOrientation() },
                    onToggleSideClick = { controller.toggleSideToMove() },
                    onUseSampleClick = { controller.useSamplePosition() },
                    onAnalyzePositionClick = { controller.requestAnalyzePosition() },
                    onStopAnalysisClick = { controller.stopAnalysis() },
                    onConfirmUnreliableAnalysis = { controller.confirmAnalyzeUnreliable() },
                    onDismissReviewDialog = { controller.dismissReviewConfirmation() },
                    onUpdateSettings = { transform -> controller.updateSettings(transform) },
                    onResetSettings = { controller.resetSettings() }
                )
            }
        }
    }

    private fun requestOverlayPermission() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
        }
    }

    private fun requestScreenCaptureWithNotificationCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        launchScreenCaptureConsent()
    }

    private fun launchScreenCaptureConsent() {
        runCatching {
            val intent = controller.createCapturePermissionIntent()
            screenCaptureLauncher.launch(intent)
        }.onFailure { throwable ->
            controller.onCaptureLaunchFailed(
                throwable.message ?: "Unable to launch system screen capture prompt."
            )
        }
    }

    override fun onDestroy() {
        lifecycle.removeObserver(lifecycleObserver)
        controller.releaseForDestroy(isChangingConfigurations = isChangingConfigurations)
        super.onDestroy()
    }
}
