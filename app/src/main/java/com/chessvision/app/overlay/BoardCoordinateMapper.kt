package com.chessvision.app.overlay

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.recognition.BoardCorners
import kotlin.math.abs

/**
 * 2D screen coordinate in pixels.
 */
data class ScreenPoint(
    val x: Float,
    val y: Float
)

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
}
