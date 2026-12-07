package com.chessvision.app.overlay

import kotlin.math.hypot
import kotlin.math.min

/**
 * Interactive drag/resize handle hit-test result for the manual board calibration square.
 */
enum class CalibrationHandle {
    NONE,
    MOVE,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT
}

/**
 * Pure 1:1 square geometry helpers for dragging and corner-resizing the manual board calibration box.
 */
object BoardCalibrationGeometry {

    const val DEFAULT_SIDE_FRACTION = 0.90f

    fun defaultSquareRect(viewWidth: Int, viewHeight: Int): ScreenRect {
        val w = viewWidth.coerceAtLeast(1).toFloat()
        val h = viewHeight.coerceAtLeast(1).toFloat()
        val side = min(w, h) * DEFAULT_SIDE_FRACTION
        val left = (w - side) * 0.5f
        val top = (h - side) * 0.5f
        return ScreenRect(
            left = left,
            top = top,
            right = left + side,
            bottom = top + side
        )
    }

    fun clampSquare(
        rect: ScreenRect,
        viewWidth: Float,
        viewHeight: Float,
        minSide: Float
    ): ScreenRect {
        if (viewWidth <= 0f || viewHeight <= 0f) {
            return ScreenRect(0f, 0f, 0f, 0f)
        }
        val maxSide = min(viewWidth, viewHeight)
        val safeMin = minSide.coerceIn(1f, maxSide)
        val rawSide = ((rect.width + rect.height) * 0.5f).coerceIn(safeMin, maxSide)
        val cx = (rect.left + rect.right) * 0.5f
        val cy = (rect.top + rect.bottom) * 0.5f
        val left = (cx - rawSide * 0.5f).coerceIn(0f, (viewWidth - rawSide).coerceAtLeast(0f))
        val top = (cy - rawSide * 0.5f).coerceIn(0f, (viewHeight - rawSide).coerceAtLeast(0f))
        return ScreenRect(
            left = left,
            top = top,
            right = left + rawSide,
            bottom = top + rawSide
        )
    }

    fun hitTest(
        x: Float,
        y: Float,
        rect: ScreenRect,
        handleRadius: Float
    ): CalibrationHandle {
        val corners = arrayOf(
            CalibrationHandle.TOP_LEFT to hypot(x - rect.left, y - rect.top),
            CalibrationHandle.TOP_RIGHT to hypot(x - rect.right, y - rect.top),
            CalibrationHandle.BOTTOM_LEFT to hypot(x - rect.left, y - rect.bottom),
            CalibrationHandle.BOTTOM_RIGHT to hypot(x - rect.right, y - rect.bottom)
        )
        var bestHandle = CalibrationHandle.NONE
        var bestDist = handleRadius
        for ((handle, dist) in corners) {
            if (dist <= bestDist) {
                bestDist = dist
                bestHandle = handle
            }
        }
        if (bestHandle != CalibrationHandle.NONE) {
            return bestHandle
        }
        return if (x in rect.left..rect.right && y in rect.top..rect.bottom) {
            CalibrationHandle.MOVE
        } else {
            CalibrationHandle.NONE
        }
    }

    fun moveSquare(
        startRect: ScreenRect,
        dx: Float,
        dy: Float,
        viewWidth: Float,
        viewHeight: Float
    ): ScreenRect {
        val side = min(startRect.width, startRect.height).coerceAtLeast(1f)
        val maxLeft = (viewWidth - side).coerceAtLeast(0f)
        val maxTop = (viewHeight - side).coerceAtLeast(0f)
        val newLeft = (startRect.left + dx).coerceIn(0f, maxLeft)
        val newTop = (startRect.top + dy).coerceIn(0f, maxTop)
        return ScreenRect(
            left = newLeft,
            top = newTop,
            right = newLeft + side,
            bottom = newTop + side
        )
    }

    /**
     * Resizes [startRect] from corner [handle] toward `(pointerX, pointerY)` while pinning the
     * opposite corner, strictly preserving a 1:1 square aspect ratio within `[0, viewWidth] x [0, viewHeight]`.
     */
    fun resizeSquare(
        startRect: ScreenRect,
        handle: CalibrationHandle,
        pointerX: Float,
        pointerY: Float,
        viewWidth: Float,
        viewHeight: Float,
        minSide: Float
    ): ScreenRect {
        if (viewWidth <= 0f || viewHeight <= 0f) return startRect

        return when (handle) {
            CalibrationHandle.TOP_LEFT -> {
                val anchorX = startRect.right.coerceIn(0f, viewWidth)
                val anchorY = startRect.bottom.coerceIn(0f, viewHeight)
                val maxSide = min(anchorX, anchorY).coerceAtLeast(1f)
                val safeMin = minSide.coerceIn(1f, maxSide)
                val dx = (anchorX - pointerX).coerceAtLeast(0f)
                val dy = (anchorY - pointerY).coerceAtLeast(0f)
                val side = ((dx + dy) * 0.5f).coerceIn(safeMin, maxSide)
                ScreenRect(anchorX - side, anchorY - side, anchorX, anchorY)
            }
            CalibrationHandle.TOP_RIGHT -> {
                val anchorX = startRect.left.coerceIn(0f, viewWidth)
                val anchorY = startRect.bottom.coerceIn(0f, viewHeight)
                val maxSide = min(viewWidth - anchorX, anchorY).coerceAtLeast(1f)
                val safeMin = minSide.coerceIn(1f, maxSide)
                val dx = (pointerX - anchorX).coerceAtLeast(0f)
                val dy = (anchorY - pointerY).coerceAtLeast(0f)
                val side = ((dx + dy) * 0.5f).coerceIn(safeMin, maxSide)
                ScreenRect(anchorX, anchorY - side, anchorX + side, anchorY)
            }
            CalibrationHandle.BOTTOM_LEFT -> {
                val anchorX = startRect.right.coerceIn(0f, viewWidth)
                val anchorY = startRect.top.coerceIn(0f, viewHeight)
                val maxSide = min(anchorX, viewHeight - anchorY).coerceAtLeast(1f)
                val safeMin = minSide.coerceIn(1f, maxSide)
                val dx = (anchorX - pointerX).coerceAtLeast(0f)
                val dy = (pointerY - anchorY).coerceAtLeast(0f)
                val side = ((dx + dy) * 0.5f).coerceIn(safeMin, maxSide)
                ScreenRect(anchorX - side, anchorY, anchorX, anchorY + side)
            }
            CalibrationHandle.BOTTOM_RIGHT -> {
                val anchorX = startRect.left.coerceIn(0f, viewWidth)
                val anchorY = startRect.top.coerceIn(0f, viewHeight)
                val maxSide = min(viewWidth - anchorX, viewHeight - anchorY).coerceAtLeast(1f)
                val safeMin = minSide.coerceIn(1f, maxSide)
                val dx = (pointerX - anchorX).coerceAtLeast(0f)
                val dy = (pointerY - anchorY).coerceAtLeast(0f)
                val side = ((dx + dy) * 0.5f).coerceIn(safeMin, maxSide)
                ScreenRect(anchorX, anchorY, anchorX + side, anchorY + side)
            }
            CalibrationHandle.MOVE,
            CalibrationHandle.NONE -> startRect
        }
    }
}
