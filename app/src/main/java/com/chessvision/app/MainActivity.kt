package com.chessvision.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chessvision.app.overlay.OverlayPermissionHelper
import com.chessvision.app.overlay.OverlayService
import com.chessvision.app.runtime.ChessVisionRuntime
import com.chessvision.app.ui.ChessVisionController
import com.chessvision.app.ui.home.HomeScreen
import com.chessvision.app.ui.theme.ChessVisionTheme

/**
 * Entry point activity hosting the ChessVision Compose UI and coordinating screen capture,
 * floating overlay service, offline ONNX board recognition, manual board editing, and Stockfish.
 */
class MainActivity : ComponentActivity() {

    private enum class PendingNotificationTarget {
        SCREEN_CAPTURE,
        OVERLAY
    }

    private lateinit var controller: ChessVisionController
    private var pendingNotificationTarget: PendingNotificationTarget? = null

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        controller.onCapturePermissionResult(result.resultCode, result.data)
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val granted = OverlayPermissionHelper.canDrawOverlays(this)
        controller.updateOverlayPermission(granted)
        if (granted) {
            startOverlayWithNotificationCheck()
        } else {
            Toast.makeText(
                this,
                "Izin \"Tampilkan di atas aplikasi lain\" diperlukan untuk floating icon.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        val target = pendingNotificationTarget
        pendingNotificationTarget = null
        when (target) {
            PendingNotificationTarget.OVERLAY -> startOverlayService()
            PendingNotificationTarget.SCREEN_CAPTURE, null -> launchScreenCaptureConsent()
        }
    }

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> {
                controller.onForeground()
                controller.updateOverlayPermission(OverlayPermissionHelper.canDrawOverlays(this))
                if (ChessVisionRuntime.consumePendingCaptureConsent()) {
                    requestScreenCaptureWithNotificationCheck()
                }
            }
            Lifecycle.Event.ON_STOP -> controller.onBackground()
            else -> Unit
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        controller = ChessVisionController.create(applicationContext)
        controller.updateOverlayPermission(OverlayPermissionHelper.canDrawOverlays(this))
        lifecycle.addObserver(lifecycleObserver)

        setContent {
            val uiState by controller.uiState.collectAsState()

            ChessVisionTheme {
                HomeScreen(
                    uiState = uiState,
                    onStartCaptureClick = { requestScreenCaptureWithNotificationCheck() },
                    onStopCaptureClick = { controller.stopCapture() },
                    onStartOverlayClick = { requestOverlayStart() },
                    onStopOverlayClick = { stopOverlayService() },
                    onRescanClick = { controller.rescanNow() },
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

    private fun requestOverlayStart() {
        val canDraw = OverlayPermissionHelper.canDrawOverlays(this)
        controller.updateOverlayPermission(canDraw)
        if (!canDraw) {
            Toast.makeText(
                this,
                "Aktifkan izin tampilkan di atas aplikasi lain untuk ChessVision.",
                Toast.LENGTH_SHORT
            ).show()
            overlayPermissionLauncher.launch(OverlayPermissionHelper.createOverlaySettingsIntent(this))
            return
        }
        startOverlayWithNotificationCheck()
    }

    private fun startOverlayWithNotificationCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingNotificationTarget = PendingNotificationTarget.OVERLAY
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        startOverlayService()
    }

    private fun startOverlayService() {
        if (!OverlayPermissionHelper.canDrawOverlays(this)) return
        runCatching {
            ContextCompat.startForegroundService(this, OverlayService.createStartIntent(this))
        }.onFailure { throwable ->
            Toast.makeText(
                this,
                throwable.message ?: "Gagal menjalankan overlay service.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun stopOverlayService() {
        runCatching {
            startService(OverlayService.createStopIntent(this))
        }
    }

    private fun requestScreenCaptureWithNotificationCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingNotificationTarget = PendingNotificationTarget.SCREEN_CAPTURE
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
