package com.chessvision.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import com.chessvision.app.capture.DisplayMetricsCompat
import com.chessvision.app.core.BoardArrowGeometry
import java.util.concurrent.atomic.AtomicReference

/**
 * Full-screen, non-touchable transparent overlay view that draws the live Stockfish best-move
 * arrow directly on top of the detected chessboard in external chess apps.
 */
class BoardArrowOverlayView(context: Context) : View(context) {

    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = OverlayVisualStyle.ARROW_ARGB
    }

    private val screenLocation = IntArray(2)
    private val drawnSnapshotRef = AtomicReference<DrawnArrowSnapshot?>(null)

    @Volatile
    private var currentSpec: OverlayArrowSpec? = null

    fun setArrowSpec(spec: OverlayArrowSpec?) {
        if (currentSpec == spec) return
        currentSpec = spec
        if (spec == null) {
            drawnSnapshotRef.set(null)
        }
        invalidate()
    }

    fun activeDrawnSnapshot(): DrawnArrowSnapshot? = drawnSnapshotRef.get()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val spec = currentSpec
        if (spec == null || visibility != VISIBLE) {
            drawnSnapshotRef.set(null)
            return
        }

        val (rawWidth, rawHeight) = DisplayMetricsCompat.currentRawDisplaySize(context)
        getLocationOnScreen(screenLocation)
        val boardRect = BoardArrowGeometry.mapCornersToTarget(
            corners = spec.corners,
            frameWidth = spec.frameWidth,
            frameHeight = spec.frameHeight,
            targetWidth = rawWidth,
            targetHeight = rawHeight,
            offsetX = screenLocation[0].toFloat(),
            offsetY = screenLocation[1].toFloat()
        )
        if (boardRect == null) {
            drawnSnapshotRef.set(null)
            return
        }

        val vertices = OverlayArrowPolygonBuilder.buildForMove(
            move = spec.move,
            orientation = spec.orientation,
            boardRect = boardRect
        )
        if (vertices.isEmpty()) {
            drawnSnapshotRef.set(null)
            return
        }

        val path = OverlayArrowPolygonBuilder.toAndroidPath(vertices)
        canvas.drawPath(path, arrowPaint)
        drawnSnapshotRef.set(
            DrawnArrowSnapshot(
                spec = spec,
                drawnAtElapsedMs = SystemClock.elapsedRealtime()
            )
        )
    }
}
