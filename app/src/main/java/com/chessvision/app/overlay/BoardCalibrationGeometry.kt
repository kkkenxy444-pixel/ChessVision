package com.chessvision.app.overlay

import com.chessvision.app.core.BoardIgnoreRegion
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Editing mode active inside [BoardCalibrationOverlayView].
 */
enum class CalibrationMode {
    BOARD_AREA,
    IGNORE_REGIONS
}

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
    const val MIN_IGNORE_REGION_FRACTION = 0.02f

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

    /**
     * Converts a dragged screen-space rectangle into a [BoardIgnoreRegion] in normalized `0..1`
     * coordinates relative to [boardRect], clamping strictly inside the board. Returns `null` if
     * the clamped region is smaller than [minFraction] on either axis.
     */
    fun screenRectToBoardRelativeRegion(
        dragRect: ScreenRect,
        boardRect: ScreenRect,
        minFraction: Float = MIN_IGNORE_REGION_FRACTION
    ): BoardIgnoreRegion? {
        if (boardRect.width <= 0f || boardRect.height <= 0f) return null
        if (!dragRect.left.isFinite() || !dragRect.top.isFinite() ||
            !dragRect.right.isFinite() || !dragRect.bottom.isFinite()
        ) {
            return null
        }

        val rawLeft = min(dragRect.left, dragRect.right)
        val rawRight = max(dragRect.left, dragRect.right)
        val rawTop = min(dragRect.top, dragRect.bottom)
        val rawBottom = max(dragRect.top, dragRect.bottom)

        val clampedLeft = rawLeft.coerceIn(boardRect.left, boardRect.right)
        val clampedRight = rawRight.coerceIn(boardRect.left, boardRect.right)
        val clampedTop = rawTop.coerceIn(boardRect.top, boardRect.bottom)
        val clampedBottom = rawBottom.coerceIn(boardRect.top, boardRect.bottom)

        val leftFrac = ((clampedLeft - boardRect.left) / boardRect.width).coerceIn(0f, 1f)
        val rightFrac = ((clampedRight - boardRect.left) / boardRect.width).coerceIn(0f, 1f)
        val topFrac = ((clampedTop - boardRect.top) / boardRect.height).coerceIn(0f, 1f)
        val bottomFrac = ((clampedBottom - boardRect.top) / boardRect.height).coerceIn(0f, 1f)

        if (rightFrac - leftFrac < minFraction || bottomFrac - topFrac < minFraction) {
            return null
        }
        return BoardIgnoreRegion(
            leftFrac = leftFrac,
            topFrac = topFrac,
            rightFrac = rightFrac,
            bottomFrac = bottomFrac
        ).takeIf { it.isValid() }
    }

    /**
     * Projects a board-relative [BoardIgnoreRegion] (`0..1`) onto screen/view coordinates inside [boardRect].
     */
    fun boardRelativeRegionToScreenRect(
        region: BoardIgnoreRegion,
        boardRect: ScreenRect
    ): ScreenRect {
        return ScreenRect(
            left = boardRect.left + region.leftFrac * boardRect.width,
            top = boardRect.top + region.topFrac * boardRect.height,
            right = boardRect.left + region.rightFrac * boardRect.width,
            bottom = boardRect.top + region.bottomFrac * boardRect.height
        )
    }

    /**
     * Returns the index of the topmost [BoardIgnoreRegion] hit by `(x, y)` (expanded by [padPx]
     * for touch forgiveness), or `-1` if no region was hit.
     */
    fun hitTestIgnoreRegion(
        x: Float,
        y: Float,
        regions: List<BoardIgnoreRegion>,
        boardRect: ScreenRect,
        padPx: Float = 0f
    ): Int {
        if (boardRect.width <= 0f || boardRect.height <= 0f) return -1
        val pad = padPx.coerceAtLeast(0f)
        for (idx in regions.indices.reversed()) {
            val r = boardRelativeRegionToScreenRect(regions[idx], boardRect)
            if (x in (r.left - pad)..(r.right + pad) && y in (r.top - pad)..(r.bottom + pad)) {
                return idx
            }
        }
        return -1
    }
}
