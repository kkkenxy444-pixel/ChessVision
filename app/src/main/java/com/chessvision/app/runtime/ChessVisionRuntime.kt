package com.chessvision.app.runtime

import android.content.Context
import com.chessvision.app.capture.MediaProjectionScreenCaptureController
import com.chessvision.app.capture.ScreenCaptureController
import com.chessvision.app.core.AppSettingsRepository
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.recognition.ChessBoardRecognizer
import com.chessvision.app.recognition.ModelLoadException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-scoped holder sharing one [AppSettingsRepository], [ScreenCaptureController],
 * [ChessBoardRecognizer], and [ChessEngine] instance between `MainActivity` and `OverlayService`.
 */
class ChessVisionRuntime private constructor(context: Context) {

    private val appContext = context.applicationContext
    val settingsRepository = AppSettingsRepository(appContext)
    val captureController: ScreenCaptureController = MediaProjectionScreenCaptureController(appContext)
    val recognizer: ChessBoardRecognizer = ChessBoardRecognizer.create(appContext)
    val chessEngine: ChessEngine = ChessEngine.forContext(appContext)

    /** Serializes frame recognition across `ChessVisionController` and `OverlayService`. */
    val recognitionMutex = Mutex()

    private val _modelError = MutableStateFlow<String?>(null)
    val modelError: StateFlow<String?> = _modelError.asStateFlow()

    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var initStarted = false

    fun setModelError(message: String?) {
        _modelError.value = message
    }

    fun ensureInitialized() {
        synchronized(this) {
            if (initStarted && chessEngine.status.value != EngineStatus.ERROR) {
                return
            }
            initStarted = true
        }
        val settings = settingsRepository.settings.value
        initScope.launch {
            val status = chessEngine.status.value
            if (status == EngineStatus.OFFLINE || status == EngineStatus.ERROR) {
                chessEngine.initialize(
                    threads = settings.engineThreads,
                    multiPv = ChessEngine.OVERLAY_MULTI_PV
                )
            }
        }
        initScope.launch {
            recognitionMutex.withLock {
                if (!recognizer.isReady()) {
                    try {
                        recognizer.warmUp(settings.cpuUsageMode.onnxThreads)
                        _modelError.value = null
                    } catch (e: ModelLoadException) {
                        _modelError.value = e.message
                    } catch (t: Throwable) {
                        _modelError.value = t.message ?: "Failed to initialize offline recognition model."
                    }
                }
            }
        }
    }

    private fun shutdown() {
        captureController.stopCapture()
        initScope.launch {
            runCatching { chessEngine.close() }
            runCatching { recognizer.close() }
        }
    }

    companion object {
        private val lock = Any()
        private var instance: ChessVisionRuntime? = null
        private var activeClients: Int = 0
        private val pendingCaptureConsent = AtomicBoolean(false)

        fun acquire(context: Context): ChessVisionRuntime {
            synchronized(lock) {
                val rt = instance ?: ChessVisionRuntime(context.applicationContext).also {
                    instance = it
                }
                activeClients++
                rt.ensureInitialized()
                return rt
            }
        }

        fun release(stopCaptureIfLast: Boolean = true) {
            val toShutdown: ChessVisionRuntime?
            synchronized(lock) {
                activeClients = (activeClients - 1).coerceAtLeast(0)
                if (activeClients == 0 && stopCaptureIfLast) {
                    toShutdown = instance
                    instance = null
                } else {
                    toShutdown = null
                }
            }
            toShutdown?.shutdown()
        }

        fun requestCaptureConsentFromOverlay() {
            pendingCaptureConsent.set(true)
        }

        fun consumePendingCaptureConsent(): Boolean {
            return pendingCaptureConsent.getAndSet(false)
        }
    }
}
