package com.chessvision.app.ui

import android.content.Context
import android.content.Intent
import com.chessvision.app.capture.CapturePermissionState
import com.chessvision.app.capture.CaptureState
import com.chessvision.app.capture.ScreenCaptureController
import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.AppSettingsRepository
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.overlay.OverlayService
import com.chessvision.app.recognition.BoardRecognizer
import com.chessvision.app.recognition.ChessBoardRecognizer
import com.chessvision.app.recognition.ModelLoadException
import com.chessvision.app.runtime.ChessVisionRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChessVisionUiState(
    val captureState: CaptureState = CaptureState.IDLE,
    val permissionState: CapturePermissionState = CapturePermissionState.NOT_REQUESTED,
    val captureError: String? = null,
    val engineStatus: EngineStatus = EngineStatus.OFFLINE,
    val engineError: String? = null,
    val modelError: String? = null,
    val settings: AppSettings = AppSettings(),
    val hasOverlayPermission: Boolean = false,
    val isOverlayActive: Boolean = false
)

/**
 * Coordinates screen capture permission/lifecycle, floating overlay state, engine status,
 * and local settings for the home screen.
 */
class ChessVisionController(
    private val settingsRepository: AppSettingsRepository,
    private val captureController: ScreenCaptureController,
    private val recognizer: BoardRecognizer,
    private val chessEngine: ChessEngine,
    private val ownsRuntimeResources: Boolean = true,
    private val onReleaseRuntime: ((Boolean) -> Unit)? = null,
    private val runtimeModelError: StateFlow<String?>? = null
) : AutoCloseable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(
        ChessVisionUiState(settings = settingsRepository.settings.value)
    )
    val uiState: StateFlow<ChessVisionUiState> = _uiState.asStateFlow()

    init {
        observeStateFlows()
        initializeEngineAndModel()
    }

    private fun observeStateFlows() {
        scope.launch {
            settingsRepository.settings.collect { settings ->
                val captureIntervalMs = (settings.effectiveIntervalMs / 4L).coerceIn(150L, 350L)
                captureController.updateMinCaptureIntervalMs(captureIntervalMs)
                (recognizer as? ChessBoardRecognizer)?.configureThreads(settings.cpuUsageMode.onnxThreads)
                chessEngine.configureThreads(settings.engineThreads)
                _uiState.update { it.copy(settings = settings) }
            }
        }

        scope.launch {
            captureController.captureState.collect { capState ->
                _uiState.update { it.copy(captureState = capState) }
            }
        }

        scope.launch {
            captureController.permissionState.collect { permState ->
                _uiState.update { it.copy(permissionState = permState) }
            }
        }

        scope.launch {
            captureController.lastError.collect { err ->
                _uiState.update { it.copy(captureError = err) }
            }
        }

        scope.launch {
            chessEngine.status.collect { engStatus ->
                _uiState.update { it.copy(engineStatus = engStatus) }
            }
        }

        scope.launch {
            chessEngine.lastError.collect { err ->
                _uiState.update { it.copy(engineError = err) }
            }
        }

        scope.launch {
            OverlayService.isRunning.collect { running ->
                _uiState.update { it.copy(isOverlayActive = running) }
            }
        }

        runtimeModelError?.let { errorFlow ->
            scope.launch {
                errorFlow.collect { err ->
                    _uiState.update { it.copy(modelError = err) }
                }
            }
        }
    }

    private fun initializeEngineAndModel() {
        if (!ownsRuntimeResources) return
        val currentSettings = settingsRepository.settings.value
        scope.launch {
            chessEngine.initialize(
                threads = currentSettings.engineThreads,
                multiPv = ChessEngine.OVERLAY_MULTI_PV
            )
        }
        scope.launch {
            try {
                (recognizer as? ChessBoardRecognizer)?.warmUp(currentSettings.cpuUsageMode.onnxThreads)
                _uiState.update { it.copy(modelError = null) }
            } catch (e: ModelLoadException) {
                _uiState.update { it.copy(modelError = e.message) }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(modelError = t.message ?: "Failed to initialize offline recognition model.")
                }
            }
        }
    }

    fun createCapturePermissionIntent(): Intent {
        captureController.onPermissionRequestStarted()
        return captureController.createPermissionIntent()
    }

    fun onCapturePermissionResult(resultCode: Int, data: Intent?) {
        captureController.onPermissionResult(resultCode, data)
    }

    fun onCaptureLaunchFailed(message: String) {
        captureController.stopCapture()
        _uiState.update {
            it.copy(
                captureState = CaptureState.ERROR,
                captureError = message
            )
        }
    }

    fun stopCapture() {
        captureController.stopCapture()
    }

    fun updateOverlayPermission(granted: Boolean) {
        _uiState.update { it.copy(hasOverlayPermission = granted) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settingsRepository.update(transform)
    }

    fun resetSettings() {
        settingsRepository.resetDefaults()
    }

    fun releaseForDestroy(isChangingConfigurations: Boolean) {
        if (ownsRuntimeResources) {
            if (!isChangingConfigurations && !OverlayService.isRunning.value) {
                captureController.stopCapture()
            }
            val engineToClose = chessEngine
            val recognizerToClose = recognizer
            scope.cancel()
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { engineToClose.close() }
                runCatching { recognizerToClose.close() }
            }
        } else {
            scope.cancel()
            onReleaseRuntime?.invoke(isChangingConfigurations)
        }
    }

    override fun close() {
        releaseForDestroy(isChangingConfigurations = false)
    }

    companion object {
        fun create(context: Context): ChessVisionController {
            val runtime = ChessVisionRuntime.acquire(context.applicationContext)
            return ChessVisionController(
                settingsRepository = runtime.settingsRepository,
                captureController = runtime.captureController,
                recognizer = runtime.recognizer,
                chessEngine = runtime.chessEngine,
                ownsRuntimeResources = false,
                onReleaseRuntime = { isConfigChange ->
                    ChessVisionRuntime.release(stopCaptureIfLast = !isConfigChange)
                },
                runtimeModelError = runtime.modelError
            )
        }
    }
}
