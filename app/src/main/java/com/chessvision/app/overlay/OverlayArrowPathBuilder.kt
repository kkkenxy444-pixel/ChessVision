package com.chessvision.app.overlay

import android.graphics.Path
import com.chessvision.app.core.BoardArrowGeometry
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.BoardRectF
import com.chessvision.app.core.ParsedUciMove
import com.chessvision.app.core.PointF2D
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin arrow polygon vertex builder shared by Compose UI, Android View overlay,
 * and the MediaProjection alpha-unblender.
 *
 * Building the arrow as a single non-overlapping 7-vertex closed polygon guarantees uniform
 * opacity across every interior pixel (no double-blended shaft/head seam).
 */
object OverlayArrowPolygonBuilder {

    /**
     * Computes the 7 vertices of a closed arrow polygon from `(fromX, fromY)` to `(toX, toY)`
     * scaled by [squareSize]. Returns an empty list if the endpoints are degenerate.
     */
    fun buildVertices(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        squareSize: Float
    ): List<PointF2D> {
        val dx = toX - fromX
        val dy = toY - fromY
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (dist < 1f || squareSize <= 0f) return emptyList()

        val ux = dx / dist
        val uy = dy / dist
        val px = -uy
        val py = ux

        val startOffset = min(squareSize * OverlayVisualStyle.START_OFFSET_RATIO, dist * 0.2f)
        val tipInset = min(squareSize * OverlayVisualStyle.TIP_INSET_RATIO, dist * 0.15f)
        val usableLen = dist - startOffset - tipInset
        if (usableLen < 2f) return emptyList()

        val headLen = min(squareSize * OverlayVisualStyle.HEAD_LENGTH_RATIO, usableLen * 0.55f)
        val shaftHalfW = max(1.5f, squareSize * OverlayVisualStyle.SHAFT_HALF_WIDTH_RATIO)
        val headHalfW = max(shaftHalfW * 1.9f, squareSize * OverlayVisualStyle.HEAD_HALF_WIDTH_RATIO)

        val sx = fromX + ux * startOffset
        val sy = fromY + uy * startOffset
        val tipX = toX - ux * tipInset
        val tipY = toY - uy * tipInset
        val baseX = tipX - ux * headLen
        val baseY = tipY - uy * headLen

        return listOf(
            PointF2D(sx + px * shaftHalfW, sy + py * shaftHalfW),
            PointF2D(baseX + px * shaftHalfW, baseY + py * shaftHalfW),
            PointF2D(baseX + px * headHalfW, baseY + py * headHalfW),
            PointF2D(tipX, tipY),
            PointF2D(baseX - px * headHalfW, baseY - py * headHalfW),
            PointF2D(baseX - px * shaftHalfW, baseY - py * shaftHalfW),
            PointF2D(sx - px * shaftHalfW, sy - py * shaftHalfW)
        )
    }

    /**
     * Convenience helper that computes the 7 arrow polygon vertices directly from a UCI [move],
     * board [orientation], and [boardRect].
     */
    fun buildForMove(
        move: ParsedUciMove,
        orientation: BoardOrientation,
        boardRect: BoardRectF
    ): List<PointF2D> {
        if (!boardRect.isValid) return emptyList()
        val from = BoardArrowGeometry.squareCenterInRect(move.fromIndex, orientation, boardRect)
        val to = BoardArrowGeometry.squareCenterInRect(move.toIndex, orientation, boardRect)
        val squareSize = min(boardRect.width, boardRect.height) / 8f
        return buildVertices(from.x, from.y, to.x, to.y, squareSize)
    }

    /**
     * Builds an Android [Path] from [vertices], optionally shifted by `(-offsetX, -offsetY)`.
     */
    fun toAndroidPath(
        vertices: List<PointF2D>,
        offsetX: Float = 0f,
        offsetY: Float = 0f
    ): Path {
        val path = Path()
        if (vertices.isEmpty()) return path
        path.moveTo(vertices[0].x - offsetX, vertices[0].y - offsetY)
        for (i in 1 until vertices.size) {
            path.lineTo(vertices[i].x - offsetX, vertices[i].y - offsetY)
        }
        path.close()
        return path
    }
}
