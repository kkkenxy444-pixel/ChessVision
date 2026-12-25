package com.chessvision.app.overlay

/**
 * Pixel position `(x, y)` for a WindowManager overlay view.
 */
data class WindowPosition(
    val x: Int,
    val y: Int
)

/**
 * Pure geometry helpers for clamping floating bubble coordinates and anchoring the quick menu
 * within screen bounds.
 */
object OverlayWindowBounds {

    fun clampBubblePosition(
        x: Int,
        y: Int,
        bubbleWidth: Int,
        bubbleHeight: Int,
        screenWidth: Int,
        screenHeight: Int
    ): WindowPosition {
        val maxX = (screenWidth - bubbleWidth).coerceAtLeast(0)
        val maxY = (screenHeight - bubbleHeight).coerceAtLeast(0)
        return WindowPosition(
            x = x.coerceIn(0, maxX),
            y = y.coerceIn(0, maxY)
        )
    }

    fun computeMenuPosition(
        bubbleX: Int,
        bubbleY: Int,
        bubbleWidth: Int,
        bubbleHeight: Int,
        menuWidth: Int,
        menuHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        marginPx: Int
    ): WindowPosition {
        val bubbleCenterX = bubbleX + bubbleWidth / 2
        val preferLeft = bubbleCenterX > screenWidth / 2
        val rawX = if (preferLeft) {
            bubbleX - menuWidth - marginPx
        } else {
            bubbleX + bubbleWidth + marginPx
        }
        val minX = marginPx.coerceAtMost((screenWidth - menuWidth).coerceAtLeast(0))
        val maxX = (screenWidth - menuWidth - marginPx).coerceAtLeast(minX)
        val minY = marginPx.coerceAtMost((screenHeight - menuHeight).coerceAtLeast(0))
        val maxY = (screenHeight - menuHeight - marginPx).coerceAtLeast(minY)

        return WindowPosition(
            x = rawX.coerceIn(minX, maxX),
            y = bubbleY.coerceIn(minY, maxY)
        )
    }
}
