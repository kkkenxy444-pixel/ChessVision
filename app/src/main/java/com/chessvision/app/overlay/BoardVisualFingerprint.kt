package com.chessvision.app.overlay

import android.graphics.Bitmap
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.CachedBoardGeometry
import kotlin.math.abs

/**
 * Lightweight 8x8-cell visual fingerprint (4x4 RGB samples per cell = 1024 samples) used to
 * detect whether a chessboard or screen region changed visually without hiding overlay arrows
 * or invoking ONNX on static frames.
 */
class BoardVisualFingerprint(
    val frameWidth: Int,
    val frameHeight: Int,
    val region: BoardCorners,
    val isBoardRegion: Boolean,
    val rgbSamples: ByteArray
) {
    init {
        require(rgbSamples.size == EXPECTED_BYTE_COUNT) {
            "Expected $EXPECTED_BYTE_COUNT RGB bytes, got ${rgbSamples.size}."
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BoardVisualFingerprint) return false
        return frameWidth == other.frameWidth &&
            frameHeight == other.frameHeight &&
            region == other.region &&
            isBoardRegion == other.isBoardRegion &&
            rgbSamples.contentEquals(other.rgbSamples)
    }

    override fun hashCode(): Int {
        var result = frameWidth
        result = 31 * result + frameHeight
        result = 31 * result + region.hashCode()
        result = 31 * result + isBoardRegion.hashCode()
        result = 31 * result + rgbSamples.contentHashCode()
        return result
    }

    companion object {
        const val GRID_CELLS = 8
        const val SAMPLES_PER_AXIS = 4
        const val SAMPLES_PER_CELL = SAMPLES_PER_AXIS * SAMPLES_PER_AXIS
        const val TOTAL_CELLS = GRID_CELLS * GRID_CELLS
        const val EXPECTED_BYTE_COUNT = TOTAL_CELLS * SAMPLES_PER_CELL * 3

        private const val MIN_REGION_DIM = 32
        private const val CENTER_MARGIN_FRACTION = 0.10f
        private val CELL_SAMPLE_FRACTIONS = floatArrayOf(0.20f, 0.40f, 0.60f, 0.80f)

        private const val POINT_DIFF_THRESHOLD = 14
        private const val MIN_CHANGED_POINTS_PER_CELL = 3
        private const val STRONG_CELL_DIFF_THRESHOLD = 12f
        private const val MODERATE_CELL_DIFF_THRESHOLD = 8f

        fun extractFromBitmapScaled(
            bitmap: Bitmap,
            cachedGeometry: CachedBoardGeometry?
        ): BoardVisualFingerprint? {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
                return null
            }
            val scaledRegion = cachedGeometry
                ?.takeIf { it.isCompatibleWithFrame(bitmap.width, bitmap.height) }
                ?.scaleToFrame(bitmap.width, bitmap.height)
            return extract(
                frameWidth = bitmap.width,
                frameHeight = bitmap.height,
                boardRegion = scaledRegion
            ) { x, y -> bitmap.getPixel(x, y) }
        }

        fun extractFromBitmap(
            bitmap: Bitmap,
            boardRegion: BoardCorners?
        ): BoardVisualFingerprint? {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
                return null
            }
            return extract(
                frameWidth = bitmap.width,
                frameHeight = bitmap.height,
                boardRegion = boardRegion
            ) { x, y -> bitmap.getPixel(x, y) }
        }

        fun extractScaled(
            frameWidth: Int,
            frameHeight: Int,
            cachedGeometry: CachedBoardGeometry?,
            pixelAt: (x: Int, y: Int) -> Int
        ): BoardVisualFingerprint? {
            val scaledRegion = cachedGeometry
                ?.takeIf { it.isCompatibleWithFrame(frameWidth, frameHeight) }
                ?.scaleToFrame(frameWidth, frameHeight)
            return extract(
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                boardRegion = scaledRegion,
                pixelAt = pixelAt
            )
        }

        /**
         * Pure-Kotlin fingerprint extractor sampling an 8x8 grid of 4x4 RGB points.
         * When [boardRegion] is valid within the frame bounds, samples strictly inside the board
         * (ignoring external chess clocks, chat, and status bars). Otherwise falls back to the
         * central 80% of the screen.
         */
        fun extract(
            frameWidth: Int,
            frameHeight: Int,
            boardRegion: BoardCorners?,
            pixelAt: (x: Int, y: Int) -> Int
        ): BoardVisualFingerprint? {
            if (frameWidth < MIN_REGION_DIM || frameHeight < MIN_REGION_DIM) {
                return null
            }

            val useBoardRegion = boardRegion != null &&
                boardRegion.width >= MIN_REGION_DIM &&
                boardRegion.height >= MIN_REGION_DIM &&
                boardRegion.x0 >= 0 &&
                boardRegion.y0 >= 0 &&
                boardRegion.x1 <= frameWidth &&
                boardRegion.y1 <= frameHeight

            val effectiveRegion = if (useBoardRegion) {
                boardRegion!!
            } else {
                val marginX = (frameWidth * CENTER_MARGIN_FRACTION).toInt()
                val marginY = (frameHeight * CENTER_MARGIN_FRACTION).toInt()
                val x0 = marginX.coerceIn(0, frameWidth - MIN_REGION_DIM)
                val y0 = marginY.coerceIn(0, frameHeight - MIN_REGION_DIM)
                val x1 = (frameWidth - marginX).coerceIn(x0 + MIN_REGION_DIM, frameWidth)
                val y1 = (frameHeight - marginY).coerceIn(y0 + MIN_REGION_DIM, frameHeight)
                BoardCorners(x0 = x0, y0 = y0, x1 = x1, y1 = y1)
            }

            val samples = ByteArray(EXPECTED_BYTE_COUNT)
            val cellW = effectiveRegion.width.toFloat() / GRID_CELLS
            val cellH = effectiveRegion.height.toFloat() / GRID_CELLS
            val maxX = frameWidth - 1
            val maxY = frameHeight - 1

            var outIdx = 0
            for (row in 0 until GRID_CELLS) {
                val cellTop = effectiveRegion.y0 + row * cellH
                for (col in 0 until GRID_CELLS) {
                    val cellLeft = effectiveRegion.x0 + col * cellW
                    for (sy in 0 until SAMPLES_PER_AXIS) {
                        val py = (cellTop + cellH * CELL_SAMPLE_FRACTIONS[sy]).toInt().coerceIn(0, maxY)
                        for (sx in 0 until SAMPLES_PER_AXIS) {
                            val px = (cellLeft + cellW * CELL_SAMPLE_FRACTIONS[sx]).toInt().coerceIn(0, maxX)
                            val argb = pixelAt(px, py)
                            samples[outIdx++] = ((argb ushr 16) and 0xFF).toByte()
                            samples[outIdx++] = ((argb ushr 8) and 0xFF).toByte()
                            samples[outIdx++] = (argb and 0xFF).toByte()
                        }
                    }
                }
            }

            return BoardVisualFingerprint(
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                region = effectiveRegion,
                isBoardRegion = useBoardRegion,
                rgbSamples = samples
            )
        }

        /**
         * Returns true when [current] differs meaningfully from [baseline].
         * Board-region comparisons trigger on a single strongly changed square or two moderately
         * changed squares (catching even a low-contrast 1-square pawn push while ignoring noise).
         * Full-screen comparisons require broader change to ignore tiny status/cursor flickers.
         */
        fun hasChanged(
            baseline: BoardVisualFingerprint?,
            current: BoardVisualFingerprint?
        ): Boolean {
            if (baseline == null || current == null) return true
            if (baseline.frameWidth != current.frameWidth ||
                baseline.frameHeight != current.frameHeight ||
                baseline.isBoardRegion != current.isBoardRegion ||
                baseline.region != current.region
            ) {
                return true
            }

            val a = baseline.rgbSamples
            val b = current.rgbSamples
            var strongChangedCells = 0
            var moderateChangedCells = 0

            for (cellIdx in 0 until TOTAL_CELLS) {
                var sumDiff = 0
                var changedPoints = 0
                val cellByteStart = cellIdx * SAMPLES_PER_CELL * 3
                for (s in 0 until SAMPLES_PER_CELL) {
                    val base = cellByteStart + s * 3
                    val dr = abs((a[base].toInt() and 0xFF) - (b[base].toInt() and 0xFF))
                    val dg = abs((a[base + 1].toInt() and 0xFF) - (b[base + 1].toInt() and 0xFF))
                    val db = abs((a[base + 2].toInt() and 0xFF) - (b[base + 2].toInt() and 0xFF))
                    val meanPointDiff = (dr + dg + db) / 3
                    sumDiff += meanPointDiff
                    if (meanPointDiff >= POINT_DIFF_THRESHOLD) {
                        changedPoints++
                    }
                }
                if (changedPoints >= MIN_CHANGED_POINTS_PER_CELL) {
                    val cellMeanDiff = sumDiff.toFloat() / SAMPLES_PER_CELL
                    if (cellMeanDiff >= STRONG_CELL_DIFF_THRESHOLD) {
                        strongChangedCells++
                    }
                    if (cellMeanDiff >= MODERATE_CELL_DIFF_THRESHOLD) {
                        moderateChangedCells++
                    }
                }
            }

            return if (current.isBoardRegion) {
                strongChangedCells >= 1 || moderateChangedCells >= 2
            } else {
                strongChangedCells >= 2 || moderateChangedCells >= 4
            }
        }
    }
}
