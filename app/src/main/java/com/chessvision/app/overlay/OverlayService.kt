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
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.chessvision.app.MainActivity
import com.chessvision.app.R
import com.chessvision.app.book.BookEntry
import com.chessvision.app.book.OpeningBook
import com.chessvision.app.capture.CapturePermissionState
import com.chessvision.app.capture.CaptureState
import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.AppSettingsRepository
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.OrientationMode
import com.chessvision.app.core.TurnMode
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.engine.MoveCandidate
import com.chessvision.app.engine.MoveOrigin
import com.chessvision.app.engine.UciMove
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
import kotlinx.coroutines.isActive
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
    private var prewarmJob: Job? = null
    private var settingsObserverJob: Job? = null
    private var autoReanalysisJob: Job? = null
    private val autoReanalysisPolicy = AutoReanalysisPolicy()
    private var openingBook: OpeningBook? = null
    private var lastOpeningLabel: String? = null
    private var isAutoAnalyzing: Boolean = false

    private var arrowsView: MoveArrowsOverlayView? = null
    private var bubbleView: FloatingBubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var menuBackdropView: View? = null
    private var quickMenuView: OverlayQuickMenuView? = null

    private var dragOriginX: Int = 0
    private var dragOriginY: Int = 0

    private var isAnalyzing: Boolean = false
    private var activeAnalysisRunId: Long = 0L
    private var lastDetectedOrientation: BoardOrientation = BoardOrientation.WHITE_BOTTOM
    private var lastResolvedSide: FenPosition.Side = FenPosition.Side.WHITE
    private var currentOverlayData: MoveOverlayData? = null
    private var displayListener: DisplayManager.DisplayListener? = null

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

        serviceScope.launch(Dispatchers.IO) {
            openingBook = runCatching { OpeningBook.load(applicationContext) }.getOrNull()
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
                startAutoReanalysisLoop()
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
        reclampBubbleToScreen()
        dismissQuickMenu()
    }

    override fun onDestroy() {
        activeAnalysisRunId++
        prewarmJob?.cancel()
        analysisJob?.cancel()
        autoReanalysisJob?.cancel()
        settingsObserverJob?.cancel()
        serviceScope.cancel()
        unregisterDisplayListener()
        detachAllOverlayWindows()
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
                dismissQuickMenu()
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
        dismissQuickMenu()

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
        currentOverlayData = null
        arrowsView?.clear()
        arrowsView?.visibility = View.INVISIBLE
        isAnalyzing = true
        syncUiState()

        val timing = OverlayTimingTracker { SystemClock.elapsedRealtime() }
        val settings = settingsRepository.settings.value
        var outcomeLabel = "aborted"
        var finishedTiming: TapAnalysisTiming? = null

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
                        timing = timing
                    )
                }
            }
            if (outcome == null) {
                outcomeLabel = "no_frame"
                return
            }

            val validRec = when (outcome) {
                is OverlayValidationOutcome.Rejected -> {
                    outcomeLabel = "rejected"
                    showShortToast(outcome.message)
                    return
                }
                is OverlayValidationOutcome.Valid -> outcome.recognition
            }

            lastDetectedOrientation = validRec.orientation
            lastResolvedSide = validRec.fen.sideToMove
            syncUiState()

            autoReanalysisPolicy.onAnalyzed(validRec.fen.value)
            renderOpeningBookSuggestion(validRec, settings, showToast = true)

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
                if (settings.saveDebugFrames) {
                    showShortToast(snapshot.formatDebugToast())
                } else {
                    showShortToast(
                        OverlayTurnResolver.formatTurnLabel(validRec.fen.sideToMove, settings.turnMode)
                    )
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

    /**
     * Shows the opening book suggestion for the recognized position while the engine is still
     * searching. Book arrows use their own colour so they stay visually distinct from the
     * Stockfish arrows that replace them once the search completes.
     */
    private fun renderOpeningBookSuggestion(
        recognition: RecognitionResult,
        settings: AppSettings,
        showToast: Boolean
    ) {
        if (!settings.openingBookEnabled) return
        val book = openingBook ?: return
        val entry = book.lookup(recognition.fen.value, settings.openingBookBand) ?: return
        val candidates = bookCandidates(entry)
        if (candidates.isEmpty()) return
        val (screenW, screenH) = currentScreenSize()
        renderOverlayCandidates(
            candidates = candidates,
            recognition = recognition,
            screenWidth = screenW,
            screenHeight = screenH
        )
        val label = entry.displayName
        if (label != null && label != lastOpeningLabel) {
            lastOpeningLabel = label
            if (showToast) {
                showShortToast("Opening: " + label)
            }
        }
    }

    /**
     * Converts the most played book continuations into overlay candidates. The percentage is
     * the real game frequency from the opening database, not an engine evaluation.
     */
    private fun bookCandidates(entry: BookEntry): List<MoveCandidate> {
        return entry.moves
            .take(MoveArrowsOverlayView.MAX_VISIBLE_CANDIDATES)
            .mapIndexedNotNull { index, move ->
                val parsed = UciMove.parse(move.uci) ?: return@mapIndexedNotNull null
                MoveCandidate(
                    move = parsed,
                    score = null,
                    depth = 0,
                    pv = listOf(move.uci),
                    percentage = move.percentage.toInt().coerceIn(0, 100),
                    multipv = index + 1,
                    origin = MoveOrigin.OPENING_BOOK
                )
            }
    }

    /**
     * Polls the board in the background and re-runs the analysis whenever the position
     * changes. The overlay windows are hidden only for the capture window itself, so the
     * arrows reappear as soon as a clean frame has been grabbed.
     */
    private fun startAutoReanalysisLoop() {
        if (autoReanalysisJob?.isActive == true) return
        autoReanalysisJob = serviceScope.launch {
            while (isActive) {
                val settings = settingsRepository.settings.value
                delay(settings.autoReanalysisIntervalMs.coerceAtLeast(MIN_AUTO_POLL_DELAY_MS))
                val current = settingsRepository.settings.value
                if (!current.autoReanalysisEnabled) continue
                if (isAnalyzing || isAutoAnalyzing) continue
                if (runtime.captureController.state() != CaptureState.ACTIVE) continue

                val outcome = captureAndRecognizeForAuto(current) ?: continue
                val recognition = when (outcome) {
                    is OverlayValidationOutcome.Rejected -> continue
                    is OverlayValidationOutcome.Valid -> outcome.recognition
                }
                val decision = autoReanalysisPolicy.observe(recognition.fen.value)
                if (decision is AutoReanalysisPolicy.Decision.Reanalyze) {
                    runAutoAnalysis(recognition)
                }
            }
        }
    }

    /**
     * Runs the engine for a position detected by the auto re-analysis loop and refreshes the
     * overlay arrows. Mirrors the tap flow, but without the user facing toast.
     */
    private suspend fun runAutoAnalysis(recognition: RecognitionResult) {
        val settings = settingsRepository.settings.value
        val runId = ++activeAnalysisRunId
        isAutoAnalyzing = true
        clearArrows()
        syncUiState()
        try {
            if (!ensureEngineReady(settings.engineThreads)) return
            autoReanalysisPolicy.onAnalyzed(recognition.fen.value)
            renderOpeningBookSuggestion(recognition, settings, showToast = false)

            val (screenW, screenH) = currentScreenSize()
            val progressGate = ProgressiveArrowGate()
            val analysisResult = runtime.chessEngine.analyze(
                recognition = recognition,
                depth = settings.engineDepth,
                multiPv = ChessEngine.OVERLAY_MULTI_PV,
                moveTimeMs = settings.engineMoveTimeMs,
                onProgress = { progressCandidates, depth ->
                    val topProgress = progressCandidates.take(MoveArrowsOverlayView.MAX_VISIBLE_CANDIDATES)
                    if (progressGate.shouldRenderProgress(topProgress, depth)) {
                        serviceScope.launch(Dispatchers.Main.immediate) {
                            if (runId != activeAnalysisRunId) return@launch
                            renderOverlayCandidates(
                                candidates = topProgress,
                                recognition = recognition,
                                screenWidth = screenW,
                                screenHeight = screenH
                            )
                        }
                    }
                }
            )
            if (runId != activeAnalysisRunId) return
            analysisResult.onSuccess { analysis ->
                val candidates = analysis.candidates.take(MoveArrowsOverlayView.MAX_VISIBLE_CANDIDATES)
                if (candidates.isNotEmpty()) {
                    renderOverlayCandidates(
                        candidates = candidates,
                        recognition = recognition,
                        screenWidth = screenW,
                        screenHeight = screenH
                    )
                }
            }
        } finally {
            if (runId == activeAnalysisRunId) {
                isAutoAnalyzing = false
                syncUiState()
            }
        }
    }

    /**
     * Captures one frame for the auto re-analysis loop. The overlay windows are hidden only
     * while the frame is grabbed, then the arrows reappear immediately; recognition runs on
     * the already captured clean bitmap.
     */
    private suspend fun captureAndRecognizeForAuto(settings: AppSettings): OverlayValidationOutcome? {
        val capture = runtime.captureController
        val captured = OverlayCaptureVisibilityHelper.withOverlaysHiddenForCapture(
            target = visibilityTarget,
            restoreArrows = true
        ) {
            capture.prepareFreshFrame(discardCached = true)
            awaitDisplayFrames(FRAMES_BEFORE_CAPTURE)
            delay(CAPTURE_SETTLE_MS)
            capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
        }
        val frame = captured ?: return null

        if (capture.state() != CaptureState.ACTIVE) {
            frame.bitmap.let { if (!it.isRecycled) it.recycle() }
            return null
        }

        val modelErr = runtime.modelError.value
        if (modelErr != null) {
            frame.bitmap.let { if (!it.isRecycled) it.recycle() }
            return null
        }

        val initialSide = settings.turnMode.resolveSide(lastDetectedOrientation)
        return runtime.recognitionMutex.withLock {
            if (!runtime.recognizer.isReady()) {
                runtime.recognizer.warmUp(settings.cpuUsageMode.onnxThreads)
            }
            frame.consume { bitmap ->
                val rawRecognition = runtime.recognizer.recognize(
                    bitmap = bitmap,
                    sideToMove = initialSide,
                    confidenceThreshold = settings.confidenceThreshold,
                    orientationMode = settings.orientationMode
                )
                val recognition = rawRecognition?.let {
                    OverlayTurnResolver.applyTurn(it, settings.turnMode)
                }
                OverlayAnalysisValidator.validate(recognition)
            }
        }
    }

    /**
     * Toggles the background re-analysis loop from the quick menu.
     */
    private fun toggleAutoReanalysis() {
        val next = !settingsRepository.settings.value.autoReanalysisEnabled
        settingsRepository.update { it.copy(autoReanalysisEnabled = next) }
        if (next) {
            startAutoReanalysisLoop()
        } else {
            autoReanalysisJob?.cancel()
            autoReanalysisJob = null
        }
        val label = if (next) "Aktif" else "Nonaktif"
        showShortToast("Auto analisis: " + label)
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
        timing: OverlayTimingTracker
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
                    val rawRecognition = runtime.recognizer.recognize(
                        bitmap = bitmap,
                        sideToMove = initialSide,
                        confidenceThreshold = settings.confidenceThreshold,
                        orientationMode = settings.orientationMode
                    )
                    val recognition = rawRecognition?.let {
                        OverlayTurnResolver.applyTurn(it, settings.turnMode)
                    }
                    val outcome = OverlayAnalysisValidator.validate(recognition)
                    timing.addOnnxMs(
                        durationMs = SystemClock.elapsedRealtime() - onnxStartMs,
                        mutexWaitDurationMs = mutexWaitMs
                    )
                    onnxRecorded = true
                    if (settings.saveDebugFrames &&
                        outcome is OverlayValidationOutcome.Rejected &&
                        (!outcome.retryable || isFinalAttempt)
                    ) {
                        withContext(Dispatchers.IO) {
                            DebugFrameSaver.saveRejectedCapture(
                                context = applicationContext,
                                bitmap = bitmap,
                                recognition = recognition,
                                rejectionMessage = outcome.message,
                                settings = settings
                            )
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
            dismissQuickMenu()
            return
        }
        val bubble = bubbleView ?: return
        val bParams = bubbleParams ?: return

        val backdrop = View(this).apply {
            setOnClickListener { dismissQuickMenu() }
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
                dismissQuickMenu()
            },
            onSelectTurnMode = { mode ->
                selectTurnMode(mode)
                dismissQuickMenu()
            },
            onToggleAutoReanalysis = {
                toggleAutoReanalysis()
                dismissQuickMenu()
            },
            onClearArrows = {
                clearArrows()
                dismissQuickMenu()
            },
            onCloseOverlay = {
                dismissQuickMenu()
                stopOverlayAndSelf()
            }
        )
        val currentSettings = settingsRepository.settings.value
        menu.updateState(
            orientationMode = currentSettings.orientationMode,
            effectiveOrientation = resolveEffectiveOrientation(),
            turnMode = currentSettings.turnMode,
            arrowsVisible = arrowsView?.visibility == View.VISIBLE,
            autoReanalysisEnabled = currentSettings.autoReanalysisEnabled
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
        } catch (_: Throwable) {
            runCatching { windowManager.removeViewImmediate(menu) }
            runCatching { windowManager.removeViewImmediate(backdrop) }
        }
    }

    private fun dismissQuickMenu() {
        quickMenuView?.let { menu ->
            runCatching { windowManager.removeViewImmediate(menu) }
        }
        quickMenuView = null

        menuBackdropView?.let { backdrop ->
            runCatching { windowManager.removeViewImmediate(backdrop) }
        }
        menuBackdropView = null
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
        bubbleView?.updateState(
            analyzing = isAnalyzing,
            arrowsVisible = arrowsShown,
            turn = effectiveSide,
            mode = currentSettings.turnMode
        )
        quickMenuView?.updateState(
            orientationMode = currentSettings.orientationMode,
            effectiveOrientation = resolveEffectiveOrientation(),
            turnMode = currentSettings.turnMode,
            arrowsVisible = arrowsShown,
            autoReanalysisEnabled = currentSettings.autoReanalysisEnabled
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

    private fun registerDisplayListener() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                reclampBubbleToScreen()
                dismissQuickMenu()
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

    private fun detachAllOverlayWindows() {
        dismissQuickMenu()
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
        autoReanalysisJob?.cancel()
        autoReanalysisJob = null
        detachAllOverlayWindows()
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
        private const val MIN_AUTO_POLL_DELAY_MS = 400L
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
