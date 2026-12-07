package com.chessvision.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.chessvision.app.core.BoardLockMode
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.TurnMode
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Compact draggable floating bubble displayed over other apps.
 * - Tap: triggers board analysis
 * - Long-press: opens the quick overlay menu
 * - Drag: repositions the bubble on screen
 */
class FloatingBubbleView(
    context: Context,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit,
    private val onDragStart: () -> Unit,
    private val onDragBy: (dx: Int, dy: Int) -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private val widthPx = (BUBBLE_WIDTH_DP * density).roundToInt()
    private val heightPx = (BUBBLE_HEIGHT_DP * density).roundToInt()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var isAnalyzing: Boolean = false
    private var hasArrowsVisible: Boolean = false
    private var sideToMove: FenPosition.Side = FenPosition.Side.WHITE
    private var turnMode: TurnMode = TurnMode.AUTO
    private var boardLockMode: BoardLockMode = BoardLockMode.NONE

    private var downRawX = 0f
    private var downRawY = 0f
    private var isDragging = false
    private var longPressFired = false

    private val longPressRunnable = Runnable {
        if (!isDragging) {
            longPressFired = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLongPress()
        }
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(95, 0, 0, 0)
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(238, 17, 24, 39)
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        color = COLOR_READY_GREEN
    }

    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 24f * density
        typeface = Typeface.DEFAULT_BOLD
    }

    private val turnFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val turnBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }

    private val labelFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(235, 15, 23, 42)
    }

    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = Color.rgb(51, 65, 85)
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(240, 246, 252)
        textAlign = Paint.Align.CENTER
        textSize = 9.5f * density
        typeface = Typeface.DEFAULT_BOLD
    }

    private val labelRect = RectF()

    private val lockBadgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val lockBadgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = Color.rgb(15, 23, 42)
    }

    private val lockIconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val lockIconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.WHITE
    }

    private val lockShackleRect = RectF()
    private val lockBodyRect = RectF()

    init {
        contentDescription = "ChessVision floating analyzer"
        isClickable = true
        isFocusable = false
    }

    fun updateState(
        analyzing: Boolean,
        arrowsVisible: Boolean,
        turn: FenPosition.Side,
        mode: TurnMode,
        lockMode: BoardLockMode = BoardLockMode.NONE
    ) {
        isAnalyzing = analyzing
        hasArrowsVisible = arrowsVisible
        sideToMove = turn
        turnMode = mode
        boardLockMode = lockMode
        ringPaint.color = when {
            isAnalyzing -> COLOR_ANALYZING_AMBER
            hasArrowsVisible -> COLOR_ACTIVE_BLUE
            else -> COLOR_READY_GREEN
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(widthPx, heightPx)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val radius = 22f * density
        val cy = radius + 4f * density

        canvas.drawCircle(cx, cy + 1.5f * density, radius + 1f * density, shadowPaint)
        canvas.drawCircle(cx, cy, radius, fillPaint)
        canvas.drawCircle(cx, cy, radius - ringPaint.strokeWidth * 0.5f, ringPaint)

        val fm = glyphPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(if (isAnalyzing) "…" else KNIGHT_GLYPH, cx, baseline, glyphPaint)

        // Small turn indicator dot on top-right rim of the bubble.
        val dotRadius = 5f * density
        val dotCx = cx + radius * 0.68f
        val dotCy = cy - radius * 0.68f
        if (sideToMove == FenPosition.Side.WHITE) {
            turnFillPaint.color = Color.WHITE
            turnBorderPaint.color = Color.rgb(15, 23, 42)
        } else {
            turnFillPaint.color = Color.rgb(15, 23, 42)
            turnBorderPaint.color = Color.WHITE
        }
        canvas.drawCircle(dotCx, dotCy, dotRadius, turnFillPaint)
        canvas.drawCircle(dotCx, dotCy, dotRadius, turnBorderPaint)

        // Small lock indicator badge on top-left rim when board lock is active.
        if (boardLockMode != BoardLockMode.NONE) {
            val lockR = 5.5f * density
            val lockCx = cx - radius * 0.68f
            val lockCy = cy - radius * 0.68f
            lockBadgeFillPaint.color = if (boardLockMode == BoardLockMode.MANUAL) {
                COLOR_LOCK_MANUAL_SKY
            } else {
                COLOR_LOCK_AUTO_EMERALD
            }
            canvas.drawCircle(lockCx, lockCy, lockR, lockBadgeFillPaint)
            canvas.drawCircle(lockCx, lockCy, lockR, lockBadgeBorderPaint)

            val shackleHalfW = 1.8f * density
            val shackleTop = lockCy - 3.0f * density
            val bodyTop = lockCy - 0.5f * density
            lockShackleRect.set(
                lockCx - shackleHalfW,
                shackleTop,
                lockCx + shackleHalfW,
                bodyTop + 1.8f * density
            )
            canvas.drawArc(lockShackleRect, 180f, 180f, false, lockIconStrokePaint)

            lockBodyRect.set(
                lockCx - 2.6f * density,
                bodyTop,
                lockCx + 2.6f * density,
                lockCy + 3.0f * density
            )
            canvas.drawRoundRect(lockBodyRect, 0.9f * density, 0.9f * density, lockIconFillPaint)
        }

        // Compact bottom label displaying active turn / mode.
        val pillText = when (turnMode) {
            TurnMode.AUTO -> if (hasArrowsVisible) {
                if (sideToMove == FenPosition.Side.WHITE) "Auto·Putih" else "Auto·Hitam"
            } else {
                "Auto"
            }
            TurnMode.WHITE -> "Putih"
            TurnMode.BLACK -> "Hitam"
        }
        val textW = labelTextPaint.measureText(pillText)
        val lfm = labelTextPaint.fontMetrics
        val pillHalfW = (textW * 0.5f + 6f * density).coerceAtMost(width * 0.5f - 2f * density)
        val pillHalfH = (lfm.descent - lfm.ascent) * 0.5f + 2.5f * density
        val pillCy = height - pillHalfH - 2f * density
        labelRect.set(cx - pillHalfW, pillCy - pillHalfH, cx + pillHalfW, pillCy + pillHalfH)
        canvas.drawRoundRect(labelRect, pillHalfH, pillHalfH, labelFillPaint)
        canvas.drawRoundRect(labelRect, pillHalfH, pillHalfH, labelBorderPaint)
        val textBaseline = pillCy - (lfm.ascent + lfm.descent) * 0.5f
        canvas.drawText(pillText, cx, textBaseline, labelTextPaint)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                isDragging = false
                longPressFired = false
                onDragStart()
                mainHandler.removeCallbacks(longPressRunnable)
                mainHandler.postDelayed(longPressRunnable, longPressTimeoutMs)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!isDragging && !longPressFired && hypot(dx, dy) > touchSlop) {
                    isDragging = true
                    mainHandler.removeCallbacks(longPressRunnable)
                }
                if (isDragging) {
                    onDragBy(dx.roundToInt(), dy.roundToInt())
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPressRunnable)
                if (!isDragging && !longPressFired) {
                    performClick()
                    onTap()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }

    companion object {
        const val BUBBLE_SIZE_DP = 56
        const val BUBBLE_WIDTH_DP = 68
        const val BUBBLE_HEIGHT_DP = 68
        private const val KNIGHT_GLYPH = "\u265E"
        private val COLOR_READY_GREEN = Color.rgb(74, 222, 128)
        private val COLOR_ACTIVE_BLUE = Color.rgb(59, 130, 246)
        private val COLOR_ANALYZING_AMBER = Color.rgb(245, 158, 11)
        private val COLOR_LOCK_MANUAL_SKY = Color.rgb(14, 165, 233)
        private val COLOR_LOCK_AUTO_EMERALD = Color.rgb(16, 185, 129)
    }
}
