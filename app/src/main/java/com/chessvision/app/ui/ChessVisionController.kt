package com.chessvision.app.ui

import android.content.Context
import android.content.Intent
import com.chessvision.app.capture.CapturePermissionState
import com.chessvision.app.capture.CaptureState
import com.chessvision.app.capture.ScreenCaptureController
import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.AppSettingsRepository
import com.chessvision.app.core.BoardEditorManager
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.BoardSnapshot
import com.chessvision.app.core.FenComposer
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import com.chessvision.app.core.TurnMode
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineAnalysis
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.overlay.OverlayService
import com.chessvision.app.overlay.OverlayTurnResolver
import com.chessvision.app.recognition.BoardRecognizer
import com.chessvision.app.recognition.ChessBoardRecognizer
import com.chessvision.app.recognition.FrameStabilizer
import com.chessvision.app.recognition.ModelLoadException
import com.chessvision.app.recognition.RecognitionPostProcessor
import com.chessvision.app.recognition.RecognitionResult
import com.chessvision.app.runtime.ChessVisionRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ChessVisionUiState(
    val captureState: CaptureState = CaptureState.IDLE,
    val permissionState: CapturePermissionState = CapturePermissionState.NOT_REQUESTED,
    val captureError: String? = null,
    val recognitionStatus: String = "Ready — tap Start Capture to scan a digital chessboard.",
    val isRecognizing: Boolean = false,
    val recognitionResult: RecognitionResult? = null,
    val activeFen: FenPosition = FenPosition.SAMPLE_ANALYSIS_POSITION,
    val isSamplePosition: Boolean = true,
    val sampleOrientation: BoardOrientation = BoardOrientation.WHITE_BOTTOM,
    val sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
    val selectedSquareIndex: Int? = null,
    val canUndoEdit: Boolean = false,
    val hasManualEdits: Boolean = false,
    val engineStatus: EngineStatus = EngineStatus.OFFLINE,
    val engineError: String? = null,
    val isAnalyzing: Boolean = false,
    val analysisResult: EngineAnalysis? = null,
    val analysisError: String? = null,
    val pendingReviewConfirmation: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val modelError: String? = null,
    val isInBackground: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val isOverlayActive: Boolean = false
)

/**
 * Coordinates screen capture, offline ONNX board recognition, manual board editing,
 * local settings, and Stockfish analysis.
 */
