package com.chessvision.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-screen touchable overlay window for manually calibrating the chessboard region.
 * Keeps the underlying chess app fully visible inside a 1:1 draggable/resizable square,
 * lightly dims the outer area, and offers Simpan and Batal controls.
 */
class BoardCalibrationOverlayView(
    context: Context,
    initialBox: ScreenRect?,
    private val onSave: (rect: ScreenRect, windowOffsetX: Int, windowOffsetY: Int) -> Unit,
    private val onCancel: (reason: String) -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val canvasView: CalibrationCanvasView
    private var attachedAtMs: Long = SystemClock.elapsedRealtime()
    private var sawBackDownOnWindow: Boolean = false

    init {
        isFocusableInTouchMode = true
        canvasView = CalibrationCanvasView(context, initialBox)
        addView(
            canvasView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        val hintView = TextView(context).apply {
            text = "Geser kotak & tarik sudut agar pas dengan papan 8×8"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.argb(215, 15, 23, 42))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.rgb(56, 189, 248))
            }
        }
        addView(
            hintView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(44)
            }
        )

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.argb(228, 15, 23, 42))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.rgb(51, 65, 85))
            }
            elevation = dp(8).toFloat()
        }

        val cancelButton = TextView(context).apply {
            text = "Batal"
            setTextColor(Color.rgb(226, 232, 240))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(22), dp(10), dp(22), dp(10))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                setColor(Color.rgb(30, 41, 59))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.rgb(71, 85, 105))
            }
            setOnClickListener { onCancel(OverlayDismissPolicy.REASON_CANCEL_BUTTON) }
        }

        val saveButton = TextView(context).apply {
            text = "Simpan"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(26), dp(10), dp(26), dp(10))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                setColor(Color.rgb(37, 99, 235))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.rgb(96, 165, 250))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(12)
            }
            setOnClickListener {
                val loc = IntArray(2)
                canvasView.getLocationOnScreen(loc)
                onSave(canvasView.currentBoxRect(), loc[0], loc[1])
            }
        }

        actionsRow.addView(cancelButton)
        actionsRow.addView(saveButton)

        addView(
            actionsRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(48)
            }
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attachedAtMs = SystemClock.elapsedRealtime()
        sawBackDownOnWindow = false
        requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            val nowMs = SystemClock.elapsedRealtime()
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0 &&
                        OverlayDismissPolicy.shouldRecordBackKeyDown(attachedAtMs, nowMs)
                    ) {
                        sawBackDownOnWindow = true
                    }
                    return true
                }
                KeyEvent.ACTION_UP -> {
                    val shouldDismiss = OverlayDismissPolicy.shouldDismissOnBackKeyUp(
                        attachedAtMs = attachedAtMs,
                        nowMs = nowMs,
                        sawBackDownOnWindow = sawBackDownOnWindow,
                        isCanceled = event.isCanceled
                    )
                    sawBackDownOnWindow = false
                    if (shouldDismiss) {
                        onCancel(OverlayDismissPolicy.REASON_BACK_KEY)
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private class CalibrationCanvasView(
        context: Context,
        private val initialBox: ScreenRect?
    ) : View(context) {

        private val density = resources.displayMetrics.density
        private val handleHitRadius = 32f * density
        private val handleVisualRadius = 9f * density
        private val cornerBracketLen = 20f * density

        private var boxRect: ScreenRect = initialBox ?: ScreenRect(0f, 0f, 0f, 0f)
        private var initializedFromLayout = false

        private var activeHandle: CalibrationHandle = CalibrationHandle.NONE
        private var downX = 0f
        private var downY = 0f
        private var startRect: ScreenRect = boxRect

        private val scrimPaint = Paint().apply {
            style = Paint.Style.FILL
            color = Color.argb(115, 0, 0, 0)
        }

        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
            color = Color.argb(135, 56, 189, 248)
        }

        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * density
            color = Color.rgb(56, 189, 248)
        }

        private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f * density
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }

        private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(37, 99, 235)
        }

        private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            color = Color.WHITE
        }

        private val drawRect = RectF()

        fun currentBoxRect(): ScreenRect = boxRect

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val minSide = computeMinSide(w, h)
            boxRect = if (!initializedFromLayout) {
                initializedFromLayout = true
                if (initialBox != null && initialBox.width > 0f && initialBox.height > 0f) {
                    BoardCalibrationGeometry.clampSquare(initialBox, w.toFloat(), h.toFloat(), minSide)
                } else {
                    BoardCalibrationGeometry.defaultSquareRect(w, h)
                }
            } else {
                BoardCalibrationGeometry.clampSquare(boxRect, w.toFloat(), h.toFloat(), minSide)
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f || boxRect.width <= 0f || boxRect.height <= 0f) return

            val l = boxRect.left
            val t = boxRect.top
            val r = boxRect.right
            val b = boxRect.bottom

            // Lightly darken only the 4 regions outside the square so the board remains clear.
            canvas.drawRect(0f, 0f, w, t, scrimPaint)
            canvas.drawRect(0f, b, w, h, scrimPaint)
            canvas.drawRect(0f, t, l, b, scrimPaint)
            canvas.drawRect(r, t, w, b, scrimPaint)

            // Draw 8x8 alignment grid inside the square.
            val stepX = (r - l) / 8f
            val stepY = (b - t) / 8f
            for (i in 1 until 8) {
                val gx = l + i * stepX
                val gy = t + i * stepY
                canvas.drawLine(gx, t, gx, b, gridPaint)
                canvas.drawLine(l, gy, r, gy, gridPaint)
            }

            // Outer square border.
            drawRect.set(l, t, r, b)
            canvas.drawRect(drawRect, borderPaint)

            // Corner L-brackets and circular resize handles.
            drawCornerBracket(canvas, l, t, 1f, 1f)
            drawCornerBracket(canvas, r, t, -1f, 1f)
            drawCornerBracket(canvas, l, b, 1f, -1f)
            drawCornerBracket(canvas, r, b, -1f, -1f)

            drawCornerDot(canvas, l, t)
            drawCornerDot(canvas, r, t)
            drawCornerDot(canvas, l, b)
            drawCornerDot(canvas, r, b)
        }

        private fun drawCornerBracket(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            dirX: Float,
            dirY: Float
        ) {
            canvas.drawLine(cx, cy, cx + dirX * cornerBracketLen, cy, bracketPaint)
            canvas.drawLine(cx, cy, cx, cy + dirY * cornerBracketLen, bracketPaint)
        }

        private fun drawCornerDot(canvas: Canvas, cx: Float, cy: Float) {
            canvas.drawCircle(cx, cy, handleVisualRadius, handleFillPaint)
            canvas.drawCircle(cx, cy, handleVisualRadius, handleStrokePaint)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeHandle = BoardCalibrationGeometry.hitTest(
                        x = event.x,
                        y = event.y,
                        rect = boxRect,
                        handleRadius = handleHitRadius
                    )
                    downX = event.x
                    downY = event.y
                    startRect = boxRect
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    when (activeHandle) {
                        CalibrationHandle.MOVE -> {
                            boxRect = BoardCalibrationGeometry.moveSquare(
                                startRect = startRect,
                                dx = event.x - downX,
                                dy = event.y - downY,
                                viewWidth = w,
                                viewHeight = h
                            )
                            invalidate()
                        }
                        CalibrationHandle.TOP_LEFT,
                        CalibrationHandle.TOP_RIGHT,
                        CalibrationHandle.BOTTOM_LEFT,
                        CalibrationHandle.BOTTOM_RIGHT -> {
                            boxRect = BoardCalibrationGeometry.resizeSquare(
                                startRect = startRect,
                                handle = activeHandle,
                                pointerX = event.x,
                                pointerY = event.y,
                                viewWidth = w,
                                viewHeight = h,
                                minSide = computeMinSide(width, height)
                            )
                            invalidate()
                        }
                        CalibrationHandle.NONE -> Unit
                    }
                    return true
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    if (activeHandle == CalibrationHandle.NONE) {
                        performClick()
                    }
                    activeHandle = CalibrationHandle.NONE
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun computeMinSide(w: Int, h: Int): Float {
            val minDim = min(w, h).toFloat()
            return max(120f * density, minDim * 0.25f).coerceAtMost(minDim)
        }
    }
}
