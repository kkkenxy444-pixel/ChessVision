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
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.chessvision.app.MainActivity
import com.chessvision.app.R
import com.chessvision.app.core.AppSettingsRepository
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.OrientationMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Foreground service managing the floating bubble, quick-action menu, and touch-transparent
 * full-screen move arrow overlay above other chess apps.
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var settingsRepository: AppSettingsRepository

    private var arrowsView: MoveArrowsOverlayView? = null
    private var arrowsParams: WindowManager.LayoutParams? = null

    private var bubbleView: FloatingBubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var menuBackdropView: View? = null
    private var quickMenuView: OverlayQuickMenuView? = null

    private var dragOriginX: Int = 0
    private var dragOriginY: Int = 0

    private var sideToMove: FenPosition.Side = FenPosition.Side.WHITE
    private var lastDetectedOrientation: BoardOrientation = BoardOrientation.WHITE_BOTTOM
    private var currentOverlayData: MoveOverlayData? = null
    private var displayListener: DisplayManager.DisplayListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        settingsRepository = AppSettingsRepository(applicationContext)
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
                    Toast.makeText(
                        this,
                        "Izin tampilkan di atas aplikasi lain belum aktif.",
                        Toast.LENGTH_SHORT
                    ).show()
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
        unregisterDisplayListener()
        detachAllOverlayWindows()
        _isRunning.value = false
        super.onDestroy()
    }

    private fun attachOverlayWindows(): Boolean {
        val (screenW, screenH) = currentScreenSize()
        val density = resources.displayMetrics.density

        val arrowView = MoveArrowsOverlayView(this).apply {
            visibility = View.GONE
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

        val bubbleSizePx = (FloatingBubbleView.BUBBLE_SIZE_DP * density).roundToInt()
        val marginPx = (16 * density).roundToInt()
        val initialPos = OverlayWindowBounds.clampBubblePosition(
            x = screenW - bubbleSizePx - marginPx,
            y = screenH / 3,
            bubbleWidth = bubbleSizePx,
            bubbleHeight = bubbleSizePx,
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
                val bw = if (targetView.width > 0) targetView.width else bubbleSizePx
                val bh = if (targetView.height > 0) targetView.height else bubbleSizePx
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
            arrowsParams = arrowLp
            bubbleView = bubble
            bubbleParams = bubbleLp
            syncUiState()
            true
        } catch (t: Throwable) {
            runCatching { windowManager.removeViewImmediate(bubble) }
            runCatching { windowManager.removeViewImmediate(arrowView) }
            arrowsView = null
            arrowsParams = null
            bubbleView = null
            bubbleParams = null
            Toast.makeText(
                this,
                t.message ?: "Gagal menampilkan floating overlay.",
                Toast.LENGTH_SHORT
            ).show()
            false
        }
    }

    private fun onBubbleTapped() {
        dismissQuickMenu()
        hideArrows()
        Toast.makeText(
            this,
            "Overlay aktif — ketuk akan menjalankan analisis di langkah berikutnya.",
            Toast.LENGTH_SHORT
        ).show()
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
            onToggleSideToMove = {
                toggleSideToMove()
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
        menu.updateState(
            orientationMode = settingsRepository.settings.value.orientationMode,
            effectiveOrientation = resolveEffectiveOrientation(),
            sideToMove = sideToMove,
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

        currentOverlayData?.let { existing ->
            val updated = existing.copy(orientation = nextOrientation)
            currentOverlayData = updated
            arrowsView?.setOverlayData(updated)
        }
        syncUiState()
    }

    private fun toggleSideToMove() {
        sideToMove = if (sideToMove == FenPosition.Side.WHITE) {
            FenPosition.Side.BLACK
        } else {
            FenPosition.Side.WHITE
        }
        syncUiState()
    }

    private fun hideArrows() {
        arrowsView?.visibility = View.GONE
        syncUiState()
    }

    private fun clearArrows() {
        currentOverlayData = null
        arrowsView?.clear()
        arrowsView?.visibility = View.GONE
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
        val arrowsShown = arrowsView?.visibility == View.VISIBLE && currentOverlayData != null
        bubbleView?.updateState(
            analyzing = false,
            arrowsVisible = arrowsShown,
            turn = sideToMove
        )
        quickMenuView?.updateState(
            orientationMode = settingsRepository.settings.value.orientationMode,
            effectiveOrientation = resolveEffectiveOrientation(),
            sideToMove = sideToMove,
            arrowsVisible = arrowsShown
        )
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
        arrowsParams = null
    }

    private fun stopOverlayAndSelf() {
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