class ChessVisionController(
    private val settingsRepository: AppSettingsRepository,
    private val captureController: ScreenCaptureController,
    private val recognizer: BoardRecognizer,
    private val chessEngine: ChessEngine,
    private val recognizerMutex: Mutex = Mutex(),
    private val ownsRuntimeResources: Boolean = true,
    private val onReleaseRuntime: ((Boolean) -> Unit)? = null,
    private val runtimeModelError: StateFlow<String?>? = null
) : AutoCloseable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val stabilizer = FrameStabilizer()

    private val initialSnapshot = BoardSnapshot(
        recognitionResult = null,
        activeFen = FenPosition.SAMPLE_ANALYSIS_POSITION,
        isSamplePosition = true,
        sideToMove = settingsRepository.settings.value.turnMode.resolveSide(BoardOrientation.WHITE_BOTTOM),
        sampleOrientation = BoardOrientation.WHITE_BOTTOM
    )
    private val editorManager = BoardEditorManager(initialSnapshot)

    private val _uiState = MutableStateFlow(
        ChessVisionUiState(
            settings = settingsRepository.settings.value,
            sideToMove = settingsRepository.settings.value.turnMode.resolveSide(BoardOrientation.WHITE_BOTTOM)
        )
    )
    val uiState: StateFlow<ChessVisionUiState> = _uiState.asStateFlow()

    private var frameProcessingJob: Job? = null
    private var analysisJob: Job? = null
    private var lastProcessedTimeMs: Long = 0L

    init {
        observeStateFlows()
        initializeEngineAndModel()
    }

    private fun observeStateFlows() {
        scope.launch {
            settingsRepository.settings.collect { settings ->
                captureController.updateMinCaptureIntervalMs(settings.effectiveIntervalMs / 2)
                (recognizer as? ChessBoardRecognizer)?.configureThreads(settings.cpuUsageMode.onnxThreads)
                chessEngine.configureThreads(settings.engineThreads)
                _uiState.update { state ->
                    val effectiveOrientation = state.recognitionResult?.orientation ?: state.sampleOrientation
                    val resolvedTurn = settings.turnMode.resolveSide(effectiveOrientation)
                    val revalidatedRec = state.recognitionResult?.let { rec ->
                        val withThreshold = RecognitionPostProcessor.revalidateWithThreshold(
                            rec,
                            settings.confidenceThreshold
                        )
                        if (resolvedTurn != state.sideToMove) {
                            withThreshold.copy(
                                fen = FenComposer.composeFen(withThreshold.placement, resolvedTurn)
                            )
                        } else {
                            withThreshold
                        }
                    }
                    if (revalidatedRec != null) {
                        stabilizer.updateManually(revalidatedRec)
                    }
                    val updatedFen = if (resolvedTurn != state.sideToMove) {
                        revalidatedRec?.fen ?: FenComposer.composeFen(state.activeFen.placement, resolvedTurn)
                    } else {
                        state.activeFen
                    }
                    state.copy(
                        settings = settings,
                        sideToMove = resolvedTurn,
                        recognitionResult = revalidatedRec,
                        activeFen = updatedFen
                    )
                }
            }
        }

        scope.launch {
            captureController.captureState.collect { capState ->
                _uiState.update { state ->
                    val statusMsg = when (capState) {
                        CaptureState.IDLE -> if (state.recognitionResult == null && !state.hasManualEdits) {
                            "Ready — tap Start Capture to scan a digital chessboard."
                        } else {
                            state.recognitionStatus
                        }
                        CaptureState.REQUESTING_PERMISSION -> "Waiting for screen capture permission..."
                        CaptureState.STARTING -> "Starting screen capture service..."
                        CaptureState.ACTIVE -> if (state.hasManualEdits) {
                            "Capture active (paused over manual edits — tap Rescan to refresh)."
                        } else {
                            "Capture active — watching for a digital chessboard..."
                        }
                        CaptureState.STOPPED_BY_SYSTEM -> "Screen capture stopped by system."
                        CaptureState.ERROR -> "Screen capture encountered an error."
                    }
                    state.copy(
                        captureState = capState,
                        recognitionStatus = statusMsg,
                        isRecognizing = if (capState == CaptureState.ACTIVE) state.isRecognizing else false
                    )
                }

                if (capState == CaptureState.ACTIVE && !OverlayService.isRunning.value) {
                    startCaptureLoop()
                } else {
                    stopCaptureLoop()
                }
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
                if (running) {
                    stopCaptureLoop()
                } else if (captureController.state() == CaptureState.ACTIVE) {
                    startCaptureLoop()
                }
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
            chessEngine.initialize(threads = currentSettings.engineThreads)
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
                captureError = message,
                recognitionStatus = message
            )
        }
    }

    fun stopCapture() {
        stopCaptureLoop()
        captureController.stopCapture()
    }

    fun onForeground() {
        _uiState.update { it.copy(isInBackground = false) }
    }

    fun onBackground() {
        _uiState.update { it.copy(isInBackground = true) }
    }

    fun updateOverlayPermission(granted: Boolean) {
        _uiState.update { it.copy(hasOverlayPermission = granted) }
    }

    private fun startCaptureLoop() {
        if (frameProcessingJob?.isActive == true) return
        frameProcessingJob = scope.launch {
            captureController.frameNotifications.collect {
                if (captureController.state() != CaptureState.ACTIVE) return@collect
                if (_uiState.value.hasManualEdits) return@collect

                val intervalMs = _uiState.value.settings.effectiveIntervalMs
                val now = android.os.SystemClock.elapsedRealtime()
                val elapsed = now - lastProcessedTimeMs
                if (elapsed < intervalMs) {
                    delay(intervalMs - elapsed)
                }
                if (captureController.state() != CaptureState.ACTIVE) return@collect
                if (_uiState.value.hasManualEdits) return@collect

                processLatestFrame(forceAccept = false)
            }
        }
    }

    private fun stopCaptureLoop() {
        frameProcessingJob?.cancel()
        frameProcessingJob = null
    }

    fun rescanNow() {
        if (captureController.state() != CaptureState.ACTIVE) {
            _uiState.update {
                it.copy(recognitionStatus = "Start screen capture first to rescan the screen.")
            }
            return
        }
        scope.launch {
            val processed = processLatestFrame(forceAccept = true)
            if (!processed) {
                _uiState.update {
                    it.copy(recognitionStatus = "No fresh frame available yet. Switch to a board or wait a moment.")
                }
            }
        }
    }

    private suspend fun processLatestFrame(forceAccept: Boolean): Boolean {
        return recognizerMutex.withLock {
            if (captureController.state() != CaptureState.ACTIVE) return@withLock false
            if (!forceAccept && _uiState.value.hasManualEdits) return@withLock false

            val frame = captureController.acquireLatestFrame() ?: return@withLock false

            try {
                if (forceAccept) {
                    stabilizer.reset()
                }
                _uiState.update { it.copy(isRecognizing = true) }
                val settings = _uiState.value.settings
                val turn = _uiState.value.sideToMove

                val candidate = frame.consume { bitmap ->
                    recognizer.recognize(
                        bitmap = bitmap,
                        sideToMove = turn,
                        confidenceThreshold = settings.confidenceThreshold,
                        orientationMode = settings.orientationMode
                    )
                }

                // Discard result if capture was stopped while recognition was running.
                if (captureController.state() != CaptureState.ACTIVE) {
                    return@withLock false
                }

                lastProcessedTimeMs = android.os.SystemClock.elapsedRealtime()
                val outcome = stabilizer.onFrame(
                    candidate = candidate,
                    confidenceThreshold = settings.confidenceThreshold,
                    forceAccept = forceAccept
                )

                val previousPlacement = _uiState.value.recognitionResult?.placement
                val nextResult = outcome.activeResult?.let {
                    OverlayTurnResolver.applyTurn(it, settings.turnMode)
                }
                val placementChanged = nextResult != null && nextResult.placement != previousPlacement

                if (nextResult != null && (forceAccept || placementChanged || !editorManager.hasManualEdits)) {
                    editorManager.setBaseline(
                        BoardSnapshot(
                            recognitionResult = nextResult,
                            activeFen = nextResult.fen,
                            isSamplePosition = false,
                            sideToMove = nextResult.fen.sideToMove,
                            sampleOrientation = nextResult.orientation
                        )
                    )
                }

                _uiState.update { state ->
                    state.copy(
                        isRecognizing = false,
                        modelError = null,
                        recognitionStatus = outcome.message,
                        recognitionResult = nextResult,
                        activeFen = nextResult?.fen ?: state.activeFen,
                        sideToMove = nextResult?.fen?.sideToMove ?: state.sideToMove,
                        isSamplePosition = nextResult == null && state.isSamplePosition,
                        canUndoEdit = editorManager.canUndo,
                        hasManualEdits = editorManager.hasManualEdits,
                        analysisResult = if (placementChanged || forceAccept) null else state.analysisResult,
                        analysisError = if (placementChanged || forceAccept) null else state.analysisError,
                        selectedSquareIndex = if (placementChanged) null else state.selectedSquareIndex
                    )
                }
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: ModelLoadException) {
                _uiState.update {
                    it.copy(
                        isRecognizing = false,
                        modelError = e.message,
                        recognitionStatus = e.message ?: "Recognition model error."
                    )
                }
                false
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isRecognizing = false,
                        recognitionStatus = t.message ?: "Failed to process captured frame."
                    )
                }
                false
            }
        }
    }

    fun selectSquare(index: Int?) {
        _uiState.update { state ->
            val next = if (index == state.selectedSquareIndex) null else index
            state.copy(selectedSquareIndex = next)
        }
    }

    fun editSelectedSquare(newContent: SquareContent) {
        val state = _uiState.value
        val selectedIdx = state.selectedSquareIndex ?: return
        val currentSnapshot = snapshotFromState(state)
        val editedSnapshot = editorManager.editSquare(
            current = currentSnapshot,
            squareIndex = selectedIdx,
            newContent = newContent,
            confidenceThreshold = state.settings.confidenceThreshold
        )
        if (editedSnapshot === currentSnapshot) return

        editedSnapshot.recognitionResult?.let { stabilizer.updateManually(it) }
        applySnapshotToState(
            snapshot = editedSnapshot,
            statusMessage = buildEditedStatusMessage(editedSnapshot)
        )
    }

    fun undoEdit() {
        val previous = editorManager.undo() ?: return
        previous.recognitionResult?.let { stabilizer.updateManually(it) } ?: stabilizer.reset()
        applySnapshotToState(
            snapshot = previous,
            statusMessage = if (editorManager.hasManualEdits) {
                buildEditedStatusMessage(previous)
            } else {
                "Restored previous board state."
            }
        )
    }

    fun resetEdits() {
        val base = editorManager.resetChanges()
        base.recognitionResult?.let { stabilizer.updateManually(it) } ?: stabilizer.reset()
        applySnapshotToState(
            snapshot = base,
            statusMessage = "Reset manual edits to original position."
        )
    }

    fun flipBoardOrientation() {
        val state = _uiState.value
        val threshold = state.settings.confidenceThreshold
        val current = state.recognitionResult
        if (current != null) {
            val flipped = OverlayTurnResolver.applyTurn(
                RecognitionPostProcessor.flipResultOrientation(current, threshold),
                state.settings.turnMode
            )
            stabilizer.updateManually(flipped)
            val nextSnapshot = snapshotFromState(state).copy(
                recognitionResult = flipped,
                activeFen = flipped.fen,
                sideToMove = flipped.fen.sideToMove
            )
            if (!editorManager.hasManualEdits) {
                editorManager.setBaseline(nextSnapshot)
            }
            _uiState.update { s ->
                s.copy(
                    recognitionResult = flipped,
                    activeFen = flipped.fen,
                    sideToMove = flipped.fen.sideToMove,
                    analysisResult = null,
                    analysisError = null,
                    selectedSquareIndex = s.selectedSquareIndex?.let { 63 - it },
                    recognitionStatus = "Board flipped (${flipped.orientation.name.lowercase().replace('_', ' ')})."
                )
            }
        } else {
            _uiState.update { s ->
                val nextOrientation = if (s.sampleOrientation == BoardOrientation.WHITE_BOTTOM) {
                    BoardOrientation.BLACK_BOTTOM
                } else {
                    BoardOrientation.WHITE_BOTTOM
                }
                val resolvedTurn = s.settings.turnMode.resolveSide(nextOrientation)
                val updatedFen = FenComposer.composeFen(s.activeFen.placement, resolvedTurn)
                s.copy(
                    sampleOrientation = nextOrientation,
                    sideToMove = resolvedTurn,
                    activeFen = updatedFen
                )
            }
        }
    }

    fun toggleSideToMove() {
        val nextTurn = if (_uiState.value.sideToMove == FenPosition.Side.WHITE) {
            FenPosition.Side.BLACK
        } else {
            FenPosition.Side.WHITE
        }
        val nextMode = if (nextTurn == FenPosition.Side.WHITE) TurnMode.WHITE else TurnMode.BLACK
        settingsRepository.update { it.copy(turnMode = nextMode) }
        _uiState.update { state ->
            val updatedRec = state.recognitionResult?.let { rec ->
                val recomposed = FenComposer.composeFen(rec.placement, nextTurn)
                rec.copy(fen = recomposed).also { stabilizer.updateManually(it) }
            }
            val updatedFen = updatedRec?.fen
                ?: FenComposer.composeFen(state.activeFen.placement, nextTurn)

            if (!editorManager.hasManualEdits) {
                editorManager.setBaseline(
                    BoardSnapshot(
                        recognitionResult = updatedRec,
                        activeFen = updatedFen,
                        isSamplePosition = state.isSamplePosition,
                        sideToMove = nextTurn,
                        sampleOrientation = state.sampleOrientation
                    )
                )
            }

            state.copy(
                sideToMove = nextTurn,
                recognitionResult = updatedRec,
                activeFen = updatedFen,
                analysisResult = null,
                analysisError = null
            )
        }
    }

    fun useSamplePosition() {
        stabilizer.reset()
        val sample = FenPosition.SAMPLE_ANALYSIS_POSITION
        val sampleSnap = BoardSnapshot(
            recognitionResult = null,
            activeFen = sample,
            isSamplePosition = true,
            sideToMove = sample.sideToMove,
            sampleOrientation = BoardOrientation.WHITE_BOTTOM
        )
        editorManager.setBaseline(sampleSnap)
        _uiState.update { state ->
            state.copy(
                recognitionResult = null,
                activeFen = sample,
                isSamplePosition = true,
                sampleOrientation = BoardOrientation.WHITE_BOTTOM,
                sideToMove = sample.sideToMove,
                selectedSquareIndex = null,
                canUndoEdit = false,
                hasManualEdits = false,
                analysisResult = null,
                analysisError = null,
                recognitionStatus = "Using sample test FEN (not from screen recognition)."
            )
        }
    }

    fun requestAnalyzePosition() {
        val state = _uiState.value
        if (state.isAnalyzing) return

        val recognition = state.recognitionResult
        if (recognition != null) {
            if (!recognition.plausible) {
                _uiState.update {
                    it.copy(
                        analysisError = "Position is not plausible for Stockfish (verify both kings and back-rank pawns, or rescan)."
                    )
                }
                return
            }
            if (recognition.needsReview) {
                _uiState.update { it.copy(pendingReviewConfirmation = true) }
                return
            }
        } else if (!state.activeFen.isPlausibleForChess()) {
            _uiState.update {
                it.copy(
                    analysisError = "Edited position is not valid for Stockfish (must have 1 white king, 1 black king, and no back-rank pawns)."
                )
            }
            return
        }
        runEngineAnalysis(allowUnreliable = false)
    }

    fun confirmAnalyzeUnreliable() {
        _uiState.update { it.copy(pendingReviewConfirmation = false) }
        runEngineAnalysis(allowUnreliable = true)
    }

    fun dismissReviewConfirmation() {
        _uiState.update { it.copy(pendingReviewConfirmation = false) }
    }

    private fun runEngineAnalysis(allowUnreliable: Boolean) {
        if (_uiState.value.isAnalyzing) return
        analysisJob?.cancel()
        analysisJob = scope.launch {
            _uiState.update { it.copy(analysisError = null, isAnalyzing = true) }
            try {
                val settings = _uiState.value.settings
                if (chessEngine.status.value != EngineStatus.READY) {
                    val initResult = chessEngine.initialize(threads = settings.engineThreads)
                    if (initResult.isFailure) {
                        _uiState.update {
                            it.copy(
                                isAnalyzing = false,
                                analysisError = initResult.exceptionOrNull()?.message
                                    ?: "Failed to start Stockfish engine."
                            )
                        }
                        return@launch
                    }
                } else {
                    chessEngine.configureThreads(settings.engineThreads)
                }

                val recognition = _uiState.value.recognitionResult
                val result = if (recognition != null) {
                    chessEngine.analyze(
                        recognition = recognition,
                        depth = settings.engineDepth,
                        allowUnreliable = allowUnreliable,
                        moveTimeMs = settings.engineMoveTimeMs
                    )
                } else {
                    chessEngine.analyze(
                        position = _uiState.value.activeFen,
                        depth = settings.engineDepth,
                        moveTimeMs = settings.engineMoveTimeMs
                    )
                }

                result.onSuccess { analysis ->
                    _uiState.update {
                        it.copy(
                            isAnalyzing = false,
                            analysisResult = analysis,
                            analysisError = null
                        )
                    }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isAnalyzing = false,
                            analysisError = err.message ?: "Engine analysis failed."
                        )
                    }
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isAnalyzing = false) }
                throw ce
            }
        }
    }

    fun stopAnalysis() {
        scope.launch {
            chessEngine.stop()
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settingsRepository.update(transform)
    }

    fun resetSettings() {
        settingsRepository.resetDefaults()
    }

    fun releaseForDestroy(isChangingConfigurations: Boolean) {
        analysisJob?.cancel()
        stopCaptureLoop()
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

    private fun snapshotFromState(state: ChessVisionUiState): BoardSnapshot {
        return BoardSnapshot(
            recognitionResult = state.recognitionResult,
            activeFen = state.activeFen,
            isSamplePosition = state.isSamplePosition,
            sideToMove = state.sideToMove,
            sampleOrientation = state.sampleOrientation
        )
    }

    private fun applySnapshotToState(snapshot: BoardSnapshot, statusMessage: String) {
        _uiState.update { state ->
            state.copy(
                recognitionResult = snapshot.recognitionResult,
                activeFen = snapshot.activeFen,
                isSamplePosition = snapshot.isSamplePosition,
                sideToMove = snapshot.sideToMove,
                sampleOrientation = snapshot.sampleOrientation,
                canUndoEdit = editorManager.canUndo,
                hasManualEdits = editorManager.hasManualEdits,
                analysisResult = null,
                analysisError = null,
                recognitionStatus = statusMessage
            )
        }
    }

    private fun buildEditedStatusMessage(snapshot: BoardSnapshot): String {
        val rec = snapshot.recognitionResult
        return when {
            rec != null && !rec.plausible -> "Manual edit applied — position invalid for Stockfish."
            rec != null && rec.needsReview -> "Manual edit applied — remaining squares still need review."
            rec == null && !snapshot.activeFen.isPlausibleForChess() ->
                "Manual edit applied — ensure 1 white king, 1 black king, and no back-rank pawns."
            else -> "Manual edit applied — position valid and ready for Stockfish."
        }
    }

    companion object {
        fun create(context: Context): ChessVisionController {
            val runtime = ChessVisionRuntime.acquire(context.applicationContext)
            return ChessVisionController(
                settingsRepository = runtime.settingsRepository,
                captureController = runtime.captureController,
                recognizer = runtime.recognizer,
                chessEngine = runtime.chessEngine,
                recognizerMutex = runtime.recognitionMutex,
                ownsRuntimeResources = false,
                onReleaseRuntime = { isConfigChange ->
                    ChessVisionRuntime.release(stopCaptureIfLast = !isConfigChange)
                },
                runtimeModelError = runtime.modelError
            )
        }
    }
}
