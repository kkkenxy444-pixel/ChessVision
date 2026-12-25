package com.chessvision.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.chessvision.app.core.FenPosition
import kotlin.math.abs

/**
 * Manages the Android `TYPE_APPLICATION_OVERLAY` windows:
 * 1. A full-screen non-touchable [BoardArrowOverlayView] rendering the live best-move arrow
 *    directly over external chess apps without intercepting touch input.
 * 2. A compact draggable status pill near the top edge showing playing side, best move, eval,
 *    and quick side-toggle / dismiss controls.
 */
class FloatingOverlayManager(
    context: Context,
    private val onTogglePlayerSide: () -> Unit,
    private val onDismissOverlay: () -> Unit
) : OverlayController {

    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var arrowView: BoardArrowOverlayView? = null
    private var pillContainer: LinearLayout? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var sideChipView: TextView? = null
    private var moveTextView: TextView? = null
    private var evalTextView: TextView? = null

    @Volatile
    private var isAttached: Boolean = false

    @Volatile
    private var closed: Boolean = false

    @Volatile
    private var latestState: OverlayRenderState = OverlayRenderState()

    override fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(appContext)

    override fun update(state: OverlayRenderState) {
        if (closed) return
        latestState = state
        runOnMain {
            if (closed) return@runOnMain
            if (!state.visible || !hasOverlayPermission()) {
                detachLocked()
                return@runOnMain
            }
            ensureAttachedLocked()
            if (!isAttached) return@runOnMain
            arrowView?.setArrowSpec(state.arrow)
            bindPillStateLocked(state)
        }
    }

    override fun activeDrawnArrow(): DrawnArrowSnapshot? {
        if (!isAttached || !latestState.visible) return null
        return arrowView?.activeDrawnSnapshot()
    }

    override fun hide() {
        latestState = latestState.copy(visible = false, arrow = null)
        runOnMain { detachLocked() }
    }

    override fun close() {
        closed = true
        latestState = OverlayRenderState()
        runOnMain { detachLocked() }
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    private fun ensureAttachedLocked() {
        if (isAttached) return
        if (!hasOverlayPermission()) return

        try {
            val arrow = BoardArrowOverlayView(appContext)
            val arrowParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            val (pill, params) = buildPillView()
            windowManager.addView(arrow, arrowParams)
            windowManager.addView(pill, params)

            arrowView = arrow
            pillContainer = pill
            pillParams = params
            isAttached = true
        } catch (_: Throwable) {
            detachLocked()
        }
    }

    private fun detachLocked() {
        val arrow = arrowView
        val pill = pillContainer
        arrowView = null
        pillContainer = null
        pillParams = null
        sideChipView = null
        moveTextView = null
        evalTextView = null
        isAttached = false

        arrow?.setArrowSpec(null)
        if (arrow != null) {
            runCatching { windowManager.removeViewImmediate(arrow) }
        }
        if (pill != null) {
            runCatching { windowManager.removeViewImmediate(pill) }
        }
    }

    private fun bindPillStateLocked(state: OverlayRenderState) {
        val isWhite = state.playerSide == FenPosition.Side.WHITE
        sideChipView?.apply {
            text = if (isWhite) "W" else "B"
            setTextColor(if (isWhite) Color.parseColor("#0B0F17") else Color.parseColor("#F8FAFC"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isWhite) Color.parseColor("#F8FAFC") else Color.parseColor("#1E293B"))
                setStroke(dp(1), Color.parseColor("#64748B"))
            }
        }

        val moveDisplay = when {
            !state.moveLabel.isNullOrBlank() -> state.moveLabel
            state.isAnalyzing -> "..."
            else -> "Watching"
        }
        moveTextView?.text = moveDisplay
        moveTextView?.setTextColor(
            if (state.arrow != null) Color.parseColor("#4ADE80") else Color.parseColor("#CBD5E1")
        )

        val evalText = state.evalLabel
        evalTextView?.apply {
            if (!evalText.isNullOrBlank()) {
                visibility = View.VISIBLE
                text = evalText
            } else {
                visibility = View.GONE
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildPillView(): Pair<LinearLayout, WindowManager.LayoutParams> {
        val container = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#D90F172A"))
                setStroke(dp(1), Color.parseColor("#475569"))
            }
        }

        val sideChip = TextView(appContext).apply {
            text = "W"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { onTogglePlayerSide() }
        }

        val moveText = TextView(appContext).apply {
            text = "Watching"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#4ADE80"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
        }

        val evalText = TextView(appContext).apply {
            visibility = View.GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(Typeface.MONOSPACE, Typeface.NORMAL)
            setTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
        }

        val closeBtn = TextView(appContext).apply {
            text = "✕"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(6), dp(2), dp(4), dp(2))
            setOnClickListener { onDismissOverlay() }
        }

        container.addView(sideChip)
        container.addView(moveText)
        container.addView(evalText)
        container.addView(closeBtn)

        sideChipView = sideChip
        moveTextView = moveText
        evalTextView = evalText

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(44)
        }

        // Allow dragging the compact status pill anywhere out of the way.
        var initialX = 0
        var initialY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var dragging = false
        val touchSlop = dp(6)

        container.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        params.x = initialX + dx
                        params.y = initialY + dy
                        runCatching { windowManager.updateViewLayout(container, params) }
                    }
                    true
                }
                else -> false
            }
        }

        return container to params
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            appContext.resources.displayMetrics
        ).toInt()
}
