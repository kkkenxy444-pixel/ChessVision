package com.chessvision.app.recognition

import com.chessvision.app.core.BoardColorFingerprint
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure Kotlin port of Fenshot's chessboard detector (`detect.ts`), originally derived
 * from `Elucidation/tensorflow_chessbot` (MIT).
 *
 * Locates axis-aligned 8x8 digital chessboards inside grayscale screenshots via 1D Hough
 * gradient-peak arithmetic sequences, checkerboard correlation, parity repair, grid snapping,
 * and blurred second-look passes for hatched/low-contrast boards.
 */
object BoardDetector {

    private const val PEAK_KEEP_RATIO = 0.2
    private const val MIN_SEQ_LEN = 7
    private const val ERR_PX = 5
    private const val MAX_CANDIDATE_SEQS = 5
    private const val HALF_RES_ABOVE = 1000
    private const val MAX_ASPECT_ERROR = 0.08
    const val MIN_BOARDNESS = 0.5f

    private val BLUR_RADII = intArrayOf(1, 2, 3, 4)
    private val HALF_RES_BLUR_RADII = intArrayOf(0, 1, 2)
    private val BACKGROUND_SAMPLES = arrayOf(
        0.16 to 0.16,
        0.84 to 0.16,
        0.16 to 0.84,
        0.84 to 0.84
    )

    private data class CandidateSequence(
        val trimmed: IntArray,
        val full: IntArray
    )

    private data class ScoredCandidate(
        val candidate: CandidateSequence,
        val score: Double
    )

    fun findChessboardCorners(img: GrayImage): BoardCorners? {
        if (img.width < 16 || img.height < 16) return null

        val gradY = gradientRows(img)
        val gradX = gradientCols(img)
        val houghRows = houghResponse(gradY, img.width, img.height, isRows = true)
        val houghCols = houghResponse(gradX, img.width, img.height, isRows = false)

        val candidatesY = rankedPeakSequences(houghRows)
        val candidatesX = rankedPeakSequences(houghCols)
        val linesY = candidatesY.firstOrNull()?.trimmed
        val linesX = candidatesX.firstOrNull()?.trimmed

        if (linesX != null && linesY == null) {
            val reconstructed = reconstructFromCandidates(img, candidatesX, axisIsX = true)
            return reconstructed?.let { repairParity(img, it) }
        }
        if (linesY != null && linesX == null) {
            val reconstructed = reconstructFromCandidates(img, candidatesY, axisIsX = false)
            return reconstructed?.let { repairParity(img, it) }
        }
        if (linesX == null || linesY == null) return null

        val dx = medianDiffs(linesX)
        val dy = medianDiffs(linesY)

        val subX = ArrayList<IntArray>()
        for (k in 0..linesX.size - 7) {
            subX.add(linesX.copyOfRange(k, k + 7))
        }
        val subY = ArrayList<IntArray>()
        for (k in 0..linesY.size - 7) {
            subY.add(linesY.copyOfRange(k, k + 7))
        }

        var best: BoardCorners? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (sx in subX) {
            for (sy in subY) {
                val x0 = (sx[0] - dx).roundToInt()
                val x1 = (sx[6] + dx).roundToInt()
                val y0 = (sy[0] - dy).roundToInt()
                val y1 = (sy[6] + dy).roundToInt()
                val score = checkerboardScore(img, x0, y0, x1, y1)
                if (score > bestScore) {
                    bestScore = score
                    best = BoardCorners(x0, y0, x1, y1)
                }
            }
        }
        return best?.let { repairParity(img, it) }
    }

    /**
     * Computes a tight shift bound (±1/2 square) for snapping a locked chessboard region.
     */
    fun lockedSnapMaxShiftPx(box: BoardCorners): Int {
        val tile = min(box.width, box.height) / 8.0
        return max(2, (tile * 0.5).roundToInt())
    }

