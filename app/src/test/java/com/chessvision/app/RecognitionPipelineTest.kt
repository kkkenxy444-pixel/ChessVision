package com.chessvision.app

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenComposer
import com.chessvision.app.core.OrientationMode
import com.chessvision.app.core.SquareContent
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.CachedBoardGeometry
import com.chessvision.app.recognition.ChessBoardRecognizer
import com.chessvision.app.recognition.GrayImage
import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionPostProcessor
import com.chessvision.app.recognition.TileClassifier
import com.chessvision.app.recognition.TileExtractor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionPipelineTest {

    private fun probsFor(
        overrides: Map<Int, Pair<SquareContent, Float>> = emptyMap(),
        emptyProb: Float = 0.99f
    ): FloatArray {
        val probs = FloatArray(64 * 13)
        for (sq in 0 until 64) {
            val override = overrides[sq]
            if (override != null) {
                probs[sq * 13 + override.first.modelIndex] = override.second
            } else {
                probs[sq * 13 + SquareContent.EMPTY.modelIndex] = emptyProb
            }
        }
        return probs
    }

    private fun loadGoldenGray(): GrayImage {
        val bytes = javaClass.classLoader!!
            .getResourceAsStream("fixtures/example-gray.u8.bin")!!
            .use { it.readBytes() }
        return GrayImage(
            data = FloatArray(606 * 548) { i -> (bytes[i].toInt() and 0xFF).toFloat() },
            width = 606,
            height = 548
        )
    }

    @Test
    fun `probsToTilePrediction decodes all 13 classes and computes confidence metrics`() {
        val probs = probsFor(
            overrides = mapOf(
                4 to (SquareContent.WHITE_KING to 0.95f),   // e1
                60 to (SquareContent.BLACK_KING to 0.90f),  // e8
                12 to (SquareContent.WHITE_PAWN to 0.40f)   // e2
            ),
            emptyProb = 0.80f
        )
        val pred = RecognitionPostProcessor.probsToTilePrediction(probs)
        assertEquals("4k3/8/8/8/8/8/4P3/4K3", pred.placement)
        assertEquals(64, pred.squares.size)
        assertEquals(SquareContent.WHITE_KING, pred.squares[4])
        assertEquals(SquareContent.BLACK_KING, pred.squares[60])
        assertEquals(0.40f, pred.minConfidence, 1e-5f)
        val expectedMean = (0.95f + 0.90f + 0.40f + 61 * 0.80f) / 64f
        assertEquals(expectedMean, pred.meanConfidence, 1e-5f)
    }

    @Test
    fun `buildRecognitionResult flags low confidence, contested, and implausible reads`() {
        val lowConfPred = RecognitionPostProcessor.probsToTilePrediction(
            probsFor(
                overrides = mapOf(
                    4 to (SquareContent.WHITE_KING to 0.92f),
                    60 to (SquareContent.BLACK_KING to 0.55f)
                )
            )
        )
        val lowConfResult = RecognitionPostProcessor.buildRecognitionResult(
            prediction = lowConfPred,
            corners = BoardCorners(0, 0, 400, 400),
            frameWidth = 400,
            frameHeight = 400,
            contested = false
        )
        assertTrue(lowConfResult.plausible)
        assertFalse(lowConfResult.reliable)
        assertTrue(lowConfResult.needsReview)
        assertTrue(RecognitionIssue.LOW_CONFIDENCE in lowConfResult.validationIssues)

        val kinglessPred = RecognitionPostProcessor.probsToTilePrediction(
            probsFor(
                overrides = mapOf(
                    12 to (SquareContent.WHITE_PAWN to 0.99f)
                )
            )
        )
        val kinglessResult = RecognitionPostProcessor.buildRecognitionResult(
            prediction = kinglessPred,
            corners = BoardCorners(0, 0, 400, 400),
            frameWidth = 400,
            frameHeight = 400,
            contested = false
        )
        assertFalse(kinglessResult.plausible)
        assertTrue(kinglessResult.needsReview)
        assertTrue(RecognitionIssue.MISSING_OR_EXTRA_KING in kinglessResult.validationIssues)
    }

    @Test
    fun `buildRecognitionResult flips squares and confidences when orientation is BLACK_BOTTOM`() {
        // Black-POV capture: white king on e8 (index 60), white pawn on d7 (index 51),
        // black king on e1 (index 4), black pawn on e2 (index 12)
        val pred = RecognitionPostProcessor.probsToTilePrediction(
            probsFor(
                overrides = mapOf(
                    60 to (SquareContent.WHITE_KING to 0.91f),
                    51 to (SquareContent.WHITE_PAWN to 0.85f),
                    4 to (SquareContent.BLACK_KING to 0.93f),
                    12 to (SquareContent.BLACK_PAWN to 0.88f)
                )
            )
        )
        val result = RecognitionPostProcessor.buildRecognitionResult(
            prediction = pred,
            corners = BoardCorners(0, 0, 400, 400),
            frameWidth = 400,
            frameHeight = 400,
            contested = false
        )
        assertEquals(BoardOrientation.BLACK_BOTTOM, result.orientation)
        // After 180-degree rotation: white king lands on d1 (index 3), white pawn on e2 (index 12),
        // black king on d8 (index 59), black pawn on d7 (index 51).
        assertEquals(SquareContent.WHITE_KING, result.squares[3])
        assertEquals(0.91f, result.squareConfidences[3], 1e-5f)
        assertEquals(SquareContent.BLACK_KING, result.squares[59])
        assertEquals(0.93f, result.squareConfidences[59], 1e-5f)
        assertEquals(result.placement, FenComposer.squaresToPlacement(result.squares))
    }

    @Test
    fun `recognizer returns null when no board exists without calling classifier`() = runTest {
        var calls = 0
        val stubClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                calls++
                return probsFor()
            }
            override fun close() = Unit
        }
        val recognizer = ChessBoardRecognizer(stubClassifier)
        val emptyImg = GrayImage(FloatArray(300 * 300) { 100f }, 300, 300)
        assertNull(recognizer.recognizeGray(emptyImg))
        assertEquals(0, calls)
    }

    @Test
    fun `recognizer masks implausible strong board and finds real second board on later pass`() = runTest {
        val g = loadGoldenGray()
        val combinedW = g.width * 2
        val combinedData = FloatArray(combinedW * g.height)
        for (y in 0 until g.height) {
            for (x in 0 until g.width) {
                val px = g.data[y * g.width + x]
                // Left board dimmed to 0.45x (mean tile ~0.31); right board full brightness (~0.68)
                combinedData[y * combinedW + x] = px * 0.45f
                combinedData[y * combinedW + g.width + x] = px
            }
        }
        val combined = GrayImage(combinedData, combinedW, g.height)

        // Bright right board reads as kingless scatter (mean >= 0.5f); dimmed left board reads valid
        val stubClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                val meanIntensity = tilesInput.average()
                return if (meanIntensity >= 0.5) {
                    probsFor(overrides = mapOf(10 to (SquareContent.WHITE_PAWN to 0.96f)))
                } else {
                    probsFor(
                        overrides = mapOf(
                            4 to (SquareContent.WHITE_KING to 0.97f),
                            60 to (SquareContent.BLACK_KING to 0.98f)
                        )
                    )
                }
            }
            override fun close() = Unit
        }

        val recognizer = ChessBoardRecognizer(stubClassifier)
        val result = recognizer.recognizeGray(combined)
        assertNotNull(result)
        assertTrue(result!!.plausible)
        assertTrue(result.reliable)
        assertEquals("4k3/8/8/8/8/8/8/4K3", result.placement)
        assertEquals("4k3/8/8/8/8/8/8/4K3 w - - 0 1", result.fen.value)
    }

    @Test
    fun `buildRecognitionResult flags contested alignment, back-rank pawn, and excessive pieces`() {
        val validPred = RecognitionPostProcessor.probsToTilePrediction(
            probsFor(
                overrides = mapOf(
                    4 to (SquareContent.WHITE_KING to 0.95f),
                    60 to (SquareContent.BLACK_KING to 0.95f),
                    12 to (SquareContent.WHITE_PAWN to 0.95f)
                ),
                emptyProb = 0.95f
            )
        )
        val contestedResult = RecognitionPostProcessor.buildRecognitionResult(
            prediction = validPred,
            corners = BoardCorners(0, 0, 400, 400),
            frameWidth = 400,
            frameHeight = 400,
            contested = true
        )
        assertTrue(contestedResult.plausible)
        assertFalse(contestedResult.reliable)
        assertTrue(contestedResult.needsReview)
        assertTrue(RecognitionIssue.CONTESTED_ALIGNMENT in contestedResult.validationIssues)

        val backRankPawnPred = RecognitionPostProcessor.probsToTilePrediction(
            probsFor(
                overrides = mapOf(
                    4 to (SquareContent.WHITE_KING to 0.95f),
                    60 to (SquareContent.BLACK_KING to 0.95f),
                    0 to (SquareContent.WHITE_PAWN to 0.95f) // pawn on a1
                )
            )
        )
        val backRankResult = RecognitionPostProcessor.buildRecognitionResult(
            prediction = backRankPawnPred,
            corners = BoardCorners(0, 0, 400, 400),
            frameWidth = 400,
            frameHeight = 400,
            contested = false
        )
        assertFalse(backRankResult.plausible)
        assertTrue(backRankResult.needsReview)
        assertTrue(RecognitionIssue.PAWN_ON_BACK_RANK in backRankResult.validationIssues)

        val excessiveOverrides = mutableMapOf(
            4 to (SquareContent.WHITE_KING to 0.95f),
            60 to (SquareContent.BLACK_KING to 0.95f)
        )
        for (sq in 8..23) {
            excessiveOverrides[sq] = SquareContent.WHITE_PAWN to 0.95f
        }
        val excessiveResult = RecognitionPostProcessor.buildRecognitionResult(
            prediction = RecognitionPostProcessor.probsToTilePrediction(probsFor(overrides = excessiveOverrides)),
            corners = BoardCorners(0, 0, 400, 400),
            frameWidth = 400,
            frameHeight = 400,
            contested = false
        )
        assertFalse(excessiveResult.plausible)
        assertTrue(RecognitionIssue.EXCESSIVE_PIECES in excessiveResult.validationIssues)
    }

    @Test
    fun `detects clipped board, respects manual orientation mode, and supports manual flip`() {
        val pred = RecognitionPostProcessor.probsToTilePrediction(
            probsFor(
                overrides = mapOf(
                    4 to (SquareContent.WHITE_KING to 0.96f),
                    60 to (SquareContent.BLACK_KING to 0.96f),
                    12 to (SquareContent.WHITE_PAWN to 0.94f),
                    52 to (SquareContent.BLACK_PAWN to 0.94f)
                ),
                emptyProb = 0.95f
            )
        )

        val clipped = RecognitionPostProcessor.buildRecognitionResult(
            prediction = pred,
            corners = BoardCorners(-12, 10, 390, 410),
            frameWidth = 400,
            frameHeight = 400,
            contested = false
        )
        assertFalse(clipped.reliable)
        assertTrue(clipped.needsReview)
        assertTrue(RecognitionIssue.CLIPPED_BOARD in clipped.validationIssues)

        val manualBlack = RecognitionPostProcessor.buildRecognitionResult(
            prediction = pred,
            corners = BoardCorners(10, 10, 390, 390),
            frameWidth = 400,
            frameHeight = 400,
            contested = false,
            orientationMode = OrientationMode.MANUAL_BLACK
        )
        assertEquals(BoardOrientation.BLACK_BOTTOM, manualBlack.orientation)
        assertEquals(SquareContent.WHITE_KING, manualBlack.squares[59])

        val flippedBack = RecognitionPostProcessor.flipResultOrientation(manualBlack)
        assertEquals(BoardOrientation.WHITE_BOTTOM, flippedBack.orientation)
        assertEquals(SquareContent.WHITE_KING, flippedBack.squares[4])
    }

    @Test
    fun `fast-path recognizeGrayWithHint runs single classifier pass and falls back cleanly on bad hint`() = runTest {
        val g = loadGoldenGray()
        val validCorners = BoardCorners(30, 14, 542, 526)

        var calls = 0
        val stubClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                calls++
                return probsFor(
                    overrides = mapOf(
                        4 to (SquareContent.WHITE_KING to 0.97f),
                        60 to (SquareContent.BLACK_KING to 0.96f),
                        12 to (SquareContent.WHITE_PAWN to 0.95f)
                    )
                )
            }
            override fun close() = Unit
        }
        val recognizer = ChessBoardRecognizer(stubClassifier)

        // Valid cached corners -> single ONNX pass, skips BoardDetector entirely
        val fast = recognizer.recognizeGrayWithHint(g, validCorners)
        assertNotNull(fast)
        assertTrue(fast!!.reliable)
        assertTrue(fast.plausible)
        assertEquals(1, calls)
        assertEquals(validCorners, fast.corners)

        // Bad hint pointing to non-board uniform corner -> fails boardness, falls back to full detector
        calls = 0
        val badHint = BoardCorners(0, 0, 64, 64)
        val fallback = recognizer.recognizeGrayWithHint(g, badHint)
        assertNotNull(fallback)
        assertTrue(fallback!!.reliable)
        assertTrue(calls >= 1)
        assertTrue(kotlin.math.abs(fallback.corners.x0 - 30) <= 3)
    }

    @Test
    fun `cached board geometry validates compatibility and extracts 256x256 tiles cleanly`() {
        val geom = CachedBoardGeometry(
            corners = BoardCorners(0, 300, 540, 840),
            frameWidth = 540,
            frameHeight = 1200
        )
        assertTrue(geom.isCompatibleWithFrame(1080, 2400))
        assertEquals(BoardCorners(0, 600, 1080, 1680), geom.scaleToFrame(1080, 2400))
        // Landscape frame is incompatible with portrait cached geometry
        assertFalse(geom.isCompatibleWithFrame(2400, 1080))

        val board256 = GrayImage(
            data = FloatArray(TileExtractor.BOARD_PX * TileExtractor.BOARD_PX) { idx ->
                ((idx % 256).toFloat())
            },
            width = TileExtractor.BOARD_PX,
            height = TileExtractor.BOARD_PX
        )
        val fastTiles = TileExtractor.extractTilesFromBoard256(board256)
        assertEquals(TileExtractor.MODEL_INPUT_FLOATS, fastTiles.size)
        assertEquals(0f, fastTiles[0], 1e-6f)
    }
}
