package com.chessvision.app.core

import com.chessvision.app.recognition.BoardCorners

/**
 * Parsed UCI move endpoints in A1..H8 square indices (`rank * 8 + file`).
 */
data class ParsedUciMove(
    val fromIndex: Int,
    val toIndex: Int,
    val promotion: Char? = null
) {
    val fromRank: Int get() = fromIndex / 8
    val fromFile: Int get() = fromIndex % 8
    val toRank: Int get() = toIndex / 8
    val toFile: Int get() = toIndex % 8

    fun formatted(): String {
        val from = SquareContent.algebraicSquare(fromIndex)
        val to = SquareContent.algebraicSquare(toIndex)
        return if (promotion != null) "$from→$to=${promotion.uppercaseChar()}" else "$from→$to"
    }
}

/**
 * 2D point in either normalized `[0f, 1f]` board space or pixel space.
 */
data class PointF2D(val x: Float, val y: Float)

/**
 * Rectangular board bounds in screen or view coordinates.
 */
data class BoardRectF(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isValid: Boolean get() = width > 0f && height > 0f
}

/**
 * Shared pure-Kotlin coordinate math for mapping UCI moves to arrow endpoints on both
 * the in-app Compose board and the system-wide floating overlay.
 */
object BoardArrowGeometry {

    /**
     * Parses a standard 4- or 5-character UCI move (e.g. `"e2e4"`, `"e7e8q"`).
     * Returns null for `"(none)"`, `"0000"`, blank, or malformed strings.
     */
    fun parseUciMove(uciMove: String?): ParsedUciMove? {
        if (uciMove == null) return null
        val trimmed = uciMove.trim()
        if (trimmed.length !in 4..5) return null
        val f1 = trimmed[0] - 'a'
        val r1 = trimmed[1] - '1'
        val f2 = trimmed[2] - 'a'
        val r2 = trimmed[3] - '1'
        if (f1 !in 0..7 || r1 !in 0..7 || f2 !in 0..7 || r2 !in 0..7) return null
        val fromIdx = SquareContent.rankFileToIndex(r1, f1)
        val toIdx = SquareContent.rankFileToIndex(r2, f2)
        if (fromIdx == toIdx) return null
        val promo = if (trimmed.length == 5) {
            val ch = trimmed[4].lowercaseChar()
            if (ch in setOf('q', 'r', 'b', 'n')) ch else return null
        } else {
            null
        }
        return ParsedUciMove(fromIndex = fromIdx, toIndex = toIdx, promotion = promo)
    }

    /**
     * Returns the normalized `(x, y)` center in `[0f, 1f]` of [squareIndex] (`0..63`, A1..H8)
     * given [orientation].
     */
    fun squareCenterNormalized(squareIndex: Int, orientation: BoardOrientation): PointF2D {
        require(squareIndex in 0 until SquareContent.BOARD_SQUARES) {
            "Square index out of range: $squareIndex"
        }
        val rank = squareIndex / 8
        val file = squareIndex % 8
        val visualCol = if (orientation == BoardOrientation.WHITE_BOTTOM) file else 7 - file
        val visualRow = if (orientation == BoardOrientation.WHITE_BOTTOM) 7 - rank else rank
        return PointF2D(
            x = (visualCol + 0.5f) / 8f,
            y = (visualRow + 0.5f) / 8f
        )
    }

    /**
     * Maps [squareIndex] to pixel center coordinates inside [rect].
     */
    fun squareCenterInRect(
        squareIndex: Int,
        orientation: BoardOrientation,
        rect: BoardRectF
    ): PointF2D {
        val norm = squareCenterNormalized(squareIndex, orientation)
        return PointF2D(
            x = rect.left + norm.x * rect.width,
            y = rect.top + norm.y * rect.height
        )
    }

    /**
     * Maps detected [corners] from capture frame dimensions `(frameWidth, frameHeight)`
     * into target display/overlay coordinates `(targetWidth, targetHeight)`.
     */
    fun mapCornersToTarget(
        corners: BoardCorners,
        frameWidth: Int,
        frameHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        offsetX: Float = 0f,
        offsetY: Float = 0f
    ): BoardRectF? {
        if (frameWidth <= 0 || frameHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) return null
        if (corners.width <= 0 || corners.height <= 0) return null
        val scaleX = targetWidth.toFloat() / frameWidth.toFloat()
        val scaleY = targetHeight.toFloat() / frameHeight.toFloat()
        val rect = BoardRectF(
            left = corners.x0 * scaleX - offsetX,
            top = corners.y0 * scaleY - offsetY,
            right = corners.x1 * scaleX - offsetX,
            bottom = corners.y1 * scaleY - offsetY
        )
        return if (rect.isValid) rect else null
    }
}
