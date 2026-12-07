package com.chessvision.app.recognition

import com.chessvision.app.core.BoardIgnoreRegion
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Output of painting [BoardIgnoreRegion] areas onto a copy of a [GrayImage] prior to tile extraction.
 *
 * [unreliableVisualSquares] contains A1..H8 visual square indices (`(7 - visualRow) * 8 + visualCol`,
 * matching [TileExtractor.boardToTiles] before orientation flip) whose area was covered by ignore
 * regions by more than [BoardIgnoreRegionPainter.UNRELIABLE_COVERAGE_THRESHOLD] (60%).
 */
data class PaintedBoardImage(
    val image: GrayImage,
    val unreliableVisualSquares: Set<Int>
)

/**
 * Paints normalized board-relative [BoardIgnoreRegion] overlays onto a **copy** of the grayscale
 * frame before [TileExtractor.extractTiles], filling each overlapped square slice with that
 * square's background luma so static badges (e.g. spectator eye icon on h8) do not corrupt tile
 * classification.
 */
object BoardIgnoreRegionPainter {

    const val UNRELIABLE_COVERAGE_THRESHOLD = 0.60f

    private val BACKGROUND_SAMPLES = arrayOf(
        0.16 to 0.16,
        0.84 to 0.16,
        0.16 to 0.84,
        0.84 to 0.84
    )

