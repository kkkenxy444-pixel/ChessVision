package com.chessvision.app.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.chessvision.app.MainActivity
import com.chessvision.app.R
import com.chessvision.app.capture.CapturePermissionState
import com.chessvision.app.capture.CaptureState
import com.chessvision.app.capture.DisplayMetricsCompat
import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.AppSettingsRepository
import com.chessvision.app.core.BoardIgnoreRegion
import com.chessvision.app.core.BoardLock
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.OrientationMode
import com.chessvision.app.core.TurnMode
import com.chessvision.app.core.lockMode
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.engine.MoveCandidate
import com.chessvision.app.recognition.BitmapConverter
import com.chessvision.app.recognition.BoardDetector
import com.chessvision.app.recognition.RecognitionDiagnostics
import com.chessvision.app.recognition.RecognitionResult
import com.chessvision.app.runtime.ChessVisionRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Foreground service managing the floating bubble, quick-action menu, and touch-transparent
 * full-screen move arrow overlay above other chess apps.
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var runtime: ChessVisionRuntime
    private lateinit var settingsRepository: AppSettingsRepository

    private var runtimeAcquired = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var analysisJob: Job? = null
    private var calibrationSaveJob: Job? = null
    private var prewarmJob: Job? = null
    private var settingsObserverJob: Job? = null

    private var arrowsView: MoveArrowsOverlayView? = null
    private var bubbleView: FloatingBubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var menuBackdropView: View? = null
    private var quickMenuView: OverlayQuickMenuView? = null
    private var calibrationView: BoardCalibrationOverlayView? = null

    private var dragOriginX: Int = 0
    private var dragOriginY: Int = 0

    private var isAnalyzing: Boolean = false
    private var activeAnalysisRunId: Long = 0L
    private var lastDetectedOrientation: BoardOrientation = BoardOrientation.WHITE_BOTTOM
    private var lastResolvedSide: FenPosition.Side = FenPosition.Side.WHITE
    private var currentOverlayData: MoveOverlayData? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var lastBubbleDisplaySnapshot: DisplaySnapshot? = null
    private var quickMenuDisplaySnapshot: DisplaySnapshot? = null
    private var quickMenuConfigSnapshot: ConfigSnapshot? = null
    private var calibrationDisplaySnapshot: DisplaySnapshot? = null
    private var calibrationConfigSnapshot: ConfigSnapshot? = null
    private val boardLockTracker = BoardLockTracker()

    private val visibilityTarget = object : OverlayVisibilityTarget {
        override var isBubbleVisible: Boolean
            get() = bubbleView?.visibility == View.VISIBLE
            set(value) {
                bubbleView?.visibility = if (value) View.VISIBLE else View.INVISIBLE
            }
        override var isQuickMenuVisible: Boolean
            get() = quickMenuView?.visibility == View.VISIBLE
            set(value) {
                quickMenuView?.visibility = if (value) View.VISIBLE else View.INVISIBLE
            }
        override var isMenuBackdropVisible: Boolean
            get() = menuBackdropView?.visibility == View.VISIBLE
            set(value) {
                menuBackdropView?.visibility = if (value) View.VISIBLE else View.INVISIBLE
            }
        override var isArrowsVisible: Boolean
            get() = arrowsView?.visibility == View.VISIBLE
            set(value) {
                if (!value) {
                    arrowsView?.clear()
                }
                arrowsView?.visibility = if (value) View.VISIBLE else View.INVISIBLE
            }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        runtime = ChessVisionRuntime.acquire(applicationContext)
        runtimeAcquired = true
        settingsRepository = runtime.settingsRepository

        settingsObserverJob = serviceScope.launch {
            settingsRepository.settings.collect {
                syncUiState()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopOverlayAndSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                ensureNotificationChannel()
                val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), serviceType)

                if (!OverlayPermissionHelper.canDrawOverlays(this)) {
                    showShortToast("Izin tampilkan di atas aplikasi lain belum aktif.")
                    stopOverlayAndSelf()
                    return START_NOT_STICKY
                }

                if (bubbleView == null) {
                    val attached = attachOverlayWindows()
                    if (!attached) {
                        stopOverlayAndSelf()
                        return START_NOT_STICKY
                    }
                    registerDisplayListener()
                }
                _isRunning.value = true
                startPrewarmInBackground()
                return START_NOT_STICKY
            }
            else -> {
                stopOverlayAndSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val currentDisplay = currentDisplaySnapshot()
        if (OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = Display.DEFAULT_DISPLAY,
                previous = lastBubbleDisplaySnapshot,
                current = currentDisplay
            )
        ) {
            lastBubbleDisplaySnapshot = currentDisplay
            reclampBubbleToScreen()
        }
        val currentConfig = configSnapshotFrom(newConfig)
        if (quickMenuView != null &&
            OverlayDismissPolicy.shouldDismissOnConfigChanged(quickMenuConfigSnapshot, currentConfig)
        ) {
            dismissQuickMenu(reason = OverlayDismissPolicy.REASON_CONFIG_CHANGED)
        }
        if (calibrationView != null &&
            OverlayDismissPolicy.shouldDismissOnConfigChanged(calibrationConfigSnapshot, currentConfig)
        ) {
            dismissCalibrationOverlay(
                restoreBubble = true,
                reason = OverlayDismissPolicy.REASON_CONFIG_CHANGED
            )
        }
    }

    override fun onDestroy() {
        activeAnalysisRunId++
        prewarmJob?.cancel()
        analysisJob?.cancel()
        calibrationSaveJob?.cancel()
        settingsObserverJob?.cancel()
        serviceScope.cancel()
        unregisterDisplayListener()
        detachAllOverlayWindows(reason = OverlayDismissPolicy.REASON_DESTROY)
        _isRunning.value = false
        if (runtimeAcquired) {
            ChessVisionRuntime.release()
            runtimeAcquired = false
        }
        super.onDestroy()
    }

    private fun attachOverlayWindows(): Boolean {
        val (screenW, screenH) = currentScreenSize()
        val density = resources.displayMetrics.density

        val arrowView = MoveArrowsOverlayView(this).apply {
            visibility = View.INVISIBLE
        }
        val arrowLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }

        val bubbleWidthPx = (FloatingBubbleView.BUBBLE_WIDTH_DP * density).roundToInt()
        val bubbleHeightPx = (FloatingBubbleView.BUBBLE_HEIGHT_DP * density).roundToInt()
        val marginPx = (16 * density).roundToInt()
        val initialPos = OverlayWindowBounds.clampBubblePosition(
            x = screenW - bubbleWidthPx - marginPx,
            y = screenH / 3,
            bubbleWidth = bubbleWidthPx,
            bubbleHeight = bubbleHeightPx,
            screenWidth = screenW,
            screenHeight = screenH
        )

        val bubbleLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialPos.x
            y = initialPos.y
        }

        val bubble = FloatingBubbleView(
            context = this,
            onTap = { onBubbleTapped() },
            onLongPress = { toggleQuickMenu() },
            onDragStart = {
                dismissQuickMenu(reason = OverlayDismissPolicy.REASON_DRAG_START)
                val lp = bubbleParams
                if (lp != null) {
                    dragOriginX = lp.x
                    dragOriginY = lp.y
                }
            },
            onDragBy = { dx, dy ->
                val lp = bubbleParams ?: return@FloatingBubbleView
                val targetView = bubbleView ?: return@FloatingBubbleView
                val (w, h) = currentScreenSize()
                val bw = if (targetView.width > 0) targetView.width else bubbleWidthPx
                val bh = if (targetView.height > 0) targetView.height else bubbleHeightPx
                val clamped = OverlayWindowBounds.clampBubblePosition(
                    x = dragOriginX + dx,
                    y = dragOriginY + dy,
                    bubbleWidth = bw,
                    bubbleHeight = bh,
                    screenWidth = w,
                    screenHeight = h
                )
                lp.x = clamped.x
                lp.y = clamped.y
                runCatching { windowManager.updateViewLayout(targetView, lp) }
            }
        )

        return try {
            windowManager.addView(arrowView, arrowLp)
            windowManager.addView(bubble, bubbleLp)
            arrowsView = arrowView
            bubbleView = bubble
            bubbleParams = bubbleLp
            lastBubbleDisplaySnapshot = currentDisplaySnapshot()
            syncUiState()
            true
        } catch (t: Throwable) {
            runCatching { windowManager.removeViewImmediate(bubble) }
            runCatching { windowManager.removeViewImmediate(arrowView) }
            arrowsView = null
            bubbleView = null
            bubbleParams = null
            showShortToast(t.message ?: "Gagal menampilkan floating overlay.")
            false
        }
    }

    private fun onBubbleTapped() {
        dismissQuickMenu(reason = OverlayDismissPolicy.REASON_BUBBLE_TAP)
        dismissCalibrationOverlay(
            restoreBubble = true,
            reason = OverlayDismissPolicy.REASON_BUBBLE_TAP
        )

        val capture = runtime.captureController
        when (capture.state()) {
            CaptureState.REQUESTING_PERMISSION,
            CaptureState.STARTING -> {
                showShortToast("Menunggu izin rekam layar...")
                return
            }
            CaptureState.ACTIVE -> Unit
            CaptureState.IDLE,
            CaptureState.STOPPED_BY_SYSTEM,
            CaptureState.ERROR -> {
                requestCaptureReconsent(capture.permissionState.value, capture.state())
                return
            }
        }

        val previousJob = analysisJob
        val runId = ++activeAnalysisRunId
        analysisJob = serviceScope.launch {
            previousJob?.cancelAndJoin()
            performTapAnalysis(runId)
        }
    }

    private suspend fun performTapAnalysis(runId: Long) {
        dismissCalibrationOverlay(
            restoreBubble = false,
            reason = OverlayDismissPolicy.REASON_ANALYSIS_START
        )
        currentOverlayData = null
        arrowsView?.clear()
        arrowsView?.visibility = View.INVISIBLE
        isAnalyzing = true
        syncUiState()

        val timing = OverlayTimingTracker { SystemClock.elapsedRealtime() }
        val settings = settingsRepository.settings.value
        var outcomeLabel = "aborted"
        var finishedTiming: TapAnalysisTiming? = null
        var lastDiagnostics = RecognitionDiagnostics()

        try {
            val outcome = OverlayCaptureVisibilityHelper.withOverlaysHiddenForCapture(visibilityTarget) {
                OverlayAnalysisValidator.executeWithSingleRetry { attemptIndex ->
                    if (attemptIndex > 0) {
                        timing.markRetryUsed()
                    }
                    captureAndRecognizeOnce(
                        settings = settings,
                        discardCached = attemptIndex == 0,
                        isFinalAttempt = attemptIndex > 0,
                        timing = timing,
                        onDiagnostics = { diag -> lastDiagnostics = diag }
                    )
                }
            }
            if (outcome == null) {
                outcomeLabel = "no_frame"
                return
            }

            val lockTransition = boardLockTracker.onTapCompleted(
                currentLock = settings.boardLock,
                frameWidth = lastDiagnostics.frameWidth,
                frameHeight = lastDiagnostics.frameHeight,
                diagnostics = lastDiagnostics,
                outcome = outcome,
                autoLockEnabled = settings.autoLockBoard
            )
            if (lockTransition.lockChanged) {
                settingsRepository.update { it.copy(boardLock = lockTransition.nextLock) }
            }
            val lockWarningToast = lockTransition.warningToast

            val validRec = when (outcome) {
                is OverlayValidationOutcome.Rejected -> {
                    outcomeLabel = "rejected"
                    showShortToast(lockWarningToast ?: outcome.message)
                    return
                }
                is OverlayValidationOutcome.Valid -> outcome.recognition
            }

            if (lockWarningToast != null) {
                showShortToast(lockWarningToast)
            } else if (settings.saveDebugFrames) {
                OverlayAnalysisValidator.formatUncertainSquaresDebugToast(validRec.uncertainSquares)
                    ?.let { showShortToast(it) }
            }

            lastDetectedOrientation = validRec.orientation
            lastResolvedSide = validRec.fen.sideToMove
            syncUiState()

            val engineInitStartMs = SystemClock.elapsedRealtime()
            val engineReady = ensureEngineReady(settings.engineThreads)
            timing.addEngineInitMs(SystemClock.elapsedRealtime() - engineInitStartMs)
            if (!engineReady) {
                outcomeLabel = "engine_not_ready"
                return
            }

            val (screenW, screenH) = currentScreenSize()
            val progressGate = ProgressiveArrowGate()
            var finalApplied = false

            val engineSearchStartMs = SystemClock.elapsedRealtime()
            val analysisResult = runtime.chessEngine.analyze(
                recognition = validRec,
                depth = settings.engineDepth,
                multiPv = ChessEngine.OVERLAY_MULTI_PV,
                moveTimeMs = settings.engineMoveTimeMs,
                onProgress = { progressCandidates, depth ->
                    val topProgress = progressCandidates.take(MoveArrowsOverlayView.MAX_VISIBLE_CANDIDATES)
                    if (progressGate.shouldRenderProgress(topProgress, depth)) {
                        serviceScope.launch(Dispatchers.Main.immediate) {
                            if (runId != activeAnalysisRunId || finalApplied) return@launch
                            renderOverlayCandidates(
                                candidates = topProgress,
                                recognition = validRec,
                                screenWidth = screenW,
                                screenHeight = screenH
                            )
                        }
                    }
                }
            )
            timing.addEngineSearchMs(SystemClock.elapsedRealtime() - engineSearchStartMs)

            if (runId != activeAnalysisRunId) {
                outcomeLabel = "superseded"
                return
            }

            analysisResult.onSuccess { analysis ->
                finalApplied = true
                val candidates = analysis.candidates.take(MoveArrowsOverlayView.MAX_VISIBLE_CANDIDATES)
                if (candidates.isEmpty()) {
                    outcomeLabel = "no_legal_moves"
                    showShortToast("Tidak ada langkah legal pada posisi ini.")
                    return@onSuccess
                }

                renderOverlayCandidates(
                    candidates = candidates,
                    recognition = validRec,
                    screenWidth = screenW,
                    screenHeight = screenH
                )
                outcomeLabel = "success"
                val snapshot = timing.finish(outcomeLabel)
                finishedTiming = snapshot
                if (lockWarningToast == null) {
                    if (settings.saveDebugFrames) {
                        showShortToast(snapshot.formatDebugToast())
                    } else {
                        showShortToast(
                            OverlayTurnResolver.formatTurnLabel(validRec.fen.sideToMove, settings.turnMode)
                        )
                    }
                }
            }.onFailure { err ->
                finalApplied = true
                outcomeLabel = "engine_error"
                showShortToast(err.message ?: "Analisis Stockfish gagal.")
            }
        } catch (ce: CancellationException) {
            outcomeLabel = "cancelled"
            throw ce
        } catch (t: Throwable) {
            outcomeLabel = "error"
            showShortToast(t.message ?: "Gagal menganalisis papan.")
        } finally {
            val snapshot = finishedTiming ?: timing.finish(outcomeLabel)
            Log.d(OverlayTimingTracker.LOG_TAG, snapshot.formatLogMessage())
            if (runId == activeAnalysisRunId) {
                isAnalyzing = false
                syncUiState()
            }
        }
    }

    private fun renderOverlayCandidates(
        candidates: List<MoveCandidate>,
        recognition: RecognitionResult,
        screenWidth: Int,
        screenHeight: Int
    ) {
        val data = MoveOverlayData(
            candidates = candidates,
            corners = recognition.corners,
            frameWidth = recognition.frameWidth,
            frameHeight = recognition.frameHeight,
            orientation = recognition.orientation,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )
        if (currentOverlayData == data && arrowsView?.visibility == View.VISIBLE) {
            return
        }
        currentOverlayData = data
        arrowsView?.setOverlayData(data)
        arrowsView?.visibility = View.VISIBLE
        syncUiState()
    }

    private suspend fun captureAndRecognizeOnce(
        settings: AppSettings,
        discardCached: Boolean,
        isFinalAttempt: Boolean,
        timing: OverlayTimingTracker,
        onDiagnostics: (RecognitionDiagnostics) -> Unit
    ): OverlayValidationOutcome? {
        val frameStartMs = SystemClock.elapsedRealtime()
        val capture = runtime.captureController
        capture.prepareFreshFrame(discardCached = discardCached)

        // Wait 2 display frames so bubble, menu, backdrop, and arrows are hidden in SurfaceFlinger.
        awaitDisplayFrames(FRAMES_BEFORE_CAPTURE)
        delay(CAPTURE_SETTLE_MS)

        var frame = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
        if (frame == null) {
            withTimeoutOrNull(FRESH_FRAME_WAIT_MS) {
                capture.frameNotifications.first()
            }
            frame = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
        }
        timing.addFrameWaitMs(SystemClock.elapsedRealtime() - frameStartMs)

        if (capture.state() != CaptureState.ACTIVE) {
            frame?.bitmap?.let { if (!it.isRecycled) it.recycle() }
            requestCaptureReconsent(capture.permissionState.value, capture.state())
            return null
        }

        if (frame == null) {
            showShortToast("Frame layar belum tersedia. Coba tap ulang.")
            return null
        }

        val modelErr = runtime.modelError.value
        if (modelErr != null) {
            frame.bitmap.let { if (!it.isRecycled) it.recycle() }
            showShortToast("Model pengenalan papan error: $modelErr")
            return null
        }

        val initialSide = settings.turnMode.resolveSide(lastDetectedOrientation)
        val onnxStartMs = SystemClock.elapsedRealtime()
        return runtime.recognitionMutex.withLock {
            val mutexWaitMs = SystemClock.elapsedRealtime() - onnxStartMs
            var onnxRecorded = false
            try {
                if (!runtime.recognizer.isReady()) {
                    runtime.recognizer.warmUp(settings.cpuUsageMode.onnxThreads)
                }
                frame.consume { bitmap ->
                    val activeLock = settings.boardLock
                    val lockedCorners = activeLock?.toPixelCorners(bitmap.width, bitmap.height)
                    val lockedFingerprint = if (lockedCorners != null) activeLock.colorFingerprint else null
                    val isManualLock = lockedCorners != null && activeLock.isManual
                    val ignoreRegions = if (lockedCorners != null) {
                        activeLock.ignoreRegions
                    } else {
                        emptyList()
                    }

                    val recognitionOutcome = runtime.recognizer.recognizeWithDiagnostics(
                        bitmap = bitmap,
                        sideToMove = initialSide,
                        confidenceThreshold = settings.confidenceThreshold,
                        orientationMode = settings.orientationMode,
                        lockedCorners = lockedCorners,
                        lockedColorFingerprint = lockedFingerprint,
                        isManualLock = isManualLock,
                        ignoreRegions = ignoreRegions
                    )
                    var diagnostics = recognitionOutcome.diagnostics
                    if (diagnostics.refinement.used) {
                        timing.addRefineMs(diagnostics.refinement.durationMs)
                    }
                    val rawRecognition = recognitionOutcome.result
                    val recognition = rawRecognition?.let {
                        OverlayTurnResolver.applyTurn(it, settings.turnMode)
                    }
                    var outcome = OverlayAnalysisValidator.validate(
                        recognition = recognition,
                        confidenceThreshold = settings.confidenceThreshold
                    )
                    // When creating an automatic lock on this tap, run ONNX refinement once
                    // if not already run so the persisted lock stores optimal corners.
                    if (outcome is OverlayValidationOutcome.Valid &&
                        !diagnostics.refinement.used &&
                        boardLockTracker.willCreateAutoLock(
                            currentLock = settings.boardLock,
                            validRec = outcome.recognition,
                            autoLockEnabled = settings.autoLockBoard
                        )
                    ) {
                        val lockRefined = runtime.recognizer.refineBitmapCornersForLock(
                            bitmap = bitmap,
                            initialCorners = outcome.recognition.corners,
                            sideToMove = initialSide,
                            confidenceThreshold = settings.confidenceThreshold,
                            orientationMode = settings.orientationMode,
                            ignoreRegions = ignoreRegions
                        )
                        timing.addRefineMs(lockRefined.report.durationMs)
                        diagnostics = diagnostics.copy(refinement = lockRefined.report)
                        val refinedRec = lockRefined.result?.let {
                            OverlayTurnResolver.applyTurn(it, settings.turnMode)
                        }
                        if (refinedRec != null && refinedRec.plausible) {
                            val gray = BitmapConverter.toGrayImage(bitmap)
                            val updatedFp = BoardDetector.extractColorFingerprint(gray, refinedRec.corners)
                            val updatedBoardness = BoardDetector.boardness(gray, refinedRec.corners)
                            val enriched = refinedRec.copy(
                                recognitionPath = outcome.recognition.recognitionPath,
                                boardnessScore = updatedBoardness,
                                colorFingerprint = updatedFp ?: outcome.recognition.colorFingerprint
                            )
                            val revalidated = OverlayAnalysisValidator.validate(
                                recognition = enriched,
                                confidenceThreshold = settings.confidenceThreshold
                            )
                            if (revalidated is OverlayValidationOutcome.Valid) {
                                outcome = revalidated
                            }
                        }
                    }
                    onDiagnostics(diagnostics)
                    timing.addOnnxMs(
                        durationMs = SystemClock.elapsedRealtime() - onnxStartMs,
                        mutexWaitDurationMs = mutexWaitMs
                    )
                    onnxRecorded = true
                    if (settings.saveDebugFrames) {
                        when (val currentOutcome = outcome) {
                            is OverlayValidationOutcome.Rejected -> {
                                if (!currentOutcome.retryable || isFinalAttempt) {
                                    withContext(Dispatchers.IO) {
                                        DebugFrameSaver.saveRejectedCapture(
                                            context = applicationContext,
                                            bitmap = bitmap,
                                            recognition = recognition,
                                            rejectionMessage = currentOutcome.message,
                                            settings = settings,
                                            diagnostics = diagnostics,
                                            ignoreRegions = ignoreRegions
                                        )
                                    }
                                }
                            }
                            is OverlayValidationOutcome.Valid -> {
                                withContext(Dispatchers.IO) {
                                    DebugFrameSaver.saveDebugCapture(
                                        context = applicationContext,
                                        bitmap = bitmap,
                                        recognition = currentOutcome.recognition,
                                        rejectionMessage = "",
                                        decisionReason = "ACCEPTED: ${currentOutcome.decisionReason}",
                                        settings = settings,
                                        diagnostics = diagnostics,
                                        ignoreRegions = ignoreRegions
                                    )
                                }
                            }
                        }
                    }
                    outcome
                }
            } finally {
                if (!onnxRecorded) {
                    timing.addOnnxMs(
                        durationMs = SystemClock.elapsedRealtime() - onnxStartMs,
                        mutexWaitDurationMs = mutexWaitMs
                    )
                }
            }
        }
    }

    private suspend fun ensureEngineReady(threads: Int): Boolean {
        val engine = runtime.chessEngine
        when (engine.status.value) {
            EngineStatus.READY -> {
                engine.configureThreads(threads)
                return true
            }
            EngineStatus.INITIALIZING -> {
                val settled = withTimeoutOrNull(ENGINE_WAIT_TIMEOUT_MS) {
                    engine.status.first { it != EngineStatus.INITIALIZING }
                }
                if (settled == EngineStatus.READY) {
                    engine.configureThreads(threads)
                    return true
                }
                showShortToast("Engine Stockfish masih disiapkan, coba lagi sebentar.")
                return false
            }
            EngineStatus.OFFLINE,
            EngineStatus.ERROR -> {
                val init = engine.initialize(threads = threads, multiPv = ChessEngine.OVERLAY_MULTI_PV)
                if (init.isSuccess && engine.status.value == EngineStatus.READY) {
                    return true
                }
                val errMsg = engine.lastError.value ?: init.exceptionOrNull()?.message
                showShortToast(
                    if (errMsg.isNullOrBlank()) {
                        "Engine Stockfish belum siap."
                    } else {
                        "Engine Stockfish belum siap: $errMsg"
                    }
                )
                return false
            }
        }
    }

    private fun requestCaptureReconsent(
        permissionState: CapturePermissionState,
        captureState: CaptureState
    ) {
        val message = if (permissionState == CapturePermissionState.REVOKED_BY_SYSTEM ||
            captureState == CaptureState.STOPPED_BY_SYSTEM
        ) {
            "Izin rekam layar kedaluwarsa. Minta izin ulang di ChessVision..."
        } else {
            "Izin rekam layar belum aktif. Membuka ChessVision..."
        }
        showShortToast(message)
        ChessVisionRuntime.requestCaptureConsentFromOverlay()
        runCatching {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            startActivity(intent)
        }
    }

    private suspend fun awaitDisplayFrames(frameCount: Int) {
        repeat(frameCount) {
            suspendCancellableCoroutine<Unit> { cont ->
                val callback = Choreographer.FrameCallback {
                    if (cont.isActive) cont.resume(Unit)
                }
                Choreographer.getInstance().postFrameCallback(callback)
                cont.invokeOnCancellation {
                    Choreographer.getInstance().removeFrameCallback(callback)
                }
            }
        }
    }

    private fun toggleQuickMenu() {
        if (quickMenuView != null) {
            dismissQuickMenu(reason = OverlayDismissPolicy.REASON_MENU_TOGGLE)
            return
        }
        val bubble = bubbleView ?: return
        val bParams = bubbleParams ?: return

        val backdrop = View(this).apply {
            setOnClickListener {
                dismissQuickMenu(reason = OverlayDismissPolicy.REASON_MENU_BACKDROP)
            }
        }
        val backdropLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        val menu = OverlayQuickMenuView(
            context = this,
            onFlipOrientation = {
                flipOrientation()
                dismissQuickMenu(reason = OverlayDismissPolicy.REASON_FLIP_ORIENTATION)
            },
            onSelectTurnMode = { mode ->
                selectTurnMode(mode)
                dismissQuickMenu(reason = OverlayDismissPolicy.REASON_SELECT_TURN)
            },
            onCalibrateBoard = {
                dismissQuickMenu(reason = OverlayDismissPolicy.REASON_CALIBRATE_OPEN)
                openCalibrationOverlay()
            },
            onClearBoardLock = {
                clearBoardLock()
                dismissQuickMenu(reason = OverlayDismissPolicy.REASON_CLEAR_LOCK)
            },
            onClearArrows = {
                clearArrows()
                dismissQuickMenu(reason = OverlayDismissPolicy.REASON_CLEAR_ARROWS)
            },
            onCloseOverlay = {
                dismissQuickMenu(reason = OverlayDismissPolicy.REASON_CLOSE_OVERLAY)
                stopOverlayAndSelf()
            }
        )
        val currentSettings = settingsRepository.settings.value
        menu.updateState(
            orientationMode = currentSettings.orientationMode,
            effectiveOrientation = resolveEffectiveOrientation(),
            turnMode = currentSettings.turnMode,
            arrowsVisible = arrowsView?.visibility == View.VISIBLE,
            boardLockMode = currentSettings.boardLock.lockMode()
        )

        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        menu.measure(spec, spec)
        val menuW = menu.measuredWidth
        val menuH = menu.measuredHeight

        val (screenW, screenH) = currentScreenSize()
        val marginPx = (10 * resources.displayMetrics.density).roundToInt()
        val pos = OverlayWindowBounds.computeMenuPosition(
            bubbleX = bParams.x,
            bubbleY = bParams.y,
            bubbleWidth = bubble.width,
            bubbleHeight = bubble.height,
            menuWidth = menuW,
            menuHeight = menuH,
            screenWidth = screenW,
            screenHeight = screenH,
            marginPx = marginPx
        )

        val menuLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pos.x
            y = pos.y
        }

        try {
            windowManager.addView(backdrop, backdropLp)
            windowManager.addView(menu, menuLp)
            menuBackdropView = backdrop
            quickMenuView = menu
            quickMenuDisplaySnapshot = currentDisplaySnapshot()
            quickMenuConfigSnapshot = configSnapshotFrom(resources.configuration)
        } catch (_: Throwable) {
            runCatching { windowManager.removeViewImmediate(menu) }
            runCatching { windowManager.removeViewImmediate(backdrop) }
        }
    }

    private fun dismissQuickMenu(reason: String) {
        val hadMenu = quickMenuView != null || menuBackdropView != null
        if (hadMenu) {
            Log.d(OverlayDismissPolicy.LOG_TAG, "dismissQuickMenu reason=$reason")
        }
        quickMenuView?.let { menu ->
            runCatching { windowManager.removeViewImmediate(menu) }
        }
        quickMenuView = null

        menuBackdropView?.let { backdrop ->
            runCatching { windowManager.removeViewImmediate(backdrop) }
        }
        menuBackdropView = null
        quickMenuDisplaySnapshot = null
        quickMenuConfigSnapshot = null
    }

    private fun flipOrientation() {
        val currentEffective = resolveEffectiveOrientation()
        val nextMode = if (currentEffective == BoardOrientation.WHITE_BOTTOM) {
            OrientationMode.MANUAL_BLACK
        } else {
            OrientationMode.MANUAL_WHITE
        }
        settingsRepository.update { it.copy(orientationMode = nextMode) }

        val nextOrientation = if (nextMode == OrientationMode.MANUAL_BLACK) {
            BoardOrientation.BLACK_BOTTOM
        } else {
            BoardOrientation.WHITE_BOTTOM
        }
        lastDetectedOrientation = nextOrientation
        clearArrows()
        val label = if (nextOrientation == BoardOrientation.BLACK_BOTTOM) {
            "Hitam di bawah"
        } else {
            "Putih di bawah"
        }
        showShortToast("Orientasi: $label. Tap bubble untuk analisis.")
    }

    private fun selectTurnMode(mode: TurnMode) {
        settingsRepository.update { it.copy(turnMode = mode) }
        lastResolvedSide = mode.resolveSide(resolveEffectiveOrientation())
        clearArrows()
        val msg = when (mode) {
            TurnMode.AUTO -> "Giliran: Otomatis (ikuti sisi bawah papan)"
            TurnMode.WHITE -> "Giliran: Putih"
            TurnMode.BLACK -> "Giliran: Hitam"
        }
        showShortToast(msg)
    }

    private fun clearArrows() {
        currentOverlayData = null
        arrowsView?.clear()
        arrowsView?.visibility = View.INVISIBLE
        syncUiState()
    }

    private fun openCalibrationOverlay() {
        if (calibrationView != null) return
        activeAnalysisRunId++
        analysisJob?.cancel()
        dismissQuickMenu(reason = OverlayDismissPolicy.REASON_CALIBRATE_OPEN)
        clearArrows()

        val (screenW, screenH) = currentScreenSize()
        val existingLock = settingsRepository.settings.value.boardLock
        val initialBox = existingLock?.let { lock ->
            val sameOrientation = (lock.frameWidth >= lock.frameHeight) == (screenW >= screenH)
            if (sameOrientation) {
                lock.toPixelCorners(lock.frameWidth, lock.frameHeight)?.let { corners ->
                    BoardCoordinateMapper.frameCornersToScreenRect(
                        corners = corners,
                        frameWidth = lock.frameWidth,
                        frameHeight = lock.frameHeight,
                        screenWidth = screenW,
                        screenHeight = screenH
                    )
                }
            } else {
                null
            }
        }

        val initialIgnoreRegions = if (initialBox != null) {
            existingLock?.ignoreRegions.orEmpty()
        } else {
            emptyList()
        }

        val calView = BoardCalibrationOverlayView(
            context = this,
            initialBox = initialBox,
            initialIgnoreRegions = initialIgnoreRegions,
            onSave = { rect, ignoreRegions, windowOffsetX, windowOffsetY ->
                onCalibrationSaveRequested(rect, ignoreRegions, windowOffsetX, windowOffsetY)
            },
            onCancel = { cancelReason ->
                dismissCalibrationOverlay(restoreBubble = true, reason = cancelReason)
            }
        )

        val calLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }

        bubbleView?.visibility = View.INVISIBLE
        try {
            windowManager.addView(calView, calLp)
            calibrationView = calView
            calibrationDisplaySnapshot = currentDisplaySnapshot()
            calibrationConfigSnapshot = configSnapshotFrom(resources.configuration)
        } catch (t: Throwable) {
            runCatching { windowManager.removeViewImmediate(calView) }
            calibrationView = null
            calibrationDisplaySnapshot = null
            calibrationConfigSnapshot = null
            bubbleView?.visibility = View.VISIBLE
            showShortToast(t.message ?: "Gagal membuka kalibrasi area papan.")
        }
    }

    private fun dismissCalibrationOverlay(
        restoreBubble: Boolean = false,
        reason: String
    ) {
        val existing = calibrationView ?: return
        Log.d(OverlayDismissPolicy.LOG_TAG, "dismissCalibration reason=$reason")
        runCatching { windowManager.removeViewImmediate(existing) }
        calibrationView = null
        calibrationDisplaySnapshot = null
        calibrationConfigSnapshot = null
        if (OverlayDismissPolicy.shouldShowCalibrationDismissDebugToast(
                reason = reason,
                saveDebugFrames = settingsRepository.settings.value.saveDebugFrames
            )
        ) {
            showShortToast(OverlayDismissPolicy.formatCalibrationDismissDebugToast(reason))
        }
        if (restoreBubble) {
            bubbleView?.visibility = View.VISIBLE
            syncUiState()
        }
    }

    private fun onCalibrationSaveRequested(
        rect: ScreenRect,
        ignoreRegions: List<BoardIgnoreRegion>,
        windowOffsetX: Int,
        windowOffsetY: Int
    ) {
        // Close calibration window strictly before any frame capture.
        dismissCalibrationOverlay(
            restoreBubble = false,
            reason = OverlayDismissPolicy.REASON_SAVE
        )

        val previousSave = calibrationSaveJob
        calibrationSaveJob = serviceScope.launch {
            previousSave?.cancelAndJoin()
            saveManualCalibration(rect, ignoreRegions, windowOffsetX, windowOffsetY)
        }
    }

    private suspend fun saveManualCalibration(
        rect: ScreenRect,
        ignoreRegions: List<BoardIgnoreRegion>,
        windowOffsetX: Int,
        windowOffsetY: Int
    ) {
        try {
            val (screenW, screenH) = currentScreenSize()
            val capture = runtime.captureController
            var savedLock: BoardLock? = null

            if (capture.state() == CaptureState.ACTIVE) {
                savedLock = OverlayCaptureVisibilityHelper.withOverlaysHiddenForCapture(visibilityTarget) {
                    capture.prepareFreshFrame(discardCached = true)
                    awaitDisplayFrames(FRAMES_BEFORE_CAPTURE)
                    delay(CAPTURE_SETTLE_MS)

                    var frame = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
                    if (frame == null) {
                        withTimeoutOrNull(FRESH_FRAME_WAIT_MS) {
                            capture.frameNotifications.first()
                        }
                        frame = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
                    }
                    if (frame != null) {
                        val settings = settingsRepository.settings.value
                        val initialSide = settings.turnMode.resolveSide(lastDetectedOrientation)
                        frame.consume { bitmap ->
                            val gray = withContext(Dispatchers.Default) {
                                BitmapConverter.toGrayImage(bitmap)
                            }
                            val rawCorners = BoardCoordinateMapper.screenRectToFrameCorners(
                                rect = rect,
                                screenWidth = screenW,
                                screenHeight = screenH,
                                frameWidth = gray.width,
                                frameHeight = gray.height,
                                windowOffsetX = windowOffsetX,
                                windowOffsetY = windowOffsetY
                            ) ?: return@consume null
                            val maxShift = BoardDetector.lockedSnapMaxShiftPx(rawCorners)
                            val snapped = withContext(Dispatchers.Default) {
                                BoardDetector.snapCorners(
                                    img = gray,
                                    box = rawCorners,
                                    maxShiftPx = maxShift
                                )
                            }
                            val finalCorners = if (runtime.modelError.value == null) {
                                runCatching {
                                    runtime.recognitionMutex.withLock {
                                        if (!runtime.recognizer.isReady()) {
                                            runtime.recognizer.warmUp(settings.cpuUsageMode.onnxThreads)
                                        }
                                        val refined = runtime.recognizer.refineCornersForLock(
                                            gray = gray,
                                            initialCorners = snapped,
                                            sideToMove = initialSide,
                                            confidenceThreshold = settings.confidenceThreshold,
                                            orientationMode = settings.orientationMode,
                                            ignoreRegions = ignoreRegions
                                        )
                                        refined.result?.corners ?: snapped
                                    }
                                }.getOrElse { snapped }
                            } else {
                                snapped
                            }
                            val fingerprint = withContext(Dispatchers.Default) {
                                BoardDetector.extractColorFingerprint(gray, finalCorners)
                            }
                            BoardLock.fromPixelCorners(
                                corners = finalCorners,
                                frameWidth = gray.width,
                                frameHeight = gray.height,
                                isManual = true,
                                colorFingerprint = fingerprint,
                                ignoreRegions = ignoreRegions
                            )
                        }
                    } else {
                        null
                    }
                }
            }

            if (savedLock == null) {
                val metrics = DisplayMetricsCompat.currentCaptureMetrics(this)
                val fallbackCorners = BoardCoordinateMapper.screenRectToFrameCorners(
                    rect = rect,
                    screenWidth = screenW,
                    screenHeight = screenH,
                    frameWidth = metrics.width,
                    frameHeight = metrics.height,
                    windowOffsetX = windowOffsetX,
                    windowOffsetY = windowOffsetY
                )
                savedLock = fallbackCorners?.let {
                    BoardLock.fromPixelCorners(
                        corners = it,
                        frameWidth = metrics.width,
                        frameHeight = metrics.height,
                        isManual = true,
                        colorFingerprint = null,
                        ignoreRegions = ignoreRegions
                    )
                }
            }

            if (savedLock != null) {
                boardLockTracker.reset()
                settingsRepository.update { it.copy(boardLock = savedLock) }
                clearArrows()
                showShortToast("Area papan dikunci.")
            } else {
                showShortToast("Gagal menyimpan area papan.")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            showShortToast(t.message ?: "Gagal menyimpan area papan.")
        } finally {
            bubbleView?.visibility = View.VISIBLE
            syncUiState()
        }
    }

    private fun clearBoardLock() {
        boardLockTracker.reset()
        settingsRepository.update { it.copy(boardLock = null) }
        clearArrows()
        showShortToast("Kunci papan dilepas.")
    }

    private fun resolveEffectiveOrientation(): BoardOrientation {
        return when (settingsRepository.settings.value.orientationMode) {
            OrientationMode.AUTO -> lastDetectedOrientation
            OrientationMode.MANUAL_WHITE -> BoardOrientation.WHITE_BOTTOM
            OrientationMode.MANUAL_BLACK -> BoardOrientation.BLACK_BOTTOM
        }
    }

    private fun syncUiState() {
        val currentSettings = settingsRepository.settings.value
        val effectiveSide = when (currentSettings.turnMode) {
            TurnMode.AUTO -> if (currentOverlayData != null) {
                lastResolvedSide
            } else {
                currentSettings.turnMode.resolveSide(resolveEffectiveOrientation())
            }
            TurnMode.WHITE -> FenPosition.Side.WHITE
            TurnMode.BLACK -> FenPosition.Side.BLACK
        }
        val arrowsShown = arrowsView?.visibility == View.VISIBLE && currentOverlayData != null
        val lockMode = currentSettings.boardLock.lockMode()
        bubbleView?.updateState(
            analyzing = isAnalyzing,
            arrowsVisible = arrowsShown,
            turn = effectiveSide,
            mode = currentSettings.turnMode,
            lockMode = lockMode
        )
        quickMenuView?.updateState(
            orientationMode = currentSettings.orientationMode,
            effectiveOrientation = resolveEffectiveOrientation(),
            turnMode = currentSettings.turnMode,
            arrowsVisible = arrowsShown,
            boardLockMode = lockMode
        )
    }

    private fun showShortToast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    private fun reclampBubbleToScreen() {
        val bubble = bubbleView ?: return
        val lp = bubbleParams ?: return
        val (screenW, screenH) = currentScreenSize()
        val clamped = OverlayWindowBounds.clampBubblePosition(
            x = lp.x,
            y = lp.y,
            bubbleWidth = bubble.width,
            bubbleHeight = bubble.height,
            screenWidth = screenW,
            screenHeight = screenH
        )
        lp.x = clamped.x
        lp.y = clamped.y
        runCatching { windowManager.updateViewLayout(bubble, lp) }
    }

    private fun currentScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            max(1, bounds.width()) to max(1, bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            max(1, dm.widthPixels) to max(1, dm.heightPixels)
        }
    }

    private fun currentDisplaySnapshot(): DisplaySnapshot {
        val (screenW, screenH) = currentScreenSize()
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val rotation = dm.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: run {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }
        return DisplaySnapshot(
            width = screenW,
            height = screenH,
            rotation = rotation
        )
    }

    private fun configSnapshotFrom(config: Configuration): ConfigSnapshot {
        return ConfigSnapshot(
            orientation = config.orientation,
            screenWidthDp = config.screenWidthDp,
            screenHeightDp = config.screenHeightDp,
            densityDpi = config.densityDpi
        )
    }

    private fun registerDisplayListener() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                val current = currentDisplaySnapshot()
                if (OverlayDismissPolicy.shouldHandleDisplayChanged(
                        displayId = displayId,
                        previous = lastBubbleDisplaySnapshot,
                        current = current
                    )
                ) {
                    lastBubbleDisplaySnapshot = current
                    reclampBubbleToScreen()
                }
                val reason = OverlayDismissPolicy.displayChangedReason(displayId)
                if (quickMenuView != null &&
                    OverlayDismissPolicy.shouldHandleDisplayChanged(
                        displayId = displayId,
                        previous = quickMenuDisplaySnapshot,
                        current = current
                    )
                ) {
                    dismissQuickMenu(reason = reason)
                }
                if (calibrationView != null &&
                    OverlayDismissPolicy.shouldHandleDisplayChanged(
                        displayId = displayId,
                        previous = calibrationDisplaySnapshot,
                        current = current
                    )
                ) {
                    dismissCalibrationOverlay(restoreBubble = true, reason = reason)
                }
            }
        }
        dm.registerDisplayListener(listener, null)
        displayListener = listener
    }

    private fun unregisterDisplayListener() {
        displayListener?.let { listener ->
            val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            runCatching { dm.unregisterDisplayListener(listener) }
        }
        displayListener = null
    }

    private fun detachAllOverlayWindows(reason: String) {
        dismissCalibrationOverlay(restoreBubble = false, reason = reason)
        dismissQuickMenu(reason = reason)
        bubbleView?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        bubbleView = null
        bubbleParams = null

        arrowsView?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        arrowsView = null
    }

    private fun startPrewarmInBackground() {
        if (prewarmJob?.isActive == true) return
        val settings = settingsRepository.settings.value
        prewarmJob = serviceScope.launch(Dispatchers.Default) {
            val report = OverlayPrewarmer.prewarm(
                recognitionMutex = runtime.recognitionMutex,
                isRecognizerReady = { runtime.recognizer.isReady() },
                warmUpRecognizer = {
                    runtime.recognizer.warmUp(settings.cpuUsageMode.onnxThreads)
                },
                initializeEngine = {
                    runtime.chessEngine.initialize(
                        threads = settings.engineThreads,
                        multiPv = ChessEngine.OVERLAY_MULTI_PV
                    )
                },
                onModelError = { err -> runtime.setModelError(err) },
                clockMs = { SystemClock.elapsedRealtime() }
            )
            Log.d(OverlayTimingTracker.LOG_TAG, report.formatLogMessage())
        }
    }

    private fun stopOverlayAndSelf() {
        activeAnalysisRunId++
        prewarmJob?.cancel()
        analysisJob?.cancel()
        calibrationSaveJob?.cancel()
        detachAllOverlayWindows(reason = OverlayDismissPolicy.REASON_STOP)
        _isRunning.value = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.overlay_notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.overlay_notification_channel_desc)
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            createStopIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, getString(R.string.overlay_notification_stop), stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "chessvision_overlay"
        private const val NOTIFICATION_ID = 1002
        private const val FRAMES_BEFORE_CAPTURE = 2
        private const val CAPTURE_SETTLE_MS = 40L
        private const val FRESH_FRAME_WAIT_MS = 650L
        private const val OVERLAY_MAX_FRAME_AGE_MS = 10_000L
        private const val ENGINE_WAIT_TIMEOUT_MS = 3_000L

        const val ACTION_START = "com.chessvision.app.overlay.ACTION_START"
        const val ACTION_STOP = "com.chessvision.app.overlay.ACTION_STOP"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun createStartIntent(context: Context): Intent {
            return Intent(context, OverlayService::class.java).apply {
                action = ACTION_START
            }
        }

        fun createStopIntent(context: Context): Intent {
            return Intent(context, OverlayService::class.java).apply {
                action = ACTION_STOP
            }
        }
    }
}
