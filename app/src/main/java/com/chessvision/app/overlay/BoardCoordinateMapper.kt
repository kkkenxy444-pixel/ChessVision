package com.chessvision.app.overlay

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.recognition.BoardCorners
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 2D screen coordinate in pixels.
 */
data class ScreenPoint(
    val x: Float,
    val y: Float
)

/**
 * Axis-aligned rectangle in screen or overlay-window pixel coordinates.
 */
data class ScreenRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/**
 * Maps algebraic chess squares (e.g., `"e2"`) in a recognized frame to screen pixel coordinates
 * accounting for [BoardCorners], [BoardOrientation], and frame-to-screen scaling.
 */
object BoardCoordinateMapper {

    /**
     * Parses an algebraic chess coordinate (e.g. `"e2"`) into `(file, rank)` where
     * `file` is `0..7` (`a..h`) and `rank` is `0..7` (`1..8`).
     */
    fun parseSquare(square: String): Pair<Int, Int>? {
        if (square.length != 2) return null
        val file = square[0].lowercaseChar() - 'a'
        val rank = square[1] - '1'
        if (file !in 0..7 || rank !in 0..7) return null
        return file to rank
    }

    /**
     * Converts an algebraic square (e.g. `"e2"`) to the pixel center on screen.
     */
    fun squareCenterToScreen(
        square: String,
        corners: BoardCorners,
        frameWidth: Int,
        frameHeight: Int,
        orientation: BoardOrientation,
        screenWidth: Int,
        screenHeight: Int
    ): ScreenPoint? {
        if (frameWidth <= 0 || frameHeight <= 0 || screenWidth <= 0 || screenHeight <= 0) {
            return null
        }
        if (corners.width <= 0 || corners.height <= 0) {
            return null
        }
        val (file, rank) = parseSquare(square) ?: return null

        val visualCol = if (orientation == BoardOrientation.WHITE_BOTTOM) file else 7 - file
        val visualRow = if (orientation == BoardOrientation.WHITE_BOTTOM) 7 - rank else rank

        val squareWidthFrame = corners.width / 8f
        val squareHeightFrame = corners.height / 8f
        val frameX = corners.x0 + (visualCol + 0.5f) * squareWidthFrame
        val frameY = corners.y0 + (visualRow + 0.5f) * squareHeightFrame

        val scaleX = screenWidth.toFloat() / frameWidth.toFloat()
        val scaleY = screenHeight.toFloat() / frameHeight.toFloat()

        return ScreenPoint(
            x = frameX * scaleX,
            y = frameY * scaleY
        )
    }

    /**
     * Computes average single-square pixel dimension on screen.
     */
    fun squareSizeOnScreen(
        corners: BoardCorners,
        frameWidth: Int,
        frameHeight: Int,
        screenWidth: Int,
        screenHeight: Int
    ): Float {
        if (frameWidth <= 0 || frameHeight <= 0 || screenWidth <= 0 || screenHeight <= 0) {
            return 0f
        }
        if (corners.width <= 0 || corners.height <= 0) {
            return 0f
        }
        val w = (corners.width / 8f) * (screenWidth.toFloat() / frameWidth.toFloat())
        val h = (corners.height / 8f) * (screenHeight.toFloat() / frameHeight.toFloat())
        return (w + h) * 0.5f
    }

    /**
     * Returns true if the move from [fromSquare] to [toSquare] is a knight L-jump.
     */
    fun isKnightMove(fromSquare: String, toSquare: String): Boolean {
        val from = parseSquare(fromSquare) ?: return false
        val to = parseSquare(toSquare) ?: return false
        val df = abs(to.first - from.first)
        val dr = abs(to.second - from.second)
        return (df == 1 && dr == 2) || (df == 2 && dr == 1)
    }

    /**
     * Computes the 90-degree elbow point for a knight L-shaped arrow in screen coordinates,
     * traversing the 2-square axis first and turning 1 square toward the destination.
     */
    fun knightElbowPoint(
        fromSquare: String,
        toSquare: String,
        fromPoint: ScreenPoint,
        toPoint: ScreenPoint
    ): ScreenPoint? {
        val from = parseSquare(fromSquare) ?: return null
        val to = parseSquare(toSquare) ?: return null
        val df = abs(to.first - from.first)
        val dr = abs(to.second - from.second)
        return when {
            df == 2 && dr == 1 -> ScreenPoint(x = toPoint.x, y = fromPoint.y)
            df == 1 && dr == 2 -> ScreenPoint(x = fromPoint.x, y = toPoint.y)
            else -> null
        }
    }

    /**
     * Converts a board rectangle in overlay-window coordinates into captured-frame [BoardCorners]
     * (exact inverse of [squareCenterToScreen] / [frameCornersToScreenRect]).
     *
     * [windowOffsetX] and [windowOffsetY] represent the overlay window's top-left origin on the
     * full physical display (e.g. `(0, 0)` when the window covers the status bar, or
     * `(0, statusBarHeight)` if the window is offset below the status bar).
     */
    fun screenRectToFrameCorners(
        rect: ScreenRect,
        screenWidth: Int,
        screenHeight: Int,
        frameWidth: Int,
        frameHeight: Int,
        windowOffsetX: Int = 0,
        windowOffsetY: Int = 0
    ): BoardCorners? {
        if (screenWidth <= 0 || screenHeight <= 0 || frameWidth <= 0 || frameHeight <= 0) {
            return null
        }
        if (!rect.left.isFinite() || !rect.top.isFinite() ||
            !rect.right.isFinite() || !rect.bottom.isFinite()
        ) {
            return null
        }
        if (rect.width <= 0f || rect.height <= 0f) {
            return null
        }

        val scaleX = frameWidth.toFloat() / screenWidth.toFloat()
        val scaleY = frameHeight.toFloat() / screenHeight.toFloat()

        val x0 = ((rect.left + windowOffsetX) * scaleX).roundToInt().coerceIn(0, frameWidth)
        val y0 = ((rect.top + windowOffsetY) * scaleY).roundToInt().coerceIn(0, frameHeight)
        val x1 = ((rect.right + windowOffsetX) * scaleX).roundToInt().coerceIn(0, frameWidth)
        val y1 = ((rect.bottom + windowOffsetY) * scaleY).roundToInt().coerceIn(0, frameHeight)
        if (x1 <= x0 || y1 <= y0) return null
        return BoardCorners(x0 = x0, y0 = y0, x1 = x1, y1 = y1)
    }

    /**
     * Maps captured-frame [BoardCorners] forward into overlay-window coordinates, accounting for
     * optional window offset `(windowOffsetX, windowOffsetY)` relative to the full physical screen.
     */
    fun frameCornersToScreenRect(
        corners: BoardCorners,
        frameWidth: Int,
        frameHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        windowOffsetX: Int = 0,
        windowOffsetY: Int = 0
    ): ScreenRect? {
        if (screenWidth <= 0 || screenHeight <= 0 || frameWidth <= 0 || frameHeight <= 0) {
            return null
        }
        if (corners.width <= 0 || corners.height <= 0) {
            return null
        }

        val scaleX = screenWidth.toFloat() / frameWidth.toFloat()
        val scaleY = screenHeight.toFloat() / frameHeight.toFloat()

        return ScreenRect(
            left = corners.x0 * scaleX - windowOffsetX,
            top = corners.y0 * scaleY - windowOffsetY,
            right = corners.x1 * scaleX - windowOffsetX,
            bottom = corners.y1 * scaleY - windowOffsetY
        )
    }
}
