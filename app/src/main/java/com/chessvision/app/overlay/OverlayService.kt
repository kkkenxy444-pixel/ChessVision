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
import com.chessvision.app.capture.CapturePermissionState
import com.chessvision.app.capture.CaptureState
import com.chessvision.app.capture.CapturedFrame
import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.AppSettingsRepository
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.ChessAttackDetector
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.OrientationMode
import com.chessvision.app.core.TurnMode
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.engine.MoveCandidate
import com.chessvision.app.recognition.CachedBoardGeometry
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
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Foreground service managing the floating bubble, quick-action menu, touch-transparent
 * full-screen move arrow overlay, and turn-aware automatic board analysis above other chess apps.
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var runtime: ChessVisionRuntime
    private lateinit var settingsRepository: AppSettingsRepository

    private var runtimeAcquired = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var analysisJob: Job? = null
    private var autoMonitorJob: Job? = null
    private var prewarmJob: Job? = null
    private var settingsObserverJob: Job? = null
    private var captureObserverJob: Job? = null

    private var arrowsView: MoveArrowsOverlayView? = null
    private var bubbleView: FloatingBubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var menuBackdropView: View? = null
    private var quickMenuView: OverlayQuickMenuView? = null

    private var dragOriginX: Int = 0
    private var dragOriginY: Int = 0
    private var isDraggingBubble: Boolean = false

    private var isAnalyzing: Boolean = false
    private var isRecognizing: Boolean = false
    private var activeAnalysisRunId: Long = 0L
    private var lastDetectedOrientation: BoardOrientation = BoardOrientation.WHITE_BOTTOM
    private var lastResolvedSide: FenPosition.Side = FenPosition.Side.WHITE
    private var currentOverlayData: MoveOverlayData? = null
    private var displayListener: DisplayManager.DisplayListener? = null

    private val autoCoordinator = AutoOverlayCoordinator()
    private var visualBaseline: BoardVisualFingerprint? = null
    private var lastCleanBoardFingerprint: BoardVisualFingerprint? = null
    private var baselineNeedsRefresh: Boolean = true
    private var needsImmediateAutoScan: Boolean = true
    private var lastOverlayUiChangeMs: Long = 0L
    private var overlayUiEpoch: Long = 0L

    private var lastObservedCaptureState: CaptureState = CaptureState.IDLE
    private var lastObservedAutoEnabled: Boolean? = null
    private var lastObservedOrientationMode: OrientationMode? = null
    private var lastObservedTurnMode: TurnMode? = null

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
        lastObservedCaptureState = runtime.captureController.state()

        settingsObserverJob = serviceScope.launch {
            settingsRepository.settings.collect { settings ->
                val captureIntervalMs = (settings.effectiveIntervalMs / 4L).coerceIn(150L, 350L)
                runtime.captureController.updateMinCaptureIntervalMs(captureIntervalMs)

                val autoToggled = lastObservedAutoEnabled != null &&
                    lastObservedAutoEnabled != settings.autoAnalysisEnabled
                val orientationChanged = lastObservedOrientationMode != null &&
                    lastObservedOrientationMode != settings.orientationMode
                val turnChanged = lastObservedTurnMode != null &&
                    lastObservedTurnMode != settings.turnMode

                lastObservedAutoEnabled = settings.autoAnalysisEnabled
                lastObservedOrientationMode = settings.orientationMode
                lastObservedTurnMode = settings.turnMode

                if (orientationChanged || turnChanged || (autoToggled && settings.autoAnalysisEnabled)) {
                    autoCoordinator.reset()
                    if (settings.autoAnalysisEnabled) {
                        requestAutoRescan()
                    }
                } else if (autoToggled && !settings.autoAnalysisEnabled) {
                    autoCoordinator.onManualTapStarted()
                }

                syncAutoMonitorState()
                syncUiState()
            }
        }

        captureObserverJob = serviceScope.launch {
            runtime.captureController.captureState.collect { state ->
                val previousState = lastObservedCaptureState
                lastObservedCaptureState = state

                if (state == CaptureState.ACTIVE) {
                    if (settingsRepository.settings.value.autoAnalysisEnabled) {
                        requestAutoRescan()
                    }
                    syncAutoMonitorState()
                } else {
                    syncAutoMonitorState()
                    if (previousState == CaptureState.ACTIVE &&
                        bubbleView != null &&
                        (state == CaptureState.STOPPED_BY_SYSTEM || state == CaptureState.ERROR)
                    ) {
                        cancelActiveAnalysis()
                        autoCoordinator.reset()
                        clearArrows(prepareFrame = false)
                        if (settingsRepository.settings.value.autoAnalysisEnabled) {
                            showShortToast("Rekam layar berhenti. Tap bubble untuk aktifkan lagi.")
                        }
                    }
                }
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
                syncAutoMonitorState()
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
        markOverlayUiChanged()
    }

    override fun onDestroy() {
        activeAnalysisRunId++
        autoMonitorJob?.cancel()
        prewarmJob?.cancel()
        analysisJob?.cancel()
        settingsObserverJob?.cancel()
        captureObserverJob?.cancel()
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
                isDraggingBubble = true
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
            },
            onDragEnd = {
                isDraggingBubble = false
                markOverlayUiChanged()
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

        launchAnalysis(isAutoTrigger = false)
    }

    private fun cancelActiveAnalysis() {
        activeAnalysisRunId++
        analysisJob?.cancel()
        analysisJob = null
        isRecognizing = false
        isAnalyzing = false
        syncUiState()
    }

    private fun launchAnalysis(isAutoTrigger: Boolean) {
        val previousJob = analysisJob
        val runId = ++activeAnalysisRunId
        isRecognizing = true
        visualBaseline = null
        baselineNeedsRefresh = true
        overlayUiEpoch++
        analysisJob = serviceScope.launch {
            previousJob?.cancelAndJoin()
            performAnalysis(runId = runId, isAutoTrigger = isAutoTrigger)
        }
    }

    private fun syncAutoMonitorState() {
        val shouldRun = bubbleView != null &&
            settingsRepository.settings.value.autoAnalysisEnabled &&
            runtime.captureController.state() == CaptureState.ACTIVE

        if (shouldRun) {
            if (autoMonitorJob?.isActive != true) {
                needsImmediateAutoScan = true
                baselineNeedsRefresh = true
                visualBaseline = null
                autoMonitorJob = serviceScope.launch {
                    runAutoMonitorLoop()
                }
            }
        } else {
            autoMonitorJob?.cancel()
            autoMonitorJob = null
        }
    }

    private fun requestAutoRescan() {
        needsImmediateAutoScan = true
        baselineNeedsRefresh = true
        visualBaseline = null
        lastCleanBoardFingerprint = null
    }

    private fun markOverlayUiChanged(prepareFrame: Boolean = true) {
        overlayUiEpoch++
        lastOverlayUiChangeMs = SystemClock.elapsedRealtime()
        baselineNeedsRefresh = true
        if (prepareFrame && !isRecognizing && runtime.captureController.state() == CaptureState.ACTIVE) {
            runtime.captureController.prepareFreshFrame(discardCached = true)
        }
    }

    private suspend fun runAutoMonitorLoop() {
        var lastAutoScanTriggeredMs = 0L

        while (coroutineContext.isActive) {
            val settings = settingsRepository.settings.value
            if (!settings.autoAnalysisEnabled) break

            val capture = runtime.captureController
            if (capture.state() != CaptureState.ACTIVE) break

            if (isDraggingBubble || quickMenuView != null) {
                baselineNeedsRefresh = true
                delay(AUTO_PAUSE_POLL_MS)
                continue
            }

            if (runtime.modelError.value != null) {
                delay(AUTO_ERROR_BACKOFF_MS)
                continue
            }

            if (isRecognizing || (analysisJob?.isActive == true && arrowsView?.visibility != View.VISIBLE)) {
                delay(AUTO_BUSY_POLL_MS)
                continue
            }

            if (needsImmediateAutoScan) {
                if (analysisJob?.isActive == true) {
                    delay(AUTO_BUSY_POLL_MS)
                    continue
                }
                delay(INITIAL_AUTO_SCAN_DELAY_MS)
                if (isDraggingBubble || quickMenuView != null || isRecognizing) {
                    continue
                }
                needsImmediateAutoScan = false
                lastAutoScanTriggeredMs = SystemClock.elapsedRealtime()
                launchAnalysis(isAutoTrigger = true)
                continue
            }

            if (baselineNeedsRefresh || visualBaseline == null) {
                val elapsedSinceChange = SystemClock.elapsedRealtime() - lastOverlayUiChangeMs
                if (elapsedSinceChange < BASELINE_SETTLE_MS) {
                    delay(BASELINE_SETTLE_MS - elapsedSinceChange)
                    continue
                }
                val capturedBaseline = captureVisualBaseline(
                    geometry = autoCoordinator.lastConfirmedGeometry,
                    allowCleanFallback = arrowsView?.visibility != View.VISIBLE
                )
                if (capturedBaseline != null) {
                    visualBaseline = capturedBaseline
                    baselineNeedsRefresh = false
                } else {
                    delay(AUTO_PAUSE_POLL_MS)
                }
                continue
            }

            val watchPollMs = (settings.effectiveIntervalMs / 3L)
                .coerceIn(MIN_WATCH_POLL_MS, MAX_WATCH_POLL_MS)

            var peekFrame = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
            if (peekFrame == null) {
                withTimeoutOrNull(watchPollMs) {
                    capture.frameNotifications.first()
                }
                if (isDraggingBubble || quickMenuView != null || isRecognizing || baselineNeedsRefresh) {
                    continue
                }
                if (capture.state() != CaptureState.ACTIVE) break
                peekFrame = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
            }
            if (peekFrame == null) {
                continue
            }

            if (isDraggingBubble || quickMenuView != null || isRecognizing || baselineNeedsRefresh) {
                if (!peekFrame.bitmap.isRecycled) peekFrame.bitmap.recycle()
                continue
            }
            if (capture.state() != CaptureState.ACTIVE) {
                if (!peekFrame.bitmap.isRecycled) peekFrame.bitmap.recycle()
                break
            }

            val watchEpoch = overlayUiEpoch
            val watchGeometry = autoCoordinator.lastConfirmedGeometry
            val currentFp = peekFrame.consume { bitmap ->
                BoardVisualFingerprint.extractFromBitmapScaled(bitmap, watchGeometry)
            } ?: continue

            if (overlayUiEpoch != watchEpoch || baselineNeedsRefresh) {
                continue
            }

            if (!BoardVisualFingerprint.hasChanged(visualBaseline, currentFp)) {
                continue
            }

            val settledFp = awaitVisualStability(
                initialFingerprint = currentFp,
                geometry = watchGeometry,
                expectedEpoch = watchEpoch
            ) ?: continue

            if (overlayUiEpoch != watchEpoch || baselineNeedsRefresh) {
                continue
            }

            // Screen returned to baseline (e.g., piece picked up and placed back on same square).
            if (!BoardVisualFingerprint.hasChanged(visualBaseline, settledFp)) {
                visualBaseline = settledFp
                continue
            }

            val minCooldownMs = (settings.effectiveIntervalMs / 2L).coerceIn(
                MIN_AUTO_SCAN_COOLDOWN_MS,
                MAX_AUTO_SCAN_COOLDOWN_MS
            )
            val sinceLastScan = SystemClock.elapsedRealtime() - lastAutoScanTriggeredMs
            if (sinceLastScan < minCooldownMs) {
                delay(minCooldownMs - sinceLastScan)
            }

            if (isDraggingBubble || quickMenuView != null || isRecognizing ||
                overlayUiEpoch != watchEpoch || baselineNeedsRefresh
            ) {
                continue
            }

            lastAutoScanTriggeredMs = SystemClock.elapsedRealtime()
            launchAnalysis(isAutoTrigger = true)
        }
    }

    private suspend fun captureVisualBaseline(
        geometry: CachedBoardGeometry?,
        allowCleanFallback: Boolean
    ): BoardVisualFingerprint? {
        val epoch = overlayUiEpoch
        val capture = runtime.captureController
        if (capture.state() != CaptureState.ACTIVE) return null

        awaitDisplayFrames(FRAMES_BEFORE_CAPTURE)
        delay(CAPTURE_SETTLE_MS)
        if (overlayUiEpoch != epoch || isRecognizing) return null

        var frame = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
        if (frame == null) {
            withTimeoutOrNull(BASELINE_FRAME_WAIT_MS) {
                capture.frameNotifications.first()
            }
            if (overlayUiEpoch != epoch || isRecognizing) return null
            frame = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
        }

        if (frame != null) {
            return frame.consume { bitmap ->
                BoardVisualFingerprint.extractFromBitmapScaled(bitmap, geometry)
            }
        }

        if (allowCleanFallback) {
            val fallback = lastCleanBoardFingerprint
            if (fallback != null) {
                val expectedRegion = geometry?.scaleToFrame(fallback.frameWidth, fallback.frameHeight)
                val matches = if (expectedRegion != null) {
                    fallback.isBoardRegion && fallback.region == expectedRegion
                } else {
                    !fallback.isBoardRegion
                }
                if (matches) {
                    return fallback
                }
            }
        }
        return null
    }

    private suspend fun awaitVisualStability(
        initialFingerprint: BoardVisualFingerprint,
        geometry: CachedBoardGeometry?,
        expectedEpoch: Long
    ): BoardVisualFingerprint? {
        val capture = runtime.captureController
        var latestFp = initialFingerprint

        repeat(MAX_VISUAL_SETTLE_STEPS) {
            if (isDraggingBubble || quickMenuView != null || isRecognizing ||
                overlayUiEpoch != expectedEpoch || capture.state() != CaptureState.ACTIVE
            ) {
                return null
            }

            capture.prepareFreshFrame(discardCached = false)
            delay(AUTO_STABILITY_DELAY_MS)

            if (isDraggingBubble || quickMenuView != null || isRecognizing ||
                overlayUiEpoch != expectedEpoch || capture.state() != CaptureState.ACTIVE
            ) {
                return null
            }

            val nextFrame = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
                ?: return latestFp
            val nextFp = nextFrame.consume { bitmap ->
                BoardVisualFingerprint.extractFromBitmapScaled(bitmap, geometry)
            } ?: return latestFp

            if (!BoardVisualFingerprint.hasChanged(latestFp, nextFp)) {
                return nextFp
            }
            latestFp = nextFp
        }
        return latestFp
    }

    private suspend fun performAnalysis(runId: Long, isAutoTrigger: Boolean) {
        val preservedOverlayData = if (isAutoTrigger) currentOverlayData else null
        if (!isAutoTrigger) {
            autoCoordinator.onManualTapStarted()
            currentOverlayData = null
            arrowsView?.clear()
            arrowsView?.visibility = View.INVISIBLE
        }
        isAnalyzing = true
        isRecognizing = true
        syncUiState()

        val timing = OverlayTimingTracker { SystemClock.elapsedRealtime() }
        val settings = settingsRepository.settings.value
        var outcomeLabel = "aborted"
        var finishedTiming: TapAnalysisTiming? = null

        try {
            val outcome = try {
                OverlayAnalysisValidator.executeWithSingleRetry { attemptIndex ->
                    if (attemptIndex > 0) {
                        timing.markRetryUsed()
                    }
                    captureAndRecognizeOnce(
                        settings = settings,
                        discardCached = attemptIndex == 0,
                        isFinalAttempt = attemptIndex > 0,
                        isAutoTrigger = isAutoTrigger,
                        cachedGeometry = if (attemptIndex == 0) autoCoordinator.lastConfirmedGeometry else null,
                        timing = timing
                    )
                }
            } finally {
                if (runId == activeAnalysisRunId) {
                    isRecognizing = false
                }
            }

            if (runId != activeAnalysisRunId) {
                outcomeLabel = "superseded"
                return
            }

            if (outcome == null) {
                outcomeLabel = "no_frame"
                if (isAutoTrigger) {
                    restoreOverlayData(preservedOverlayData)
                }
                return
            }

            val validRec = when (outcome) {
                is OverlayValidationOutcome.Rejected -> {
                    outcomeLabel = if (isAutoTrigger) "auto_rejected" else "rejected"
                    if (isAutoTrigger) {
                        when (autoCoordinator.onRejectedRecognition(
                            boardDetected = outcome.boardDetected,
                            nowMs = SystemClock.elapsedRealtime()
                        )) {
                            AutoRejectionAction.KEEP_EXISTING -> {
                                restoreOverlayData(preservedOverlayData)
                            }
                            AutoRejectionAction.CLEAR_ARROWS_KEEP_HISTORY,
                            AutoRejectionAction.CLEAR_ARROWS_AND_RESET -> {
                                clearArrows(prepareFrame = preservedOverlayData != null)
                            }
                        }
                    } else {
                        showShortToast(outcome.message)
                    }
                    return
                }
                is OverlayValidationOutcome.Valid -> outcome.recognition
            }

            if (isAutoTrigger) {
                when (autoCoordinator.onValidRecognition(
                    recognition = validRec,
                    turnMode = settings.turnMode,
                    nowMs = SystemClock.elapsedRealtime()
                )) {
                    AutoOverlayAction.KeepExisting -> {
                        outcomeLabel = "auto_unchanged"
                        restoreOverlayData(preservedOverlayData)
                        return
                    }
                    AutoOverlayAction.IgnoreGlitch -> {
                        outcomeLabel = "auto_glitch"
                        restoreOverlayData(preservedOverlayData)
                        return
                    }
                    is AutoOverlayAction.WaitForOpponent -> {
                        outcomeLabel = "auto_wait_opponent"
                        lastDetectedOrientation = validRec.orientation
                        lastResolvedSide = validRec.fen.sideToMove
                        clearArrows(prepareFrame = preservedOverlayData != null)
                        return
                    }
                    is AutoOverlayAction.Analyze -> Unit
                }
            }

            lastDetectedOrientation = validRec.orientation
            lastResolvedSide = validRec.fen.sideToMove
            syncUiState()

            val engineInitStartMs = SystemClock.elapsedRealtime()
            val engineReady = ensureEngineReady(
                threads = settings.engineThreads,
                showErrorToast = !isAutoTrigger
            )
            timing.addEngineInitMs(SystemClock.elapsedRealtime() - engineInitStartMs)
            if (!engineReady) {
                outcomeLabel = "engine_not_ready"
                if (isAutoTrigger) {
                    markOverlayUiChanged(prepareFrame = false)
                }
                return
            }

            val (screenW, screenH) = currentScreenSize()
            val opponentInCheck = ChessAttackDetector.isKingInCheck(
                squares = validRec.squares,
                kingSide = ChessAttackDetector.opponent(validRec.fen.sideToMove)
            )
            val progressGate = ProgressiveArrowGate(
                minDepth = OVERLAY_PROGRESSIVE_MIN_DEPTH,
                requiredCandidates = if (opponentInCheck) {
                    1
                } else {
                    MoveArrowsOverlayView.MAX_VISIBLE_CANDIDATES
                }
            )
            var finalApplied = false

            val engineSearchStartMs = SystemClock.elapsedRealtime()
            val analysisResult = runtime.chessEngine.analyzeForPlayerSide(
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
                    clearArrows(prepareFrame = preservedOverlayData != null)
                    autoCoordinator.markAnalysisDisplayed(validRec)
                    if (!isAutoTrigger) {
                        showShortToast("Tidak ada langkah legal pada posisi ini.")
                    }
                    return@onSuccess
                }

                renderOverlayCandidates(
                    candidates = candidates,
                    recognition = validRec,
                    screenWidth = screenW,
                    screenHeight = screenH
                )
                autoCoordinator.markAnalysisDisplayed(validRec)
                outcomeLabel = if (isAutoTrigger) "auto_success" else "success"
                val snapshot = timing.finish(outcomeLabel)
                finishedTiming = snapshot
                if (settings.saveDebugFrames) {
                    showShortToast(snapshot.formatDebugToast())
                } else if (!isAutoTrigger) {
                    showShortToast(
                        OverlayTurnResolver.formatTurnLabel(validRec.fen.sideToMove, settings.turnMode)
                    )
                }
            }.onFailure { err ->
                finalApplied = true
                outcomeLabel = "engine_error"
                if (isAutoTrigger) {
                    clearArrows(prepareFrame = false)
                } else {
                    showShortToast(err.message ?: "Analisis Stockfish gagal.")
                }
            }
        } catch (ce: CancellationException) {
            outcomeLabel = "cancelled"
            throw ce
        } catch (t: Throwable) {
            outcomeLabel = "error"
            if (isAutoTrigger) {
                markOverlayUiChanged(prepareFrame = false)
            } else {
                showShortToast(t.message ?: "Gagal menganalisis papan.")
            }
        } finally {
            val snapshot = finishedTiming ?: timing.finish(outcomeLabel)
            Log.d(OverlayTimingTracker.LOG_TAG, snapshot.formatLogMessage())
            if (runId == activeAnalysisRunId) {
                isRecognizing = false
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
        markOverlayUiChanged(prepareFrame = true)
        syncUiState()
    }

    private fun restoreOverlayData(data: MoveOverlayData?) {
        if (data == null) {
            clearArrows(prepareFrame = false)
            return
        }
        currentOverlayData = data
        arrowsView?.setOverlayData(data)
        arrowsView?.visibility = View.VISIBLE
        markOverlayUiChanged(prepareFrame = true)
        syncUiState()
    }

    private suspend fun acquireCleanFrame(
        discardCached: Boolean,
        timing: OverlayTimingTracker
    ): CapturedFrame? {
        val frameStartMs = SystemClock.elapsedRealtime()
        val capture = runtime.captureController
        val frame = OverlayCaptureVisibilityHelper.withOverlaysHiddenForCapture(visibilityTarget) {
            capture.prepareFreshFrame(discardCached = discardCached)

            // Wait 2 display frames so bubble, menu, backdrop, and arrows are hidden in SurfaceFlinger.
            awaitDisplayFrames(FRAMES_BEFORE_CAPTURE)
            delay(CAPTURE_SETTLE_MS)

            var acquired = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
            if (acquired == null) {
                withTimeoutOrNull(FRESH_FRAME_WAIT_MS) {
                    capture.frameNotifications.first()
                }
                acquired = capture.acquireLatestFrame(maxAgeMs = OVERLAY_MAX_FRAME_AGE_MS)
            }
            acquired
        }
        timing.addFrameWaitMs(SystemClock.elapsedRealtime() - frameStartMs)
        return frame
    }

    private suspend fun captureAndRecognizeOnce(
        settings: AppSettings,
        discardCached: Boolean,
        isFinalAttempt: Boolean,
        isAutoTrigger: Boolean,
        cachedGeometry: CachedBoardGeometry?,
        timing: OverlayTimingTracker
    ): OverlayValidationOutcome? {
        val capture = runtime.captureController
        val frame = acquireCleanFrame(discardCached = discardCached, timing = timing)

        if (capture.state() != CaptureState.ACTIVE) {
            frame?.bitmap?.let { if (!it.isRecycled) it.recycle() }
            if (!isAutoTrigger) {
                requestCaptureReconsent(capture.permissionState.value, capture.state())
            }
            return null
        }

        if (frame == null) {
            if (!isAutoTrigger) {
                showShortToast("Frame layar belum tersedia. Coba tap ulang.")
            }
            return null
        }

        val modelErr = runtime.modelError.value
        if (modelErr != null) {
            frame.bitmap.let { if (!it.isRecycled) it.recycle() }
            if (!isAutoTrigger) {
                showShortToast("Model pengenalan papan error: $modelErr")
            }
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
                    val rawRecognition = runtime.recognizer.recognizeWithHint(
                        bitmap = bitmap,
                        cachedGeometry = cachedGeometry,
                        sideToMove = initialSide,
                        confidenceThreshold = settings.confidenceThreshold,
                        orientationMode = settings.orientationMode
                    )
                    val recognition = rawRecognition?.let {
                        OverlayTurnResolver.applyTurn(it, settings.turnMode)
                    }
                    val recognizedGeometry = recognition?.let {
                        CachedBoardGeometry(
                            corners = it.corners,
                            frameWidth = it.frameWidth,
                            frameHeight = it.frameHeight
                        )
                    }
                    lastCleanBoardFingerprint = BoardVisualFingerprint.extractFromBitmapScaled(
                        bitmap = bitmap,
                        cachedGeometry = recognizedGeometry
                    )
                    val outcome = OverlayAnalysisValidator.validate(recognition)
                    timing.addOnnxMs(
                        durationMs = SystemClock.elapsedRealtime() - onnxStartMs,
                        mutexWaitDurationMs = mutexWaitMs
                    )
                    onnxRecorded = true
                    if (settings.saveDebugFrames &&
                        outcome is OverlayValidationOutcome.Rejected &&
                        (!outcome.retryable || isFinalAttempt) &&
                        (!isAutoTrigger || outcome.boardDetected)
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

    private suspend fun ensureEngineReady(
        threads: Int,
        showErrorToast: Boolean
    ): Boolean {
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
                if (showErrorToast) {
                    showShortToast("Engine Stockfish masih disiapkan, coba lagi sebentar.")
                }
                return false
            }
            EngineStatus.OFFLINE,
            EngineStatus.ERROR -> {
                val init = engine.initialize(threads = threads, multiPv = ChessEngine.OVERLAY_MULTI_PV)
                if (init.isSuccess && engine.status.value == EngineStatus.READY) {
                    return true
                }
                if (showErrorToast) {
                    val errMsg = engine.lastError.value ?: init.exceptionOrNull()?.message
                    showShortToast(
                        if (errMsg.isNullOrBlank()) {
                            "Engine Stockfish belum siap."
                        } else {
                            "Engine Stockfish belum siap: $errMsg"
                        }
                    )
                }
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
            onToggleAutoMode = {
                toggleAutoMode()
                dismissQuickMenu()
            },
            onFlipOrientation = {
                flipOrientation()
                dismissQuickMenu()
            },
            onSelectTurnMode = { mode ->
                selectTurnMode(mode)
                dismissQuickMenu()
            },
            onClearArrows = {
                cancelActiveAnalysis()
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
            autoModeEnabled = currentSettings.autoAnalysisEnabled,
            orientationMode = currentSettings.orientationMode,
            effectiveOrientation = resolveEffectiveOrientation(),
            turnMode = currentSettings.turnMode,
            arrowsVisible = arrowsView?.visibility == View.VISIBLE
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
        val wasVisible = quickMenuView != null || menuBackdropView != null
        quickMenuView?.let { menu ->
            runCatching { windowManager.removeViewImmediate(menu) }
        }
        quickMenuView = null

        menuBackdropView?.let { backdrop ->
            runCatching { windowManager.removeViewImmediate(backdrop) }
        }
        menuBackdropView = null

        if (wasVisible) {
            markOverlayUiChanged()
        }
    }

    private fun toggleAutoMode() {
        val nextEnabled = !settingsRepository.settings.value.autoAnalysisEnabled
        settingsRepository.update { it.copy(autoAnalysisEnabled = nextEnabled) }
        if (nextEnabled) {
            autoCoordinator.reset()
            requestAutoRescan()
            showShortToast("Mode Otomatis: Aktif")
        } else {
            autoCoordinator.onManualTapStarted()
            showShortToast("Mode Otomatis: Nonaktif (Tap bubble untuk analisis)")
        }
        syncAutoMonitorState()
        syncUiState()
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
        cancelActiveAnalysis()
        autoCoordinator.reset()
        clearArrows()
        val label = if (nextOrientation == BoardOrientation.BLACK_BOTTOM) {
            "Hitam di bawah"
        } else {
            "Putih di bawah"
        }
        if (settingsRepository.settings.value.autoAnalysisEnabled) {
            requestAutoRescan()
            showShortToast("Orientasi: $label")
        } else {
            showShortToast("Orientasi: $label. Tap bubble untuk analisis.")
        }
    }

    private fun selectTurnMode(mode: TurnMode) {
        settingsRepository.update { it.copy(turnMode = mode) }
        lastResolvedSide = mode.resolveSide(resolveEffectiveOrientation())
        cancelActiveAnalysis()
        autoCoordinator.reset()
        clearArrows()
        if (settingsRepository.settings.value.autoAnalysisEnabled) {
            requestAutoRescan()
        }
        val msg = when (mode) {
            TurnMode.AUTO -> "Giliran: Otomatis (ikuti sisi bawah papan)"
            TurnMode.WHITE -> "Giliran: Putih"
            TurnMode.BLACK -> "Giliran: Hitam"
        }
        showShortToast(msg)
    }

    private fun clearArrows(prepareFrame: Boolean = true) {
        val wasVisible = arrowsView?.visibility == View.VISIBLE || currentOverlayData != null
        currentOverlayData = null
        arrowsView?.clear()
        arrowsView?.visibility = View.INVISIBLE
        markOverlayUiChanged(prepareFrame = prepareFrame && wasVisible)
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
            mode = currentSettings.turnMode,
            autoMode = currentSettings.autoAnalysisEnabled,
            waitingOpponent = currentSettings.autoAnalysisEnabled && autoCoordinator.isWaitingForOpponent
        )
        quickMenuView?.updateState(
            autoModeEnabled = currentSettings.autoAnalysisEnabled,
            orientationMode = currentSettings.orientationMode,
            effectiveOrientation = resolveEffectiveOrientation(),
            turnMode = currentSettings.turnMode,
            arrowsVisible = arrowsShown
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
        autoMonitorJob?.cancel()
        autoMonitorJob = null
        prewarmJob?.cancel()
        analysisJob?.cancel()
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
        private const val FRAMES_BEFORE_CAPTURE = 2
        private const val CAPTURE_SETTLE_MS = 25L
        private const val FRESH_FRAME_WAIT_MS = 650L
        private const val BASELINE_FRAME_WAIT_MS = 240L
        private const val BASELINE_SETTLE_MS = 80L
        private const val INITIAL_AUTO_SCAN_DELAY_MS = 120L
        private const val AUTO_STABILITY_DELAY_MS = 130L
        private const val MAX_VISUAL_SETTLE_STEPS = 6
        private const val MIN_WATCH_POLL_MS = 150L
        private const val MAX_WATCH_POLL_MS = 350L
        private const val MIN_AUTO_SCAN_COOLDOWN_MS = 150L
        private const val MAX_AUTO_SCAN_COOLDOWN_MS = 400L
        private const val AUTO_PAUSE_POLL_MS = 160L
        private const val AUTO_BUSY_POLL_MS = 60L
        private const val AUTO_ERROR_BACKOFF_MS = 1_000L
        private const val OVERLAY_MAX_FRAME_AGE_MS = 10_000L
        private const val ENGINE_WAIT_TIMEOUT_MS = 3_000L
        private const val OVERLAY_PROGRESSIVE_MIN_DEPTH = 6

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