    /**
     * Refines a candidate bounding box by local checkerboard-correlation grid snapping.
     * When [maxShiftPx] is provided, the resulting offset `(dx, dy)` is strictly bounded within
     * `[-maxShiftPx, +maxShiftPx]` on each axis.
     */
    fun snapCorners(
        img: GrayImage,
        box: BoardCorners,
        maxShiftPx: Int? = null
    ): BoardCorners {
        val tile = (box.x1 - box.x0) / 8.0
        val defaultRadius = max(2, (tile / 3.0).roundToInt())
        val clampLimit = maxShiftPx?.coerceAtLeast(0)
        val radius = clampLimit ?: defaultRadius
        var bestDx = 0
        var bestDy = 0
        var bestScore = Double.NEGATIVE_INFINITY

        fun evalAt(dx: Int, dy: Int) {
            val score = checkerboardScore(img, box.x0 + dx, box.y0 + dy, box.x1 + dx, box.y1 + dy)
            if (score > bestScore) {
                bestScore = score
                bestDx = dx
                bestDy = dy
            }
        }

        evalAt(0, 0)
        var dy = -radius
        while (dy <= radius) {
            var dx = -radius
            while (dx <= radius) {
                evalAt(dx, dy)
                dx += 2
            }
            dy += 2
        }

        val cx = bestDx
        val cy = bestDy
        val minFy = if (clampLimit != null) max(-clampLimit, cy - 2) else cy - 2
        val maxFy = if (clampLimit != null) min(clampLimit, cy + 2) else cy + 2
        val minFx = if (clampLimit != null) max(-clampLimit, cx - 2) else cx - 2
        val maxFx = if (clampLimit != null) min(clampLimit, cx + 2) else cx + 2
        for (fy in minFy..maxFy) {
            for (fx in minFx..maxFx) {
                evalAt(fx, fy)
            }
        }
        return BoardCorners(
            x0 = box.x0 + bestDx,
            y0 = box.y0 + bestDy,
            x1 = box.x1 + bestDx,
            y1 = box.y1 + bestDy
        )
    }

