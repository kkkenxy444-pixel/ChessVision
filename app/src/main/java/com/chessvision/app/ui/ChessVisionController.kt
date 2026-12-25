package com.chessvision.app.ui

import android.content.Context
import android.content.Intent
import com.chessvision.app.capture.CapturePermissionState
import com.chessvision.app.capture.CaptureState
import com.chessvision.app.capture.MediaProjectionScreenCaptureController
import com.chessvision.app.capture.ScreenCaptureController
import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.AppSettingsRepository
import com.chessvision.app.core.BoardArrowGeometry
import com.chessvision.app.core.BoardEditorManager
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.BoardSnapshot
import com.chessvision.app.core.FenComposer
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineAnalysis
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.overlay.FloatingOverlayManager
import com.chessvision.app.overlay.OverlayArrowSpec
import com.chessvision.app.overlay.OverlayArrowUnblender
import com.chessvision.app.overlay.OverlayController
import com.chessvision.app.overlay.OverlayRenderState
import com.chessvision.app.recognition.BoardRecognizer
import com.chessvision.app.recognition.ChessBoardRecognizer
import com.chessvision.app.recognition.FrameStabilizer
import com.chessvision.app.recognition.ModelLoadException
import com.chessvision.app.recognition.RecognitionPostProcessor
import com.chessvision.app.recognition.RecognitionResult
import com.chessvision.app.recognition.StabilizationStatus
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
    val hasOverlayPermission: Boolean = false,
    val captureError: String? = null,
    val recognitionStatus: String = "Ready — tap Start Capture to scan a digital chessboard.",
    val isRecognizing: Boolean = false,
    val isBoardVisibleOnScreen: Boolean = false,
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
    val isInBackground: Boolean = false
)

/**
 * Coordinates screen capture, offline ONNX board recognition, manual board editing,
 * continuous player-side Stockfish auto-analysis, floating overlay rendering, and local settings.
 */
