package com.chessvision.app.overlay

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.ParsedUciMove
import com.chessvision.app.recognition.BoardCorners

/**
 * Shared visual constants between the floating arrow overlay renderer and the
 * MediaProjection alpha-unblender so both use the exact same geometry, color, and opacity.
 */
object OverlayVisualStyle {
    const val ARROW_RED = 34
    const val ARROW_GREEN = 197
    const val ARROW_BLUE = 94
    const val ARROW_ALPHA_INT = 140 // ~0.55 alpha — vivid over light/dark squares & cleanly invertible
    val ARROW_ARGB: Int = (ARROW_ALPHA_INT shl 24) or (ARROW_RED shl 16) or (ARROW_GREEN shl 8) or ARROW_BLUE

    const val SHAFT_HALF_WIDTH_RATIO = 0.115f
    const val HEAD_HALF_WIDTH_RATIO = 0.275f
    const val HEAD_LENGTH_RATIO = 0.42f
    const val START_OFFSET_RATIO = 0.12f
    const val TIP_INSET_RATIO = 0.08f
}

/**
 * Arrow geometry and metadata to draw over a detected on-screen chessboard.
 */
data class OverlayArrowSpec(
    val corners: BoardCorners,
    val frameWidth: Int,
    val frameHeight: Int,
    val orientation: BoardOrientation,
    val move: ParsedUciMove
)

/**
 * Snapshot of the arrow currently visible on screen, paired with the monotonic timestamp
 * when the view drew it so the frame pipeline can unblend it cleanly from captured screenshots.
 */
data class DrawnArrowSnapshot(
    val spec: OverlayArrowSpec,
    val drawnAtElapsedMs: Long
)

/**
 * Desired state of the floating overlay system (both board arrow and compact control pill).
 */
data class OverlayRenderState(
    val visible: Boolean = false,
    val arrow: OverlayArrowSpec? = null,
    val playerSide: FenPosition.Side = FenPosition.Side.WHITE,
    val moveLabel: String? = null,
    val evalLabel: String? = null,
    val isAnalyzing: Boolean = false
)

/**
 * Contract managing the system-wide floating overlay windows.
 */
interface OverlayController : AutoCloseable {
    fun hasOverlayPermission(): Boolean
    fun update(state: OverlayRenderState)
    fun activeDrawnArrow(): DrawnArrowSnapshot?
    fun hide()
}