    private data class FrameRegionRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        fun intersectsBox(x0: Float, y0: Float, x1: Float, y1: Float): Boolean {
            return x1 > left && x0 < right && y1 > top && y0 < bottom
        }
    }

    fun paintIgnoreRegions(
        gray: GrayImage,
        corners: BoardCorners,
        ignoreRegions: List<BoardIgnoreRegion>
    ): PaintedBoardImage {
        val validRegions = ignoreRegions
            .filter { it.isValid() }
            .take(BoardIgnoreRegion.MAX_IGNORE_REGIONS)
        if (validRegions.isEmpty() || corners.width <= 0 || corners.height <= 0 ||
            gray.width <= 0 || gray.height <= 0
        ) {
            return PaintedBoardImage(image = gray, unreliableVisualSquares = emptySet())
        }

        val frameRegions = validRegions.map { region ->
            FrameRegionRect(
                left = corners.x0 + region.leftFrac * corners.width,
                top = corners.y0 + region.topFrac * corners.height,
                right = corners.x0 + region.rightFrac * corners.width,
                bottom = corners.y0 + region.bottomFrac * corners.height
            )
        }

        val paintedData = gray.data.copyOf()
        val unreliableVisualSquares = LinkedHashSet<Int>()
        val tw = corners.width / 8.0
        val th = corners.height / 8.0
        val patch = max(1, (tw / 10.0).roundToInt())
        var cachedFingerprint: Pair<Float, Float>? = null

        for (r in 0 until 8) {
            val sqTop = (corners.y0 + r * th).toFloat()
            val sqBottom = (corners.y0 + (r + 1) * th).toFloat()
            for (c in 0 until 8) {
                val sqLeft = (corners.x0 + c * tw).toFloat()
                val sqRight = (corners.x0 + (c + 1) * tw).toFloat()

                val overlapping = frameRegions.filter { it.intersectsBox(sqLeft, sqTop, sqRight, sqBottom) }
                if (overlapping.isEmpty()) continue

                val pxStart = floor(sqLeft).toInt().coerceIn(0, gray.width)
                val pxEnd = ceil(sqRight).toInt().coerceIn(0, gray.width)
                val pyStart = floor(sqTop).toInt().coerceIn(0, gray.height)
                val pyEnd = ceil(sqBottom).toInt().coerceIn(0, gray.height)
                if (pxEnd <= pxStart || pyEnd <= pyStart) continue

                var totalSquarePixels = 0
                var coveredSquarePixels = 0
                for (py in pyStart until pyEnd) {
                    val centerY = py + 0.5f
                    if (centerY < sqTop || centerY >= sqBottom) continue
                    for (px in pxStart until pxEnd) {
                        val centerX = px + 0.5f
                        if (centerX < sqLeft || centerX >= sqRight) continue
                        totalSquarePixels++
                        if (overlapping.any { it.intersectsBox(px.toFloat(), py.toFloat(), px + 1f, py + 1f) }) {
                            coveredSquarePixels++
                        }
                    }
                }
                if (totalSquarePixels == 0 || coveredSquarePixels == 0) continue

                val coverageFrac = coveredSquarePixels.toFloat() / totalSquarePixels.toFloat()
                if (coverageFrac > UNRELIABLE_COVERAGE_THRESHOLD) {
                    val visualIndex = (7 - r) * 8 + c
                    unreliableVisualSquares.add(visualIndex)
                }

                val fillLuma = estimateSquareBackgroundLuma(
                    gray = gray,
                    sqLeft = sqLeft,
                    sqTop = sqTop,
                    sqRight = sqRight,
                    sqBottom = sqBottom,
                    tw = tw,
                    th = th,
                    patch = patch,
                    pxStart = pxStart,
                    pxEnd = pxEnd,
                    pyStart = pyStart,
                    pyEnd = pyEnd,
                    overlapping = overlapping
                ) ?: run {
                    val fp = cachedFingerprint ?: run {
                        val extracted = BoardDetector.extractColorFingerprint(gray, corners)
                        val pair = if (extracted != null) {
                            extracted.lightLuma to extracted.darkLuma
                        } else {
                            128f to 128f
                        }
                        cachedFingerprint = pair
                        pair
                    }
                    if ((r + c) % 2 == 0) fp.first else fp.second
                }

                for (py in pyStart until pyEnd) {
                    val centerY = py + 0.5f
                    if (centerY < sqTop || centerY >= sqBottom) continue
                    val rowOffset = py * gray.width
                    for (px in pxStart until pxEnd) {
                        val centerX = px + 0.5f
                        if (centerX < sqLeft || centerX >= sqRight) continue
                        if (overlapping.any { it.intersectsBox(px.toFloat(), py.toFloat(), px + 1f, py + 1f) }) {
                            paintedData[rowOffset + px] = fillLuma
                        }
                    }
                }
            }
        }

        return PaintedBoardImage(
            image = GrayImage(paintedData, gray.width, gray.height),
            unreliableVisualSquares = unreliableVisualSquares
        )
    }

    private fun estimateSquareBackgroundLuma(
        gray: GrayImage,
        sqLeft: Float,
        sqTop: Float,
        sqRight: Float,
        sqBottom: Float,
        tw: Double,
        th: Double,
        patch: Int,
        pxStart: Int,
        pxEnd: Int,
        pyStart: Int,
        pyEnd: Int,
        overlapping: List<FrameRegionRect>
    ): Float? {
        val cornerSamples = ArrayList<Float>(4)
        for ((fx, fy) in BACKGROUND_SAMPLES) {
            val cx = (sqLeft + fx * tw).roundToInt()
            val cy = (sqTop + fy * th).roundToInt()
            val pLeft = max(0, cx - patch)
            val pRight = min(gray.width - 1, cx + patch)
            val pTop = max(0, cy - patch)
            val pBottom = min(gray.height - 1, cy + patch)
            if (pRight < pLeft || pBottom < pTop) continue

            val touchedByIgnore = overlapping.any { region ->
                region.intersectsBox(
                    x0 = pLeft.toFloat(),
                    y0 = pTop.toFloat(),
                    x1 = (pRight + 1).toFloat(),
                    y1 = (pBottom + 1).toFloat()
                )
            }
            if (touchedByIgnore) continue

            var sum = 0.0
            var count = 0
            for (py in pTop..pBottom) {
                val rowOffset = py * gray.width
                for (px in pLeft..pRight) {
                    sum += gray.data[rowOffset + px]
                    count++
                }
            }
            if (count > 0) {
                cornerSamples.add((sum / count).toFloat())
            }
        }

        if (cornerSamples.size >= 2) {
            return medianFloat(cornerSamples)
        }

        // Fewer than 2 untouched corners: fall back to median of square pixels outside ignore regions.
        val outsidePixels = ArrayList<Float>()
        for (py in pyStart until pyEnd) {
            val centerY = py + 0.5f
            if (centerY < sqTop || centerY >= sqBottom) continue
            val rowOffset = py * gray.width
            for (px in pxStart until pxEnd) {
                val centerX = px + 0.5f
                if (centerX < sqLeft || centerX >= sqRight) continue
                val covered = overlapping.any {
                    it.intersectsBox(px.toFloat(), py.toFloat(), px + 1f, py + 1f)
                }
                if (!covered) {
                    outsidePixels.add(gray.data[rowOffset + px])
                }
            }
        }
        return if (outsidePixels.isNotEmpty()) medianFloat(outsidePixels) else null
    }

    private fun medianFloat(values: List<Float>): Float {
        val sorted = values.toFloatArray()
        sorted.sort()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) * 0.5f
        }
    }
}
