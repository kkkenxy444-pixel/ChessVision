package com.chessvision.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.chessvision.app.core.BoardIgnoreRegion
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-screen touchable overlay window for manually calibrating the chessboard region and
 * marking up to 3 board-relative ignore regions (e.g., spectator eye badges).
 * Keeps the underlying chess app visible inside the calibration square, lightly dims the
 * outer area, and offers Simpan and Batal controls.
 */
class BoardCalibrationOverlayView(
    context: Context,
    initialBox: ScreenRect?,
    initialIgnoreRegions: List<BoardIgnoreRegion> = emptyList(),
    private val onSave: (
        rect: ScreenRect,
        ignoreRegions: List<BoardIgnoreRegion>,
        windowOffsetX: Int,
        windowOffsetY: Int
    ) -> Unit,
    private val onCancel: (reason: String) -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val canvasView: CalibrationCanvasView
    private val boardModeTab: TextView
    private val ignoreModeTab: TextView
    private val hintView: TextView
    private var activeMode: CalibrationMode = CalibrationMode.BOARD_AREA
    private val backKeyGuard = BackKeyDismissGuard().apply {
        onAttached(SystemClock.elapsedRealtime())
    }

    init {
        isFocusableInTouchMode = true
        canvasView = CalibrationCanvasView(
            context = context,
            initialBox = initialBox,
            initialIgnoreRegions = initialIgnoreRegions,
            onRegionsChanged = { updateHeaderState() }
        )
        addView(
            canvasView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        val topContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.argb(228, 15, 23, 42))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.rgb(51, 65, 85))
            }
            elevation = dp(6).toFloat()
        }

        boardModeTab = TextView(context).apply {
            text = "Atur area papan"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            isClickable = true
            isFocusable = true
            setOnClickListener { setMode(CalibrationMode.BOARD_AREA) }
        }

        ignoreModeTab = TextView(context).apply {
            text = "Tandai area abaikan"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
            }
            setOnClickListener { setMode(CalibrationMode.IGNORE_REGIONS) }
        }

        modeRow.addView(boardModeTab)
        modeRow.addView(ignoreModeTab)

        hintView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.argb(215, 15, 23, 42))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.rgb(56, 189, 248))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        topContainer.addView(modeRow)
        topContainer.addView(hintView)

        addView(
            topContainer,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(40)
                marginStart = dp(12)
                marginEnd = dp(12)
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
                onSave(
                    canvasView.currentBoxRect(),
                    canvasView.currentIgnoreRegions(),
                    loc[0],
                    loc[1]
                )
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

        updateHeaderState()
    }

    private fun setMode(mode: CalibrationMode) {
        if (activeMode == mode) return
        activeMode = mode
        canvasView.setMode(mode)
        updateHeaderState()
    }

    private fun updateHeaderState() {
        val boardSelected = activeMode == CalibrationMode.BOARD_AREA
        val count = canvasView.currentIgnoreRegions().size
        ignoreModeTab.text = if (count > 0) {
            "Tandai area abaikan ($count/${BoardIgnoreRegion.MAX_IGNORE_REGIONS})"
        } else {
            "Tandai area abaikan"
        }

        styleModeTab(boardModeTab, selected = boardSelected, activeColor = Color.rgb(37, 99, 235))
        styleModeTab(ignoreModeTab, selected = !boardSelected, activeColor = Color.rgb(220, 38, 38))

        hintView.text = if (boardSelected) {
            HINT_BOARD_AREA
        } else {
            HINT_IGNORE_REGIONS
        }
    }

    private fun styleModeTab(tab: TextView, selected: Boolean, activeColor: Int) {
        tab.background = GradientDrawable().apply {
            setColor(if (selected) activeColor else Color.TRANSPARENT)
            cornerRadius = dp(12).toFloat()
        }
        tab.setTextColor(if (selected) Color.WHITE else Color.rgb(180, 189, 200))
        tab.setTypeface(Typeface.DEFAULT, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        backKeyGuard.onAttached(SystemClock.elapsedRealtime())
        requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            val nowMs = SystemClock.elapsedRealtime()
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    backKeyGuard.onBackDown(nowMs = nowMs, repeatCount = event.repeatCount)
                    return true
                }
                KeyEvent.ACTION_UP -> {
                    if (backKeyGuard.onBackUp(nowMs = nowMs, isCanceled = event.isCanceled)) {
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
        private val initialBox: ScreenRect?,
        initialIgnoreRegions: List<BoardIgnoreRegion>,
        private val onRegionsChanged: () -> Unit
    ) : View(context) {

        private val density = resources.displayMetrics.density
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private val handleHitRadius = 32f * density
        private val ignoreTapPadPx = 10f * density
        private val handleVisualRadius = 9f * density
        private val cornerBracketLen = 20f * density

        private var mode: CalibrationMode = CalibrationMode.BOARD_AREA
        private var boxRect: ScreenRect = initialBox ?: ScreenRect(0f, 0f, 0f, 0f)
        private val ignoreRegions: MutableList<BoardIgnoreRegion> = initialIgnoreRegions
            .filter { it.isValid() }
            .take(BoardIgnoreRegion.MAX_IGNORE_REGIONS)
            .toMutableList()
        private var draftIgnoreRect: ScreenRect? = null
        private var initializedFromLayout = false

        private var activeHandle: CalibrationHandle = CalibrationHandle.NONE
        private var isDrawingIgnore: Boolean = false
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

        private val ignoreFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(95, 239, 68, 68)
        }

        private val ignoreBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            color = Color.rgb(248, 113, 113)
        }

        private val ignoreDraftFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(70, 250, 204, 21)
        }

        private val ignoreDraftBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            color = Color.rgb(250, 204, 21)
        }

        private val ignoreDeleteTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = 13f * density
            typeface = Typeface.DEFAULT_BOLD
        }

        private val drawRect = RectF()

        fun setMode(nextMode: CalibrationMode) {
            mode = nextMode
            activeHandle = CalibrationHandle.NONE
            isDrawingIgnore = false
            draftIgnoreRect = null
            invalidate()
        }

        fun currentBoxRect(): ScreenRect = boxRect

        fun currentIgnoreRegions(): List<BoardIgnoreRegion> = ignoreRegions.toList()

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

            // Draw saved ignore regions relative to the board square.
            for (region in ignoreRegions) {
                val sr = BoardCalibrationGeometry.boardRelativeRegionToScreenRect(region, boxRect)
                drawRect.set(sr.left, sr.top, sr.right, sr.bottom)
                canvas.drawRect(drawRect, ignoreFillPaint)
                canvas.drawRect(drawRect, ignoreBorderPaint)
                if (mode == CalibrationMode.IGNORE_REGIONS) {
                    val cx = drawRect.centerX()
                    val cy = drawRect.centerY()
                    val fm = ignoreDeleteTextPaint.fontMetrics
                    val baseline = cy - (fm.ascent + fm.descent) * 0.5f
                    canvas.drawText("×", cx, baseline, ignoreDeleteTextPaint)
                }
            }

            // Draw live drag preview when creating a new ignore region.
            draftIgnoreRect?.let { draft ->
                drawRect.set(
                    min(draft.left, draft.right),
                    min(draft.top, draft.bottom),
                    max(draft.left, draft.right),
                    max(draft.top, draft.bottom)
                )
                canvas.drawRect(drawRect, ignoreDraftFillPaint)
                canvas.drawRect(drawRect, ignoreDraftBorderPaint)
            }

            // Outer square border.
            drawRect.set(l, t, r, b)
            canvas.drawRect(drawRect, borderPaint)

            if (mode == CalibrationMode.BOARD_AREA) {
                drawCornerBracket(canvas, l, t, 1f, 1f)
                drawCornerBracket(canvas, r, t, -1f, 1f)
                drawCornerBracket(canvas, l, b, 1f, -1f)
                drawCornerBracket(canvas, r, b, -1f, -1f)

                drawCornerDot(canvas, l, t)
                drawCornerDot(canvas, r, t)
                drawCornerDot(canvas, l, b)
                drawCornerDot(canvas, r, b)
            }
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

            return when (mode) {
                CalibrationMode.BOARD_AREA -> handleBoardAreaTouch(event, w, h)
                CalibrationMode.IGNORE_REGIONS -> handleIgnoreRegionsTouch(event)
            }
        }

        private fun handleBoardAreaTouch(event: MotionEvent, w: Float, h: Float): Boolean {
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

        private fun handleIgnoreRegionsTouch(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    isDrawingIgnore = false
                    draftIgnoreRect = null
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isDrawingIgnore && hypot(event.x - downX, event.y - downY) > touchSlop) {
                        val startedInsideBoard = downX in boxRect.left..boxRect.right &&
                            downY in boxRect.top..boxRect.bottom
                        if (startedInsideBoard && ignoreRegions.size < BoardIgnoreRegion.MAX_IGNORE_REGIONS) {
                            isDrawingIgnore = true
                        }
                    }
                    if (isDrawingIgnore) {
                        val clampedStartX = downX.coerceIn(boxRect.left, boxRect.right)
                        val clampedStartY = downY.coerceIn(boxRect.top, boxRect.bottom)
                        val clampedEndX = event.x.coerceIn(boxRect.left, boxRect.right)
                        val clampedEndY = event.y.coerceIn(boxRect.top, boxRect.bottom)
                        draftIgnoreRect = ScreenRect(
                            left = clampedStartX,
                            top = clampedStartY,
                            right = clampedEndX,
                            bottom = clampedEndY
                        )
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val draft = draftIgnoreRect
                    if (isDrawingIgnore && draft != null) {
                        val region = BoardCalibrationGeometry.screenRectToBoardRelativeRegion(
                            dragRect = draft,
                            boardRect = boxRect
                        )
                        if (region != null && ignoreRegions.size < BoardIgnoreRegion.MAX_IGNORE_REGIONS) {
                            ignoreRegions.add(region)
                            onRegionsChanged()
                        }
                    } else {
                        performClick()
                        val hitIndex = BoardCalibrationGeometry.hitTestIgnoreRegion(
                            x = event.x,
                            y = event.y,
                            regions = ignoreRegions,
                            boardRect = boxRect,
                            padPx = ignoreTapPadPx
                        )
                        if (hitIndex >= 0) {
                            ignoreRegions.removeAt(hitIndex)
                            onRegionsChanged()
                        }
                    }
                    isDrawingIgnore = false
                    draftIgnoreRect = null
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    isDrawingIgnore = false
                    draftIgnoreRect = null
                    invalidate()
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

    companion object {
        const val HINT_BOARD_AREA = "Geser kotak & tarik sudut agar pas dengan papan 8×8"
        const val HINT_IGNORE_REGIONS = "Tandai ikon yang menutupi papan (mis. badge penonton)"
    }
}