class ChessVisionController(
    private val settingsRepository: AppSettingsRepository,
    private val captureController: ScreenCaptureController,
    private val recognizer: BoardRecognizer,
    private val chessEngine: ChessEngine,
    private var overlayController: OverlayController? = null
) : AutoCloseable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recognizerMutex = Mutex()
    private val stabilizer = FrameStabilizer()

    private val initialSnapshot = BoardSnapshot(
        recognitionResult = null,
        activeFen = FenPosition.SAMPLE_ANALYSIS_POSITION,
        isSamplePosition = true,
        sideToMove = FenPosition.SAMPLE_ANALYSIS_POSITION.sideToMove,
        sampleOrientation = BoardOrientation.WHITE_BOTTOM
    )
    private val editorManager = BoardEditorManager(initialSnapshot)

    private val _uiState = MutableStateFlow(
        ChessVisionUiState(
            settings = settingsRepository.settings.value,
            hasOverlayPermission = overlayController?.hasOverlayPermission() ?: false
        )
    )
    val uiState: StateFlow<ChessVisionUiState> = _uiState.asStateFlow()

    private var frameProcessingJob: Job? = null
    private var analysisJob: Job? = null
    private var lastProcessedTimeMs: Long = 0L
    private var lastAnalyzedKey: String? = null
    private var userManuallySetPlayerSide: Boolean = false
    private var consecutiveNoBoardFrames: Int = 0

    init {
        observeStateFlows()
        initializeEngineAndModel()
    }

    internal fun attachOverlayController(controller: OverlayController) {
        overlayController = controller
        refreshOverlayPermission()
    }

    private fun observeStateFlows() {
        scope.launch {
            settingsRepository.settings.collect { settings ->
                captureController.updateMinCaptureIntervalMs(settings.effectiveIntervalMs / 2)
                (recognizer as? ChessBoardRecognizer)?.configureThreads(settings.cpuUsageMode.onnxThreads)
                chessEngine.configureThreads(settings.engineThreads)
                _uiState.update { state ->
                    val revalidatedRec = state.recognitionResult?.let { rec ->
                        RecognitionPostProcessor.revalidateWithThreshold(rec, settings.confidenceThreshold)
                    }
                    if (revalidatedRec != null) {
                        stabilizer.updateManually(revalidatedRec)
                    }
                    state.copy(
                        settings = settings,
                        recognitionResult = revalidatedRec
                    )
                }
                syncOverlay()
            }
        }

        scope.launch {
            captureController.captureState.collect { capState ->
                if (capState != CaptureState.ACTIVE) {
                    consecutiveNoBoardFrames = 0
                }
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
                        isRecognizing = if (capState == CaptureState.ACTIVE) state.isRecognizing else false,
                        isBoardVisibleOnScreen = if (capState == CaptureState.ACTIVE) state.isBoardVisibleOnScreen else false
                    )
                }

                if (capState == CaptureState.ACTIVE) {
                    startCaptureLoop()
                } else {
                    stopCaptureLoop()
                }
                syncOverlay()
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
                if (engStatus == EngineStatus.READY) {
                    maybeAutoAnalyzeCurrentState(force = false)
                }
            }
        }

        scope.launch {
            chessEngine.lastError.collect { err ->
                _uiState.update { it.copy(engineError = err) }
            }
        }
    }

    private fun initializeEngineAndModel() {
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
        syncOverlay()
    }

    fun stopCapture() {
        stopCaptureLoop()
        captureController.stopCapture()
        overlayController?.hide()
    }

    fun refreshOverlayPermission() {
        val granted = overlayController?.hasOverlayPermission() ?: false
        _uiState.update { it.copy(hasOverlayPermission = granted) }
        syncOverlay()
    }

    fun disableFloatingOverlayFromPill() {
        settingsRepository.update { it.copy(floatingOverlayEnabled = false) }
        overlayController?.hide()
    }

    fun onForeground() {
        val granted = overlayController?.hasOverlayPermission() ?: false
        _uiState.update { it.copy(isInBackground = false, hasOverlayPermission = granted) }
        syncOverlay()
    }

    fun onBackground() {
        val granted = overlayController?.hasOverlayPermission() ?: false
        _uiState.update { it.copy(isInBackground = true, hasOverlayPermission = granted) }
        syncOverlay()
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
            val drawnArrowSnapshot = overlayController?.activeDrawnArrow()

            try {
                if (forceAccept) {
                    stabilizer.reset()
                }
                _uiState.update { it.copy(isRecognizing = true) }
                val settings = _uiState.value.settings
                val currentTurn = _uiState.value.sideToMove

                val candidate = frame.consume { bitmap ->
                    // Strip our semi-transparent overlay arrow before detection & ONNX classification.
                    OverlayArrowUnblender.removeOverlayArrowInPlace(
                        capturedBitmap = bitmap,
                        drawnArrow = drawnArrowSnapshot,
                        frameTimestampMs = frame.timestampMs
                    )
                    recognizer.recognize(
                        bitmap = bitmap,
                        sideToMove = currentTurn,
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

                val boardVisibleNow = if (outcome.status == StabilizationStatus.NO_BOARD) {
                    consecutiveNoBoardFrames++
                    consecutiveNoBoardFrames < NO_BOARD_HIDE_THRESHOLD
                } else {
                    consecutiveNoBoardFrames = 0
                    true
                }

                val previousPlacement = _uiState.value.recognitionResult?.placement
                val rawNextResult = outcome.activeResult

                val effectiveSide = if (rawNextResult != null && !userManuallySetPlayerSide) {
                    sideForOrientation(rawNextResult.orientation)
                } else {
                    _uiState.value.sideToMove
                }

                val nextResult = rawNextResult?.let { rec ->
                    if (rec.fen.sideToMove != effectiveSide) {
                        rec.copy(fen = FenComposer.composeFen(rec.placement, effectiveSide)).also { updated ->
                            if (outcome.status == StabilizationStatus.STABILIZED) {
                                stabilizer.updateManually(updated)
                            }
                        }
                    } else {
                        rec
                    }
                }

                val placementChanged = nextResult != null && nextResult.placement != previousPlacement
                val sideChanged = effectiveSide != _uiState.value.sideToMove

                if (nextResult != null && (forceAccept || placementChanged || sideChanged || !editorManager.hasManualEdits)) {
                    editorManager.setBaseline(
                        BoardSnapshot(
                            recognitionResult = nextResult,
                            activeFen = nextResult.fen,
                            isSamplePosition = false,
                            sideToMove = effectiveSide,
                            sampleOrientation = nextResult.orientation
                        )
                    )
                }

                val shouldClearStaleAnalysis = nextResult != null && !nextResult.plausible

                _uiState.update { state ->
                    state.copy(
                        isRecognizing = false,
                        isBoardVisibleOnScreen = boardVisibleNow && nextResult != null,
                        modelError = null,
                        recognitionStatus = outcome.message,
                        recognitionResult = nextResult,
                        activeFen = nextResult?.fen ?: state.activeFen,
                        sideToMove = effectiveSide,
                        isSamplePosition = nextResult == null && state.isSamplePosition,
                        canUndoEdit = editorManager.canUndo,
                        hasManualEdits = editorManager.hasManualEdits,
                        // Keep the existing arrow visible continuously while Stockfish computes the updated position.
                        analysisResult = if (shouldClearStaleAnalysis) null else state.analysisResult,
                        analysisError = if (placementChanged || forceAccept) null else state.analysisError,
                        selectedSquareIndex = if (placementChanged) null else state.selectedSquareIndex
                    )
                }

                if (nextResult != null && (placementChanged || sideChanged || forceAccept || _uiState.value.analysisResult == null)) {
                    maybeAutoAnalyzeCurrentState(force = forceAccept)
                }
                syncOverlay()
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
                syncOverlay()
                false
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isRecognizing = false,
                        recognitionStatus = t.message ?: "Failed to process captured frame."
                    )
                }
                syncOverlay()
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
        lastAnalyzedKey = null
        applySnapshotToState(
            snapshot = editedSnapshot,
            statusMessage = buildEditedStatusMessage(editedSnapshot)
        )
        maybeAutoAnalyzeCurrentState(force = true)
    }

    fun undoEdit() {
        val previous = editorManager.undo() ?: return
        previous.recognitionResult?.let { stabilizer.updateManually(it) } ?: stabilizer.reset()
        lastAnalyzedKey = null
        applySnapshotToState(
            snapshot = previous,
            statusMessage = if (editorManager.hasManualEdits) {
                buildEditedStatusMessage(previous)
            } else {
                "Restored previous board state."
            }
        )
        maybeAutoAnalyzeCurrentState(force = true)
    }

    fun resetEdits() {
        val base = editorManager.resetChanges()
        base.recognitionResult?.let { stabilizer.updateManually(it) } ?: stabilizer.reset()
        lastAnalyzedKey = null
        applySnapshotToState(
            snapshot = base,
            statusMessage = "Reset manual edits to original position."
        )
        maybeAutoAnalyzeCurrentState(force = true)
    }

    fun flipBoardOrientation() {
        val state = _uiState.value
        val threshold = state.settings.confidenceThreshold
        val current = state.recognitionResult
        lastAnalyzedKey = null
        if (current != null) {
            val flipped = RecognitionPostProcessor.flipResultOrientation(current, threshold)
            val syncedSide = if (!userManuallySetPlayerSide) {
                sideForOrientation(flipped.orientation)
            } else {
                state.sideToMove
            }
            val syncedRec = if (flipped.fen.sideToMove != syncedSide) {
                flipped.copy(fen = FenComposer.composeFen(flipped.placement, syncedSide))
            } else {
                flipped
            }
            stabilizer.updateManually(syncedRec)
            val nextSnapshot = snapshotFromState(state).copy(
                recognitionResult = syncedRec,
                activeFen = syncedRec.fen,
                sideToMove = syncedSide
            )
            if (!editorManager.hasManualEdits) {
                editorManager.setBaseline(nextSnapshot)
            }
            _uiState.update { s ->
                s.copy(
                    recognitionResult = syncedRec,
                    activeFen = syncedRec.fen,
                    sideToMove = syncedSide,
                    analysisError = null,
                    selectedSquareIndex = s.selectedSquareIndex?.let { 63 - it },
                    recognitionStatus = "Board flipped (${syncedRec.orientation.name.lowercase().replace('_', ' ')})."
                )
            }
            maybeAutoAnalyzeCurrentState(force = true)
        } else {
            _uiState.update { s ->
                val nextOrientation = if (s.sampleOrientation == BoardOrientation.WHITE_BOTTOM) {
                    BoardOrientation.BLACK_BOTTOM
                } else {
                    BoardOrientation.WHITE_BOTTOM
                }
                s.copy(sampleOrientation = nextOrientation)
            }
        }
        syncOverlay()
    }

    fun toggleSideToMove() {
        userManuallySetPlayerSide = true
        lastAnalyzedKey = null
        _uiState.update { state ->
            val nextTurn = if (state.sideToMove == FenPosition.Side.WHITE) {
                FenPosition.Side.BLACK
            } else {
                FenPosition.Side.WHITE
            }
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
                analysisError = null
            )
        }
        maybeAutoAnalyzeCurrentState(force = true)
        syncOverlay()
    }

    fun useSamplePosition() {
        stabilizer.reset()
        userManuallySetPlayerSide = false
        lastAnalyzedKey = null
        consecutiveNoBoardFrames = 0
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
                isBoardVisibleOnScreen = false,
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
        syncOverlay()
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
        runEngineAnalysis(allowUnreliable = false, isAutoTrigger = false)
    }

    fun confirmAnalyzeUnreliable() {
        _uiState.update { it.copy(pendingReviewConfirmation = false) }
        runEngineAnalysis(allowUnreliable = true, isAutoTrigger = false)
    }

    fun dismissReviewConfirmation() {
        _uiState.update { it.copy(pendingReviewConfirmation = false) }
    }

    private fun maybeAutoAnalyzeCurrentState(force: Boolean) {
        val state = _uiState.value
        if (!state.settings.autoAnalyzeOnMove) return
        if (state.isSamplePosition && !state.hasManualEdits) return

        val rec = state.recognitionResult
        if (rec != null) {
            if (!rec.plausible) return
            val autoConfidenceOk = rec.reliable || rec.meanConfidence >= state.settings.confidenceThreshold
            if (!autoConfidenceOk) return
        } else if (!state.activeFen.isPlausibleForChess()) {
            return
        }

        val targetKey = analysisKey(state.activeFen.placement, state.sideToMove, state.settings.engineDepth)
        if (!force && targetKey == lastAnalyzedKey) return

        runEngineAnalysis(allowUnreliable = true, isAutoTrigger = true)
    }

    private fun runEngineAnalysis(allowUnreliable: Boolean, isAutoTrigger: Boolean) {
        val initialState = _uiState.value
        val targetPosition = initialState.activeFen
        val targetPlacement = targetPosition.placement
        val playerSide = initialState.sideToMove
        val settings = initialState.settings
        val targetKey = analysisKey(targetPlacement, playerSide, settings.engineDepth)

        // Cancel any previous search immediately so the latest board position always wins.
        analysisJob?.cancel()
        lastAnalyzedKey = targetKey

        analysisJob = scope.launch {
            _uiState.update { it.copy(analysisError = null, isAnalyzing = true) }
            syncOverlay()
            try {
                if (chessEngine.status.value != EngineStatus.READY) {
                    val initResult = chessEngine.initialize(threads = settings.engineThreads)
                    if (initResult.isFailure) {
                        lastAnalyzedKey = null
                        _uiState.update {
                            it.copy(
                                isAnalyzing = false,
                                analysisError = if (isAutoTrigger) null else {
                                    initResult.exceptionOrNull()?.message
                                        ?: "Failed to start Stockfish engine."
                                }
                            )
                        }
                        syncOverlay()
                        return@launch
                    }
                } else {
                    chessEngine.configureThreads(settings.engineThreads)
                }

                val recognition = _uiState.value.recognitionResult
                if (recognition != null && !recognition.plausible) {
                    _uiState.update { it.copy(isAnalyzing = false) }
                    syncOverlay()
                    return@launch
                }
                if (recognition != null && !recognition.reliable && !allowUnreliable) {
                    _uiState.update { it.copy(isAnalyzing = false) }
                    syncOverlay()
                    return@launch
                }

                val result = chessEngine.analyzeForPlayerSide(
                    position = targetPosition,
                    playerSide = playerSide,
                    depth = settings.engineDepth,
                    onProgress = { partial ->
                        scope.launch {
                            val live = _uiState.value
                            if (live.activeFen.placement == targetPlacement && live.sideToMove == playerSide) {
                                _uiState.update {
                                    it.copy(
                                        analysisResult = partial,
                                        analysisError = null
                                    )
                                }
                                syncOverlay()
                            }
                        }
                    }
                )

                result.onSuccess { analysis ->
                    val live = _uiState.value
                    if (live.activeFen.placement == targetPlacement && live.sideToMove == playerSide) {
                        _uiState.update {
                            it.copy(
                                isAnalyzing = false,
                                analysisResult = analysis,
                                analysisError = null
                            )
                        }
                    } else {
                        _uiState.update { it.copy(isAnalyzing = false) }
                    }
                }.onFailure { err ->
                    lastAnalyzedKey = null
                    _uiState.update {
                        it.copy(
                            isAnalyzing = false,
                            analysisError = if (isAutoTrigger) null else {
                                err.message ?: "Engine analysis failed."
                            }
                        )
                    }
                }
                syncOverlay()
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isAnalyzing = false) }
                syncOverlay()
                throw ce
            }
        }
    }

    fun stopAnalysis() {
        analysisJob?.cancel()
        scope.launch {
            chessEngine.stop()
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val before = _uiState.value.settings
        settingsRepository.update(transform)
        val after = settingsRepository.settings.value
        if (after.engineDepth != before.engineDepth ||
            (after.autoAnalyzeOnMove && !before.autoAnalyzeOnMove)
        ) {
            lastAnalyzedKey = null
            maybeAutoAnalyzeCurrentState(force = true)
        }
        syncOverlay()
    }

    fun resetSettings() {
        settingsRepository.resetDefaults()
        lastAnalyzedKey = null
        syncOverlay()
    }

    fun releaseForDestroy(isChangingConfigurations: Boolean) {
        analysisJob?.cancel()
        stopCaptureLoop()
        overlayController?.close()
        if (!isChangingConfigurations) {
            captureController.stopCapture()
        }
        val engineToClose = chessEngine
        val recognizerToClose = recognizer
        scope.cancel()
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { engineToClose.close() }
            runCatching { recognizerToClose.close() }
        }
    }

    override fun close() {
        releaseForDestroy(isChangingConfigurations = false)
    }

    private fun syncOverlay() {
        val overlay = overlayController ?: return
        val state = _uiState.value
        val shouldShow = state.captureState == CaptureState.ACTIVE &&
            state.isInBackground &&
            state.settings.floatingOverlayEnabled &&
            state.hasOverlayPermission

        if (!shouldShow) {
            overlay.update(OverlayRenderState(visible = false))
            return
        }

        val rec = state.recognitionResult
        val parsedMove = BoardArrowGeometry.parseUciMove(state.analysisResult?.bestMove)
        val arrowSpec = if (state.isBoardVisibleOnScreen && rec != null && parsedMove != null) {
            OverlayArrowSpec(
                corners = rec.corners,
                frameWidth = rec.frameWidth,
                frameHeight = rec.frameHeight,
                orientation = rec.orientation,
                move = parsedMove
            )
        } else {
            null
        }

        overlay.update(
            OverlayRenderState(
                visible = true,
                arrow = arrowSpec,
                playerSide = state.sideToMove,
                moveLabel = parsedMove?.formatted(),
                evalLabel = state.analysisResult?.score?.format(),
                isAnalyzing = state.isAnalyzing
            )
        )
    }

    private fun sideForOrientation(orientation: BoardOrientation): FenPosition.Side =
        if (orientation == BoardOrientation.BLACK_BOTTOM) FenPosition.Side.BLACK else FenPosition.Side.WHITE

    private fun analysisKey(placement: String, side: FenPosition.Side, depth: Int): String =
        "$placement|${side.fenToken}|$depth"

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
                analysisError = null,
                recognitionStatus = statusMessage
            )
        }
        syncOverlay()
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
        private const val NO_BOARD_HIDE_THRESHOLD = 2

        fun create(context: Context): ChessVisionController {
            val appContext = context.applicationContext
            lateinit var controller: ChessVisionController
            val overlay = FloatingOverlayManager(
                context = appContext,
                onTogglePlayerSide = { controller.toggleSideToMove() },
                onDismissOverlay = { controller.disableFloatingOverlayFromPill() }
            )
            controller = ChessVisionController(
                settingsRepository = AppSettingsRepository(appContext),
                captureController = MediaProjectionScreenCaptureController(appContext),
                recognizer = ChessBoardRecognizer.create(appContext),
                chessEngine = ChessEngine.forContext(appContext),
                overlayController = overlay
            )
            return controller
        }
    }
}
