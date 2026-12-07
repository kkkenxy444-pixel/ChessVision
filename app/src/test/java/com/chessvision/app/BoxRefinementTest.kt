package com.chessvision.app

import com.chessvision.app.core.BoardIgnoreRegion
import com.chessvision.app.core.SquareContent
import com.chessvision.app.recognition.BoardBoxRefiner
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.ChessBoardRecognizer
import com.chessvision.app.recognition.GrayImage
import com.chessvision.app.recognition.TileClassifier
import com.chessvision.app.recognition.TileExtractor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BoxRefinementTest {

    private fun buildTexturedBoard(
        width: Int = 520,
        height: Int = 520,
        boardCorners: BoardCorners = BoardCorners(100, 100, 420, 420)
    ): GrayImage {
        val data = FloatArray(width * height) { 35f }
        val tw = boardCorners.width / 8.0
        val th = boardCorners.height / 8.0
        for (y in boardCorners.y0 until boardCorners.y1) {
            val r = ((y - boardCorners.y0) / th).toInt().coerceIn(0, 7)
            for (x in boardCorners.x0 until boardCorners.x1) {
                val c = ((x - boardCorners.x0) / tw).toInt().coerceIn(0, 7)
                val base = if ((r + c) % 2 == 0) 225f else 95f
                // Subtle intra-square gradient so shifted crops yield distinct tile tensors
                val localX = ((x - boardCorners.x0) % tw.toInt()).toFloat() / tw.toFloat()
                val localY = ((y - boardCorners.y0) % th.toInt()).toFloat() / th.toFloat()
                data[y * width + x] = (base + (localX - 0.5f) * 20f + (localY - 0.5f) * 20f).coerceIn(0f, 255f)
            }
        }
        return GrayImage(data, width, height)
    }

    private fun probsWithUniformConf(
        conf: Float,
        plausible: Boolean = true
    ): FloatArray {
        val probs = FloatArray(64 * 13)
        for (sq in 0 until 64) {
            val cls = when {
                plausible && sq == 4 -> SquareContent.WHITE_KING.modelIndex
                plausible && sq == 60 -> SquareContent.BLACK_KING.modelIndex
                !plausible && sq == 12 -> SquareContent.WHITE_PAWN.modelIndex
                else -> SquareContent.EMPTY.modelIndex
            }
            probs[sq * 13 + cls] = conf
        }
        return probs
    }

    private fun meanAbsDiff(a: FloatArray, b: FloatArray): Float {
        var sum = 0.0
        for (i in a.indices) {
            sum += abs(a[i] - b[i])
        }
        return (sum / a.size).toFloat()
    }

    @Test
    fun `refines box to peak Stage 1 offset (dx=+4, dy=-4, sizeDelta=+6) when initial confidence is below 0_93`() = runTest {
        val initialBox = BoardCorners(100, 100, 420, 420)
        val peakBox = BoardBoxRefiner.applyOffset(initialBox, dx = 4, dy = -4, sizeDelta = 6)
        val gray = buildTexturedBoard(boardCorners = peakBox)
        val targetTiles = TileExtractor.extractTiles(gray, peakBox)

        val peakClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                val diff = meanAbsDiff(tilesInput, targetTiles)
                // Confidence peaks at 0.985 when matching targetTiles and drops smoothly with offset
                val conf = (0.985f - diff * 3.5f).coerceIn(0.60f, 0.985f)
                return probsWithUniformConf(conf, plausible = true)
            }
            override fun close() = Unit
        }

        val refined = BoardBoxRefiner.refine(
            gray = gray,
            initialCorners = initialBox,
            initialResult = null,
            classifier = peakClassifier,
            enableStageTwo = false
        )

        assertTrue(refined.report.used)
        assertFalse(refined.report.timedOut)
        assertEquals(4, refined.report.offsetX)
        assertEquals(-4, refined.report.offsetY)
        assertEquals(6, refined.report.sizeDelta)
        assertEquals(peakBox, refined.result!!.corners)
        assertTrue(
            "Expected meanAfter (${refined.report.meanAfter}) > meanBefore (${refined.report.meanBefore})",
            refined.report.meanAfter > refined.report.meanBefore + 0.01f
        )
        assertEquals(0.985f, refined.report.meanAfter, 0.002f)
    }

    @Test
    fun `stage 2 refines +-2 px around stage 1 winner to exact sub-step peak`() {
        val initialBox = BoardCorners(100, 100, 420, 420)
        val stage1WinnerBox = BoardBoxRefiner.applyOffset(initialBox, dx = 4, dy = 0, sizeDelta = 0)
        val peakBox = BoardBoxRefiner.applyOffset(initialBox, dx = 2, dy = -2, sizeDelta = 0)
        val gray = buildTexturedBoard(boardCorners = peakBox)
        val stage1WinnerTiles = TileExtractor.extractTiles(gray, stage1WinnerBox)
        val peakTiles = TileExtractor.extractTiles(gray, peakBox)

        val classifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                val conf = when {
                    meanAbsDiff(tilesInput, peakTiles) < 0.001f -> 0.99f
                    meanAbsDiff(tilesInput, stage1WinnerTiles) < 0.001f -> 0.94f
                    else -> 0.86f
                }
                return probsWithUniformConf(conf, plausible = true)
            }
            override fun close() = Unit
        }

        val refined = BoardBoxRefiner.refine(
            gray = gray,
            initialCorners = initialBox,
            initialResult = null,
            classifier = classifier,
            enableStageTwo = true
        )

        assertEquals(2, refined.report.offsetX)
        assertEquals(-2, refined.report.offsetY)
        assertEquals(0, refined.report.sizeDelta)
        assertEquals(peakBox, refined.result!!.corners)
        assertEquals(0.99f, refined.report.meanAfter, 0.002f)
    }

    @Test
    fun `prefers plausible candidate over higher-confidence implausible candidate`() {
        val initialBox = BoardCorners(100, 100, 420, 420)
        val plausibleBox = BoardBoxRefiner.applyOffset(initialBox, dx = 4, dy = 0, sizeDelta = 0)
        val gray = buildTexturedBoard(boardCorners = plausibleBox)
        val plausibleTiles = TileExtractor.extractTiles(gray, plausibleBox)

        val classifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                val diff = meanAbsDiff(tilesInput, plausibleTiles)
                return if (diff < 0.001f) {
                    probsWithUniformConf(0.92f, plausible = true)
                } else {
                    probsWithUniformConf(0.99f, plausible = false)
                }
            }
            override fun close() = Unit
        }

        val refined = BoardBoxRefiner.refine(
            gray = gray,
            initialCorners = initialBox,
            initialResult = null,
            classifier = classifier,
            enableStageTwo = false
        )

        assertNotNull(refined.result)
        assertTrue(refined.result!!.plausible)
        assertEquals(plausibleBox, refined.result!!.corners)
        assertEquals(0.92f, refined.result!!.meanConfidence, 0.002f)
    }

    @Test
    fun `stops within 700ms budget and returns best candidate evaluated so far`() {
        val initialBox = BoardCorners(100, 100, 420, 420)
        val gray = buildTexturedBoard(boardCorners = initialBox)
        var fakeNowMs = 1_000L
        var calls = 0

        val slowClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                calls++
                fakeNowMs += 100L // 100ms per ONNX call -> max 7 calls in 700ms
                val conf = if (calls == 3) 0.96f else 0.85f
                return probsWithUniformConf(conf, plausible = true)
            }
            override fun close() = Unit
        }

        val refined = BoardBoxRefiner.refine(
            gray = gray,
            initialCorners = initialBox,
            initialResult = null,
            classifier = slowClassifier,
            timeBudgetMs = 700L,
            clockMs = { fakeNowMs }
        )

        assertTrue(refined.report.timedOut)
        assertEquals(7, calls)
        assertEquals(7, refined.report.candidatesEvaluated)
        assertEquals(700L, refined.report.durationMs)
        assertEquals(0.96f, refined.result!!.meanConfidence, 0.002f)
    }

    @Test
    fun `skips refinement when initial locked fast path is already clean, and refines when below 0_93`() = runTest {
        val exactBox = BoardCorners(100, 100, 420, 420)
        val gray = buildTexturedBoard(boardCorners = exactBox)

        // Clean classifier -> 1 single ONNX call, refinement NOT used
        var cleanCalls = 0
        val cleanClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                cleanCalls++
                return probsWithUniformConf(0.97f, plausible = true)
            }
            override fun close() = Unit
        }
        val cleanRecognizer = ChessBoardRecognizer(cleanClassifier)
        val cleanOut = cleanRecognizer.recognizeGrayWithDiagnostics(
            gray = gray,
            lockedCorners = exactBox,
            isManualLock = true
        )
        assertEquals(1, cleanCalls)
        assertFalse(cleanOut.diagnostics.refinement.used)

        // Unclean initial read (0.86 < 0.93) peaking at (+4, 0, 0) -> triggers refinement and recovers
        val shiftedPeak = BoardBoxRefiner.applyOffset(exactBox, dx = 4, dy = 0, sizeDelta = 0)
        val peakTiles = TileExtractor.extractTiles(gray, shiftedPeak)
        val noisyClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                val diff = meanAbsDiff(tilesInput, peakTiles)
                return if (diff < 0.001f) {
                    probsWithUniformConf(0.98f, plausible = true)
                } else {
                    probsWithUniformConf(0.86f, plausible = true)
                }
            }
            override fun close() = Unit
        }
        val noisyRecognizer = ChessBoardRecognizer(noisyClassifier)
        val refinedOut = noisyRecognizer.recognizeGrayWithDiagnostics(
            gray = gray,
            lockedCorners = exactBox,
            isManualLock = true
        )
        assertTrue(refinedOut.diagnostics.refinement.used)
        assertEquals(4, refinedOut.diagnostics.refinement.offsetX)
        assertEquals(0, refinedOut.diagnostics.refinement.offsetY)
        assertEquals(shiftedPeak, refinedOut.result!!.corners)
        assertEquals(0.98f, refinedOut.result!!.meanConfidence, 0.002f)

        // refineCornersForLock also discovers the optimal shifted peak once for lock creation
        val lockRefined = noisyRecognizer.refineCornersForLock(
            gray = gray,
            initialCorners = exactBox,
            ignoreRegions = listOf(BoardIgnoreRegion(0.9f, 0f, 1f, 0.1f))
        )
        assertTrue(lockRefined.report.used)
        assertNotNull(lockRefined.result)
    }
}
