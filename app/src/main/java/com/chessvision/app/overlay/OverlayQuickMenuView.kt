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
import com.chessvision.app.core.BoardLockMode
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.OrientationMode
import com.chessvision.app.core.TurnMode
import kotlin.math.roundToInt

/**
 * Compact popup menu shown when the user long-presses the floating bubble.
 * Provides orientation flip, 3-way turn selection (Otomatis / Putih / Hitam), clear arrows, and close.
 */
class OverlayQuickMenuView(
    context: Context,
    private val onFlipOrientation: () -> Unit,
    private val onSelectTurnMode: (TurnMode) -> Unit,
    private val onCalibrateBoard: () -> Unit = {},
    private val onClearBoardLock: () -> Unit = {},
    private val onClearArrows: () -> Unit,
    private val onCloseOverlay: () -> Unit
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private val orientationButton: TextView
    private val turnButtons: Map<TurnMode, TextView>
    private val calibrateBoardButton: TextView
    private val clearBoardLockDivider: View
    private val clearBoardLockButton: TextView
    private val clearArrowsDivider: View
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

        val turnLabelView = TextView(context).apply {
            text = "Giliran jalan"
            setTextColor(Color.rgb(139, 148, 158))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(8), dp(6), dp(8), dp(4))
        }
        val turnRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(dp(4), 0, dp(4), dp(6))
        }
        val createdTurnButtons = LinkedHashMap<TurnMode, TextView>()
        TurnMode.entries.forEachIndexed { index, mode ->
            val chip = TextView(context).apply {
                text = mode.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(6), dp(10), dp(6))
                isClickable = true
                isFocusable = true
                setOnClickListener { onSelectTurnMode(mode) }
                layoutParams = LayoutParams(
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT
                ).apply {
                    if (index > 0) marginStart = dp(6)
                }
            }
            createdTurnButtons[mode] = chip
            turnRow.addView(chip)
        }
        turnButtons = createdTurnButtons

        calibrateBoardButton = createMenuItem("Atur area papan") { onCalibrateBoard() }
        clearBoardLockDivider = createDivider()
        clearBoardLockButton = createMenuItem("Lepas kunci") { onClearBoardLock() }
        clearArrowsDivider = createDivider()
        clearArrowsButton = createMenuItem("Hapus Panah") { onClearArrows() }
        val closeButton = createMenuItem("Tutup Overlay", Color.rgb(248, 113, 113)) {
            onCloseOverlay()
        }

        addView(orientationButton)
        addView(createDivider())
        addView(turnLabelView)
        addView(turnRow)
        addView(createDivider())
        addView(calibrateBoardButton)
        addView(clearBoardLockDivider)
        addView(clearBoardLockButton)
        addView(clearArrowsDivider)
        addView(clearArrowsButton)
        addView(createDivider())
        addView(closeButton)
    }

    fun updateState(
        orientationMode: OrientationMode,
        effectiveOrientation: BoardOrientation,
        turnMode: TurnMode,
        arrowsVisible: Boolean,
        boardLockMode: BoardLockMode = BoardLockMode.NONE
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

        turnButtons.forEach { (mode, chip) ->
            val selected = mode == turnMode
            chip.background = GradientDrawable().apply {
                setColor(
                    if (selected) Color.rgb(37, 99, 235) else Color.rgb(31, 38, 48)
                )
                cornerRadius = dp(8).toFloat()
                setStroke(
                    dp(1),
                    if (selected) Color.rgb(96, 165, 250) else Color.rgb(43, 50, 61)
                )
            }
            chip.setTextColor(
                if (selected) Color.WHITE else Color.rgb(180, 189, 200)
            )
            chip.setTypeface(Typeface.DEFAULT, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }

        val hasLock = boardLockMode != BoardLockMode.NONE
        clearBoardLockButton.visibility = if (hasLock) View.VISIBLE else View.GONE
        clearBoardLockDivider.visibility = if (hasLock) View.VISIBLE else View.GONE

        clearArrowsButton.visibility = if (arrowsVisible) View.VISIBLE else View.GONE
        clearArrowsDivider.visibility = if (arrowsVisible) View.VISIBLE else View.GONE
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
            minWidth = dp(200)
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