    /**
     * Computes average corner-sampled luma (`0..255`) of light squares (`(r + c) % 2 == 0`)
     * versus dark squares (`(r + c) % 2 == 1`) inside [box].
     */
    fun extractColorFingerprint(img: GrayImage, box: BoardCorners): BoardColorFingerprint? {
        val tw = (box.x1 - box.x0) / 8.0
        val th = (box.y1 - box.y0) / 8.0
        if (tw < 6.0 || th < 6.0) return null
        val patch = max(1, (tw / 10.0).roundToInt())
        var lightSum = 0.0
        var lightCount = 0
        var darkSum = 0.0
        var darkCount = 0

        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val bg = tileBackground(img, box.x0 + c * tw, box.y0 + r * th, tw, th, patch)
                    ?: continue
                if ((r + c) % 2 == 0) {
                    lightSum += bg
                    lightCount++
                } else {
                    darkSum += bg
                    darkCount++
                }
            }
        }
        if (lightCount < 24 || darkCount < 24) return null
        val fp = BoardColorFingerprint(
            lightLuma = (lightSum / lightCount).toFloat(),
            darkLuma = (darkSum / darkCount).toFloat()
        )
        return fp.takeIf { it.isValid() }
    }

    /**
     * Pearson correlation (`-1..1`) between the 64 tile corner background intensities
     * and ideal alternating checkerboard square colors.
     */
    fun boardness(img: GrayImage, box: BoardCorners): Float {
        val tw = (box.x1 - box.x0) / 8.0
        val th = (box.y1 - box.y0) / 8.0
        if (tw < 6.0 || th < 6.0) return -1f
        val patch = max(1, (tw / 10.0).roundToInt())
        val backgrounds = ArrayList<Double>(64)
        val colours = ArrayList<Double>(64)

        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val bg = tileBackground(img, box.x0 + c * tw, box.y0 + r * th, tw, th, patch)
                    ?: continue
                backgrounds.add(bg)
                colours.add(if ((r + c) % 2 == 0) 1.0 else -1.0)
            }
        }
        if (backgrounds.size < 48) return -1f

        val meanBg = backgrounds.average()
        val meanCol = colours.average()
        var cov = 0.0
        var varBg = 0.0
        var varCol = 0.0
        for (i in backgrounds.indices) {
            val db = backgrounds[i] - meanBg
            val dc = colours[i] - meanCol
            cov += db * dc
            varBg += db * db
            varCol += dc * dc
        }
        return if (varBg > 0.0 && varCol > 0.0) {
            (cov / sqrt(varBg * varCol)).toFloat()
        } else {
            0f
        }
    }

    /**
     * Second-look candidate search across box-blurred scales for hatched or marbled boards.
     */
    fun findBlurredBoardCandidates(
        img: GrayImage,
        known: List<BoardCorners> = emptyList()
    ): List<BoardCorners> {
        if (img.width < 16 || img.height < 16) return emptyList()
        val found = ArrayList<BoardCorners>()

        fun consider(box: BoardCorners) {
            val w = box.x1 - box.x0
            val h = box.y1 - box.y0
            if (w <= 0 || abs(w - h).toDouble() / w > MAX_ASPECT_ERROR) return
            if (known.any { sameBox(it, box) } || found.any { sameBox(it, box) }) return
            if (boardness(img, box) < MIN_BOARDNESS) return
            found.add(box)
        }

        val half = max(img.width, img.height) > HALF_RES_ABOVE
        val base = if (half) halve(img) else img
        val scale = if (half) 2 else 1
        val radii = if (half) HALF_RES_BLUR_RADII else BLUR_RADII

        fun scaleUp(b: BoardCorners): BoardCorners = BoardCorners(
            x0 = b.x0 * scale,
            y0 = b.y0 * scale,
            x1 = b.x1 * scale,
            y1 = b.y1 * scale
        )

        for (radius in radii) {
            val blurred = if (radius > 0) boxBlur(base, radius) else base
            val box = findChessboardCorners(blurred) ?: continue
            consider(scaleUp(box))
            consider(scaleUp(snapCorners(blurred, box)))
        }
        return found
    }

    private fun gradientRows(img: GrayImage): FloatArray {
        val w = img.width
        val h = img.height
        val data = img.data
        val out = FloatArray(w * h)
        val lastRow = (h - 1) * w
        for (x in 0 until w) {
            out[x] = data[w + x] - data[x]
            out[lastRow + x] = data[lastRow + x] - data[lastRow - w + x]
        }
        for (y in 1 until h - 1) {
            val row = y * w
            val prev = (y - 1) * w
            val next = (y + 1) * w
            for (x in 0 until w) {
                out[row + x] = (data[next + x] - data[prev + x]) / 2f
            }
        }
        return out
    }

    private fun gradientCols(img: GrayImage): FloatArray {
        val w = img.width
        val h = img.height
        val data = img.data
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            out[row] = data[row + 1] - data[row]
            out[row + w - 1] = data[row + w - 1] - data[row + w - 2]
            for (x in 1 until w - 1) {
                out[row + x] = (data[row + x + 1] - data[row + x - 1]) / 2f
            }
        }
        return out
    }

    private fun houghResponse(
        grad: FloatArray,
        width: Int,
        height: Int,
        isRows: Boolean
    ): DoubleArray {
        val n = if (isRows) height else width
        val pos = DoubleArray(n)
        val neg = DoubleArray(n)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val g = grad[rowOffset + x].toDouble()
                val idx = if (isRows) y else x
                if (g > 0.0) pos[idx] += g else neg[idx] -= g
            }
        }
        val out = DoubleArray(n)
        for (i in 0 until n) {
            out[i] = pos[i] * neg[i]
        }
        return out
    }

    private fun maxInRange(arr: DoubleArray, from: Int, toExclusive: Int): Double {
        var m = Double.NEGATIVE_INFINITY
        for (i in from until toExclusive) {
            if (arr[i] > m) m = arr[i]
        }
        return m
    }

    private fun nonmaxSuppress(arr: DoubleArray, winsize: Int = 5): DoubleArray {
        val n = arr.size
        val out = arr.copyOf()
        for (i in 0 until n) {
            val left = if (i == 0) 0.0 else maxInRange(arr, max(0, i - winsize), i)
            val right = if (i >= n - 2) 0.0 else maxInRange(arr, i + 1, min(n - 1, i + winsize))
            if (arr[i] < left || arr[i] <= right) {
                out[i] = 0.0
            }
        }
        return out
    }

    private fun getAllSequences(seq: IntArray): List<IntArray> {
        if (seq.size < MIN_SEQ_LEN) return emptyList()
        val seqs = ArrayList<IntArray>()
        for (i in 0 until seq.size - 1) {
            for (j in i + 1 until seq.size) {
                var duplicate = false
                for (prev in seqs) {
                    for (k in 0 until prev.size - 1) {
                        if (seq[i] == prev[k] && seq[j] == prev[k + 1]) {
                            duplicate = true
                            break
                        }
                    }
                    if (duplicate) break
                }
                if (duplicate) continue

                val d = seq[j] - seq[i]
                if (d < ERR_PX) continue

                val current = ArrayList<Int>()
                current.add(seq[i])
                current.add(seq[j])
                var expected = seq[j] + d
                while (true) {
                    var bestIdx = 0
                    var bestDist = Int.MAX_VALUE
                    for (k in seq.indices) {
                        val dist = abs(seq[k] - expected)
                        if (dist < bestDist) {
                            bestDist = dist
                            bestIdx = k
                        }
                    }
                    if (bestDist >= ERR_PX) break
                    val matched = seq[bestIdx]
                    current.add(matched)
                    expected = matched + d
                }
                if (current.size >= MIN_SEQ_LEN) {
                    seqs.add(current.toIntArray())
                }
            }
        }
        return seqs
    }

    private fun trimSequence(
        seq: IntArray,
        vals: DoubleArray
    ): Pair<IntArray, DoubleArray> {
        var start = 0
        var end = seq.size
        if (end - start > 9) {
            while (end - start > 7) {
                if (vals[start] > vals[end - 1]) {
                    end--
                } else {
                    start++
                }
            }
        }
        return seq.copyOfRange(start, end) to vals.copyOfRange(start, end)
    }

    private fun rankedPeakSequences(hough: DoubleArray): List<CandidateSequence> {
        val suppressed = nonmaxSuppress(hough)
        val peak = maxInRange(suppressed, 0, suppressed.size)
        if (peak <= 0.0) return emptyList()

        val positions = ArrayList<Int>()
        val valueByPos = HashMap<Int, Double>()
        for (i in suppressed.indices) {
            val v = suppressed[i] / peak
            if (v >= PEAK_KEEP_RATIO) {
                positions.add(i)
                valueByPos[i] = v
            }
        }

        val seqs = getAllSequences(positions.toIntArray())
        if (seqs.isEmpty()) return emptyList()

        val scored = seqs.map { seq ->
            val vals = DoubleArray(seq.size) { idx -> valueByPos[seq[idx]] ?: 0.0 }
            val (trimmedSeq, trimmedVals) = trimSequence(seq, vals)
            ScoredCandidate(
                candidate = CandidateSequence(trimmed = trimmedSeq, full = seq),
                score = trimmedVals.average()
            )
        }.sortedByDescending { it.score }

        val unique = ArrayList<CandidateSequence>(MAX_CANDIDATE_SEQS)
        for ((candidate, _) in scored) {
            if (unique.none { it.full.contentEquals(candidate.full) }) {
                unique.add(candidate)
            }
            if (unique.size >= MAX_CANDIDATE_SEQS) break
        }
        return unique
    }

    private fun median(arr: DoubleArray): Double {
        val sorted = arr.sortedArray()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    private fun medianDiffs(lines: IntArray): Double {
        val diffs = DoubleArray(lines.size - 1) { i -> (lines[i + 1] - lines[i]).toDouble() }
        return median(diffs)
    }

    private fun checkerboardScore(img: GrayImage, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0) return 0.0

        var score = 0.0
        for (ty in 0 until 64) {
            val sy = y0 + floor((ty * h) / 64.0).toInt()
            for (tx in 0 until 64) {
                val sx = x0 + floor((tx * w) / 64.0).toInt()
                val px = if (sx in 0 until img.width && sy in 0 until img.height) {
                    img.data[sy * img.width + sx].toDouble()
                } else {
                    0.0
                }
                val parity = if (((tx / 8) + (ty / 8)) % 2 == 0) 1.0 else -1.0
                score += (parity * px) / 64.0
            }
        }
        return score
    }

    private fun reconstructSquareBoard(
        img: GrayImage,
        good: IntArray,
        axisIsX: Boolean
    ): Pair<BoardCorners, Double>? {
        val tile = medianDiffs(good)
        if (!(tile > 0.0)) return null
        val gA = good.first()
        val gB = good.last()
        if (gB - gA <= 0) return null

        val pad = tile.roundToInt()
        val extents = ArrayList<Pair<Int, Int>>()
        extents.add(gA to gB)
        for (k in 0..good.size - 7) {
            val candidate = (good[k] - pad) to (good[k + 6] + pad)
            if (extents.none { (a, b) -> abs(a - candidate.first) <= 2 && abs(b - candidate.second) <= 2 }) {
                extents.add(candidate)
            }
        }
        val limit = if (axisIsX) img.height else img.width

        var best: BoardCorners? = null
        var bestScore = Double.NEGATIVE_INFINITY
        val step = max(2, (tile / 8.0).roundToInt())
        for ((eA, eB) in extents) {
            val span = eB - eA
            var start = -span
            while (start <= limit) {
                val box = if (axisIsX) {
                    BoardCorners(eA, start, eB, start + span)
                } else {
                    BoardCorners(start, eA, start + span, eB)
                }
                val score = checkerboardScore(img, box.x0, box.y0, box.x1, box.y1)
                if (score > bestScore) {
                    bestScore = score
                    best = box
                }
                start += step
            }
        }
        return best?.let { it to bestScore }
    }

    private fun reconstructFromCandidates(
        img: GrayImage,
        candidates: List<CandidateSequence>,
        axisIsX: Boolean
    ): BoardCorners? {
        var best: BoardCorners? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (candidate in candidates) {
            val result = reconstructSquareBoard(img, candidate.full, axisIsX) ?: continue
            if (result.second > bestScore) {
                bestScore = result.second
                best = result.first
            }
        }
        return best
    }

    private fun repairParity(img: GrayImage, box: BoardCorners): BoardCorners {
        val score = checkerboardScore(img, box.x0, box.y0, box.x1, box.y1)
        if (score >= 0.0) return box
        val tile = ((box.x1 - box.x0) / 8.0).roundToInt()
        if (tile <= 0) return box
        var best = box
        var bestScore = score
        val shifts = arrayOf(
            tile to 0,
            -tile to 0,
            0 to tile,
            0 to -tile
        )
        for ((sx, sy) in shifts) {
            val candidate = BoardCorners(box.x0 + sx, box.y0 + sy, box.x1 + sx, box.y1 + sy)
            val s = checkerboardScore(img, candidate.x0, candidate.y0, candidate.x1, candidate.y1)
            if (s > bestScore) {
                bestScore = s
                best = candidate
            }
        }
        return best
    }

    private fun boxBlur(img: GrayImage, radius: Int): GrayImage {
        val w = img.width
        val h = img.height
        val data = img.data
        val span = (2 * radius + 1).toFloat()
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)

        for (y in 0 until h) {
            val row = y * w
            var acc = 0f
            for (x in -radius..radius) {
                acc += data[row + x.coerceIn(0, w - 1)]
            }
            for (x in 0 until w) {
                tmp[row + x] = acc / span
                acc += data[row + min(w - 1, x + radius + 1)] - data[row + max(0, x - radius)]
            }
        }
        for (x in 0 until w) {
            var acc = 0f
            for (y in -radius..radius) {
                acc += tmp[y.coerceIn(0, h - 1) * w + x]
            }
            for (y in 0 until h) {
                out[y * w + x] = acc / span
                acc += tmp[min(h - 1, y + radius + 1) * w + x] - tmp[max(0, y - radius) * w + x]
            }
        }
        return GrayImage(out, w, h)
    }

    private fun halve(img: GrayImage): GrayImage {
        val w = img.width shr 1
        val h = img.height shr 1
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val top = 2 * y * img.width
            val bottom = top + img.width
            for (x in 0 until w) {
                val sx = 2 * x
                out[y * w + x] = (
                    img.data[top + sx] +
                        img.data[top + sx + 1] +
                        img.data[bottom + sx] +
                        img.data[bottom + sx + 1]
                    ) / 4f
            }
        }
        return GrayImage(out, w, h)
    }

    private fun tileBackground(
        img: GrayImage,
        x: Double,
        y: Double,
        tw: Double,
        th: Double,
        patch: Int
    ): Double? {
        val vals = ArrayList<Double>(4)
        for ((fx, fy) in BACKGROUND_SAMPLES) {
            val cx = (x + fx * tw).roundToInt()
            val cy = (y + fy * th).roundToInt()
            var sum = 0.0
            var count = 0
            val pyStart = max(0, cy - patch)
            val pyEnd = min(img.height - 1, cy + patch)
            val pxStart = max(0, cx - patch)
            val pxEnd = min(img.width - 1, cx + patch)
            for (py in pyStart..pyEnd) {
                val rowOffset = py * img.width
                for (px in pxStart..pxEnd) {
                    sum += img.data[rowOffset + px]
                    count++
                }
            }
            if (count > 0) {
                vals.add(sum / count)
            }
        }
        return if (vals.size < 2) null else median(vals.toDoubleArray())
    }

    private fun sameBox(a: BoardCorners, b: BoardCorners): Boolean {
        return abs(a.x0 - b.x0) <= 1 &&
            abs(a.y0 - b.y0) <= 1 &&
            abs(a.x1 - b.x1) <= 1 &&
            abs(a.y1 - b.y1) <= 1
    }
}
