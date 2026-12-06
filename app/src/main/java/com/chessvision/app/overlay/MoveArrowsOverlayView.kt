package com.chessvision.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.engine.MoveCandidate
import com.chessvision.app.engine.MoveOrigin
import com.chessvision.app.recognition.BoardCorners
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Snapshot rendered by [MoveArrowsOverlayView] containing up to 3 MultiPV candidates and the
 * board geometry needed to map algebraic coordinates onto screen pixels.
 */
data class MoveOverlayData(
    val candidates: List<MoveCandidate>,
    val corners: BoardCorners,
    val frameWidth: Int,
    val frameHeight: Int,
    val orientation: BoardOrientation,
    val screenWidth: Int,
    val screenHeight: Int
)

/**
 * Transparent full-screen overlay View that draws ranked MultiPV move arrows directly over
 * the detected chessboard: thick blue for #1, yellow for #2, red for #3, with percentage pills.
 */
class MoveArrowsOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var overlayData: MoveOverlayData? = null

    private val density = resources.displayMetrics.density

    private val shaftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val shaftOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(150, 10, 14, 23)
    }

    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val headOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(165, 10, 14, 23)
        strokeWidth = 2f * density
    }

    private val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(232, 15, 23, 42)
    }

    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val arrowPath = Path()
    private val headPath = Path()
    private val badgeRect = RectF()

    private data class RankStyle(
        val color: Int,
        val widthFactor: Float
    )

    private data class PreparedArrow(
        val rank: Int,
        val from: ScreenPoint,
        val to: ScreenPoint,
        val elbow: ScreenPoint?,
        val label: String,
        val labelPos: ScreenPoint,
        val style: RankStyle
    )

    fun setOverlayData(data: MoveOverlayData?) {
        overlayData = data
        invalidate()
    }

    fun setCandidates(
        candidates: List<MoveCandidate>,
        corners: BoardCorners,
        frameWidth: Int,
        frameHeight: Int,
        orientation: BoardOrientation,
        screenWidth: Int = width,
        screenHeight: Int = height
    ) {
        setOverlayData(
            MoveOverlayData(
                candidates = candidates,
                corners = corners,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                orientation = orientation,
                screenWidth = screenWidth,
                screenHeight = screenHeight
            )
        )
    }

    fun clear() {
        setOverlayData(null)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val data = overlayData ?: return
        if (data.candidates.isEmpty()) return

        val effectiveW = if (data.screenWidth > 0) data.screenWidth else width
        val effectiveH = if (data.screenHeight > 0) data.screenHeight else height
        if (effectiveW <= 0 || effectiveH <= 0) return

        val squarePx = BoardCoordinateMapper.squareSizeOnScreen(
            corners = data.corners,
            frameWidth = data.frameWidth,
            frameHeight = data.frameHeight,
            screenWidth = effectiveW,
            screenHeight = effectiveH
        )
        if (squarePx <= 1f) return

        val topCandidates = data.candidates.take(MAX_VISIBLE_CANDIDATES)
        val prepared = topCandidates.mapIndexedNotNull { rank, candidate ->
            val fromPt = BoardCoordinateMapper.squareCenterToScreen(
                square = candidate.move.from,
                corners = data.corners,
                frameWidth = data.frameWidth,
                frameHeight = data.frameHeight,
                orientation = data.orientation,
                screenWidth = effectiveW,
                screenHeight = effectiveH
            ) ?: return@mapIndexedNotNull null

            val toPt = BoardCoordinateMapper.squareCenterToScreen(
                square = candidate.move.to,
                corners = data.corners,
                frameWidth = data.frameWidth,
                frameHeight = data.frameHeight,
                orientation = data.orientation,
                screenWidth = effectiveW,
                screenHeight = effectiveH
            ) ?: return@mapIndexedNotNull null

            val elbowPt = BoardCoordinateMapper.knightElbowPoint(
                fromSquare = candidate.move.from,
                toSquare = candidate.move.to,
                fromPoint = fromPt,
                toPoint = toPt
            )

            val promoSuffix = candidate.move.promotion?.let { "=${it.uppercaseChar()}" }.orEmpty()
            val labelText = "${candidate.percentage}%$promoSuffix"
            val initialLabelPos = computeLabelAnchor(fromPt, toPt, elbowPt)

            PreparedArrow(
                rank = rank,
                from = fromPt,
                to = toPt,
                elbow = elbowPt,
                label = labelText,
                labelPos = initialLabelPos,
                style = styleForCandidate(rank, candidate)
            )
        }
        if (prepared.isEmpty()) return

        // Draw lower-priority arrows first so #1 (blue) renders cleanly on top.
        for (arrow in prepared.asReversed()) {
            drawArrow(canvas, arrow, squarePx)
        }

        // Resolve label overlaps and draw percentage pills on top of arrows.
        val resolvedLabels = resolveLabelOverlaps(prepared, squarePx)
        for (idx in resolvedLabels.indices.reversed()) {
            drawPercentageBadge(canvas, resolvedLabels[idx], squarePx, effectiveW, effectiveH)
        }
    }

    private fun drawArrow(canvas: Canvas, arrow: PreparedArrow, squarePx: Float) {
        val strokeWidth = (squarePx * arrow.style.widthFactor).coerceIn(5f * density, 22f * density)
        val headLength = (strokeWidth * 2.1f).coerceAtMost(squarePx * 0.62f)
        val headHalfWidth = strokeWidth * 1.18f

        val legStart = arrow.elbow ?: arrow.from
        val dx = arrow.to.x - legStart.x
        val dy = arrow.to.y - legStart.y
        val legDist = hypot(dx, dy)
        if (legDist < 1f) return

        val ux = dx / legDist
        val uy = dy / legDist

        // Shorten shaft slightly at origin and terminate inside arrowhead base.
        val shaftEndOffset = (headLength * 0.72f).coerceAtMost(legDist * 0.7f)
        val shaftEndX = arrow.to.x - ux * shaftEndOffset
        val shaftEndY = arrow.to.y - uy * shaftEndOffset

        arrowPath.reset()
        if (arrow.elbow != null) {
            val fdx = arrow.elbow.x - arrow.from.x
            val fdy = arrow.elbow.y - arrow.from.y
            val fDist = hypot(fdx, fdy)
            val startTrim = (squarePx * 0.12f).coerceAtMost(fDist * 0.35f)
            val sx = if (fDist > 1f) arrow.from.x + (fdx / fDist) * startTrim else arrow.from.x
            val sy = if (fDist > 1f) arrow.from.y + (fdy / fDist) * startTrim else arrow.from.y
            arrowPath.moveTo(sx, sy)
            arrowPath.lineTo(arrow.elbow.x, arrow.elbow.y)
            arrowPath.lineTo(shaftEndX, shaftEndY)
        } else {
            val startTrim = (squarePx * 0.12f).coerceAtMost(legDist * 0.25f)
            arrowPath.moveTo(arrow.from.x + ux * startTrim, arrow.from.y + uy * startTrim)
            arrowPath.lineTo(shaftEndX, shaftEndY)
        }

        shaftOutlinePaint.strokeWidth = strokeWidth + 3f * density
        canvas.drawPath(arrowPath, shaftOutlinePaint)

        shaftPaint.color = arrow.style.color
        shaftPaint.strokeWidth = strokeWidth
        canvas.drawPath(arrowPath, shaftPaint)

        // Arrowhead triangle pointing at arrow.to
        val angle = atan2(uy.toDouble(), ux.toDouble())
        val baseCenterX = arrow.to.x - ux * headLength
        val baseCenterY = arrow.to.y - uy * headLength
        val perpX = -sin(angle).toFloat() * headHalfWidth
        val perpY = cos(angle).toFloat() * headHalfWidth

        headPath.reset()
        headPath.moveTo(arrow.to.x, arrow.to.y)
        headPath.lineTo(baseCenterX + perpX, baseCenterY + perpY)
        headPath.lineTo(baseCenterX - perpX, baseCenterY - perpY)
        headPath.close()

        headPaint.color = arrow.style.color
        canvas.drawPath(headPath, headOutlinePaint)
        canvas.drawPath(headPath, headPaint)
    }

    private fun drawPercentageBadge(
        canvas: Canvas,
        arrow: PreparedArrow,
        squarePx: Float,
        canvasWidth: Int,
        canvasHeight: Int
    ) {
        val textSizePx = (squarePx * 0.24f).coerceIn(11f * density, 16f * density)
        badgeTextPaint.textSize = textSizePx
        val textWidth = badgeTextPaint.measureText(arrow.label)
        val padH = 6f * density
        val padV = 3f * density
        val fm = badgeTextPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent

        val halfW = textWidth * 0.5f + padH
        val halfH = textHeight * 0.5f + padV

        val minCx = halfW + 4f * density
        val maxCx = (canvasWidth - minCx).coerceAtLeast(minCx)
        val minCy = halfH + 4f * density
        val maxCy = (canvasHeight - minCy).coerceAtLeast(minCy)
        val cx = arrow.labelPos.x.coerceIn(minCx, maxCx)
        val cy = arrow.labelPos.y.coerceIn(minCy, maxCy)

        badgeRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
        val cornerRadius = halfH

        canvas.drawRoundRect(badgeRect, cornerRadius, cornerRadius, badgeFillPaint)
        badgeBorderPaint.color = Color.rgb(
            Color.red(arrow.style.color),
            Color.green(arrow.style.color),
            Color.blue(arrow.style.color)
        )
        canvas.drawRoundRect(badgeRect, cornerRadius, cornerRadius, badgeBorderPaint)

        val textBaseline = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(arrow.label, cx, textBaseline, badgeTextPaint)
    }

    private fun computeLabelAnchor(
        from: ScreenPoint,
        to: ScreenPoint,
        elbow: ScreenPoint?
    ): ScreenPoint {
        return if (elbow != null) {
            // Place near 55% along the final knight leg so it sits clearly near the landing square.
            ScreenPoint(
                x = elbow.x + (to.x - elbow.x) * 0.55f,
                y = elbow.y + (to.y - elbow.y) * 0.55f
            )
        } else {
            ScreenPoint(
                x = from.x + (to.x - from.x) * 0.65f,
                y = from.y + (to.y - from.y) * 0.65f
            )
        }
    }

    private fun resolveLabelOverlaps(
        arrows: List<PreparedArrow>,
        squarePx: Float
    ): List<PreparedArrow> {
        val minSpacingY = (squarePx * 0.42f).coerceAtLeast(24f * density)
        val minSpacingX = (squarePx * 0.72f).coerceAtLeast(42f * density)
        val placed = mutableListOf<PreparedArrow>()

        for (arrow in arrows) {
            var candidatePos = arrow.labelPos
            var attempts = 0
            while (attempts < 4 && placed.any { prev ->
                    kotlin.math.abs(prev.labelPos.x - candidatePos.x) < minSpacingX &&
                        kotlin.math.abs(prev.labelPos.y - candidatePos.y) < minSpacingY
                }
            ) {
                val direction = if (attempts % 2 == 0) 1f else -1f
                val step = ((attempts / 2) + 1) * minSpacingY
                candidatePos = ScreenPoint(candidatePos.x, arrow.labelPos.y + direction * step)
                attempts++
            }
            placed.add(arrow.copy(labelPos = candidatePos))
        }
        return placed
    }

    private fun styleForCandidate(rank: Int, candidate: MoveCandidate): RankStyle {
        if (candidate.origin == MoveOrigin.OPENING_BOOK) {
            return RankStyle(color = COLOR_BOOK_GREEN, widthFactor = 0.16f)
        }
        return when (rank) {
            0 -> RankStyle(color = COLOR_BEST_BLUE, widthFactor = 0.19f)
            1 -> RankStyle(color = COLOR_SECOND_YELLOW, widthFactor = 0.135f)
            else -> RankStyle(color = COLOR_THIRD_RED, widthFactor = 0.11f)
        }
    }

    companion object {
        const val MAX_VISIBLE_CANDIDATES = 3
        private val COLOR_BEST_BLUE = Color.argb(230, 37, 99, 235)     // #2563EB
        private val COLOR_SECOND_YELLOW = Color.argb(225, 250, 204, 21) // #FACC15
        private val COLOR_THIRD_RED = Color.argb(220, 239, 68, 68)      // #EF4444
        private val COLOR_BOOK_GREEN = Color.argb(225, 34, 197, 94)    // #22C55E
    }
}
