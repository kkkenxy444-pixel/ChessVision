package com.chessvision.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.OrientationMode
import kotlin.math.roundToInt

/**
 * Compact popup menu shown when the user long-presses the floating bubble.
 */
class OverlayQuickMenuView(
    context: Context,
    private val onFlipOrientation: () -> Unit,
    private val onToggleSideToMove: () -> Unit,
    private val onClearArrows: () -> Unit,
    private val onCloseOverlay: () -> Unit
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private val orientationButton: TextView
    private val turnButton: TextView
    private val clearArrowsButton: TextView

    init {
        orientation = VERTICAL
        val padH = dp(10)
        val padV = dp(8)
        setPadding(padH, padV, padH, padV)

        background = GradientDrawable().apply {
            setColor(Color.argb(245, 22, 27, 34))
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), Color.rgb(43, 50, 61))
        }
        elevation = dp(8).toFloat()

        val titleView = TextView(context).apply {
            text = "ChessVision"
            setTextColor(Color.rgb(139, 148, 158))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(8), dp(2), dp(8), dp(4))
        }
        addView(titleView)

        orientationButton = createMenuItem("") { onFlipOrientation() }
        turnButton = createMenuItem("") { onToggleSideToMove() }
        clearArrowsButton = createMenuItem("Hapus Panah") { onClearArrows() }
        val closeButton = createMenuItem("Tutup Overlay", Color.rgb(248, 113, 113)) {
            onCloseOverlay()
        }

        addView(orientationButton)
        addView(createDivider())
        addView(turnButton)
        addView(createDivider())
        addView(clearArrowsButton)
        addView(createDivider())
        addView(closeButton)
    }

    fun updateState(
        orientationMode: OrientationMode,
        effectiveOrientation: BoardOrientation,
        sideToMove: FenPosition.Side,
        arrowsVisible: Boolean
    ) {
        val orientLabel = when (orientationMode) {
            OrientationMode.AUTO -> if (effectiveOrientation == BoardOrientation.WHITE_BOTTOM) {
                "Auto (Putih)"
            } else {
                "Auto (Hitam)"
            }
            OrientationMode.MANUAL_WHITE -> "Putih di Bawah"
            OrientationMode.MANUAL_BLACK -> "Hitam di Bawah"
        }
        orientationButton.text = "Flip: $orientLabel"

        val turnLabel = if (sideToMove == FenPosition.Side.WHITE) "Putih" else "Hitam"
        turnButton.text = "Giliran: $turnLabel"

        clearArrowsButton.visibility = if (arrowsVisible) View.VISIBLE else View.GONE
    }

    private fun createMenuItem(
        label: String,
        textColor: Int = Color.rgb(240, 246, 252),
        onClick: () -> Unit
    ): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT
            gravity = Gravity.CENTER_VERTICAL
            minWidth = dp(164)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun createDivider(): View {
        return View(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = dp(1)
                bottomMargin = dp(1)
            }
            setBackgroundColor(Color.rgb(43, 50, 61))
        }
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()
}
