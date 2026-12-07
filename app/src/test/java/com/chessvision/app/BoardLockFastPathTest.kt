package com.chessvision.app

import com.chessvision.app.core.BoardColorFingerprint
import com.chessvision.app.core.BoardLock
import com.chessvision.app.core.BoardLockMode
import com.chessvision.app.core.SquareContent
import com.chessvision.app.overlay.BoardLockTracker
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.BoardDetector
import com.chessvision.app.recognition.ChessBoardRecognizer
import com.chessvision.app.recognition.GrayImage
import com.chessvision.app.recognition.RecognitionDiagnostics
import com.chessvision.app.recognition.RecognitionPath
import com.chessvision.app.recognition.TileClassifier
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BoardLockFastPathTest {

    private fun probsFor(
        overrides: Map<Int, Pair<SquareContent, Float>> = emptyMap(),
        emptyProb: Float = 0.98f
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

    private fun validKingProbs(
        extraOverrides: Map<Int, Pair<SquareContent, Float>> = emptyMap()
    ): FloatArray {
        val map = LinkedHashMap<Int, Pair<SquareContent, Float>>()
        map[4] = SquareContent.WHITE_KING to 0.97f
        map[60] = SquareContent.BLACK_KING to 0.98f
        map.putAll(extraOverrides)
        return probsFor(overrides = map)
    }

    private fun drawCheckerboard(
        data: FloatArray,
        imgWidth: Int,
        imgHeight: Int,
        x0: Int,
        y0: Int,
        tileSize: Int,
        lightLuma: Float = 225f,
        darkLuma: Float = 105f
    ) {
        val x1 = (x0 + tileSize * 8).coerceAtMost(imgWidth)
        val y1 = (y0 + tileSize * 8).coerceAtMost(imgHeight)
        for (y in y0.coerceAtLeast(0) until y1) {
            val row = (y - y0) / tileSize
            for (x in x0.coerceAtLeast(0) until x1) {
                val col = (x - x0) / tileSize
                val isLight = (row + col) % 2 == 0
                data[y * imgWidth + x] = if (isLight) lightLuma else darkLuma
            }
        }
    }

    private fun fillRect(
        data: FloatArray,
        imgWidth: Int,
        imgHeight: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        luma: Float
    ) {
        val sx0 = x0.coerceAtLeast(0)
        val sy0 = y0.coerceAtLeast(0)
        val sx1 = x1.coerceAtMost(imgWidth)
        val sy1 = y1.coerceAtMost(imgHeight)
        for (y in sy0 until sy1) {
            val rowOffset = y * imgWidth
            for (x in sx0 until sx1) {
                data[rowOffset + x] = luma
            }
        }
    }

    /**
     * Builds a realistic portrait screenshot with an 8x8 chessboard plus distracting UI elements
     * outside the board: Chess.com-style coach speech bubble, bottom action bar, and corner badge.
     */
    private fun buildBoardWithExternalDistractions(): GrayImage {
        val w = 720
        val h = 1280
        val data = FloatArray(w * h) { 38f }

        // Real 8x8 chessboard at (40, 360, 680, 1000), tileSize = 80px
        drawCheckerboard(
            data = data,
            imgWidth = w,
            imgHeight = h,
            x0 = 40,
            y0 = 360,
            tileSize = 80,
            lightLuma = 225f,
            darkLuma = 105f
        )

        // Distraction 1: bright coach speech bubble with alternating high-contrast text rows above board
        fillRect(data, w, h, 30, 100, 690, 320, 245f)
        for (stripe in 0 until 9) {
            val sy = 120 + stripe * 20
            fillRect(data, w, h, 140, sy, 650, sy + 9, 40f)
        }
        // Coach avatar box on left of bubble
        fillRect(data, w, h, 46, 130, 126, 260, 75f)

        // Distraction 2: bottom repeating UI toolbar buttons below board
        for (btn in 0 until 8) {
            val bx = 40 + btn * 80
            fillRect(data, w, h, bx, 1040, bx + 64, 1180, if (btn % 2 == 0) 235f else 60f)
        }

        // Distraction 3: small eye/book badge on outer top-right corner of h8
        fillRect(data, w, h, 658, 360, 680, 382, 250f)

        return GrayImage(data, w, h)
    }

    @Test
    fun `locked fast path snaps within half tile, ignores external distractions, and classifies once`() = runTest {
        val img = buildBoardWithExternalDistractions()
        var classifyCalls = 0
        val stubClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                classifyCalls++
                return validKingProbs(mapOf(12 to (SquareContent.WHITE_PAWN to 0.96f)))
            }
            override fun close() = Unit
        }
        val recognizer = ChessBoardRecognizer(stubClassifier)

        // Slightly offset locked box (+14px X, -12px Y — well inside ±40px = ±1/2 tile)
        val lockedCorners = BoardCorners(x0 = 54, y0 = 348, x1 = 694, y1 = 988)
        val fingerprint = BoardColorFingerprint(lightLuma = 225f, darkLuma = 105f)

        val outcome = recognizer.recognizeGrayWithDiagnostics(
            gray = img,
            lockedCorners = lockedCorners,
            lockedColorFingerprint = fingerprint,
            isManualLock = false
        )

        assertEquals(1, classifyCalls)
        assertEquals(RecognitionPath.LOCKED_FAST_PATH, outcome.diagnostics.path)
        assertEquals(BoardLockMode.AUTO, outcome.diagnostics.lockMode)
        assertFalse(outcome.diagnostics.lockValidationFailed)
        assertFalse(outcome.diagnostics.manualLockFallbackTriggered)
        assertNotNull(outcome.diagnostics.boardness)
        assertTrue("Expected high boardness, got ${outcome.diagnostics.boardness}", outcome.diagnostics.boardness!! > 0.85f)

        val result = outcome.result
        assertNotNull(result)
        assertTrue(result!!.plausible)
        assertEquals("4k3/8/8/8/8/8/4P3/4K3", result.placement)
        assertTrue("x0=${result.corners.x0}", abs(result.corners.x0 - 40) <= 2)
        assertTrue("y0=${result.corners.y0}", abs(result.corners.y0 - 360) <= 2)
        assertTrue("x1=${result.corners.x1}", abs(result.corners.x1 - 680) <= 2)
        assertTrue("y1=${result.corners.y1}", abs(result.corners.y1 - 1000) <= 2)
    }

    @Test
    fun `locked fast path stays on locked board even with a stronger distracting grid elsewhere`() = runTest {
        val w = 1000
        val h = 600
        val data = FloatArray(w * h) { 30f }
        // Target locked board on left (dimmer: 185/95 -> avg ~0.55)
        drawCheckerboard(data, w, h, x0 = 20, y0 = 120, tileSize = 40, lightLuma = 185f, darkLuma = 95f)
        // Larger, higher-contrast distracting grid on right (250/20)
        drawCheckerboard(data, w, h, x0 = 440, y0 = 60, tileSize = 60, lightLuma = 250f, darkLuma = 20f)
        val img = GrayImage(data, w, h)

        var classifyCalls = 0
        val stubClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                classifyCalls++
                return validKingProbs(mapOf(28 to (SquareContent.WHITE_PAWN to 0.96f)))
            }
            override fun close() = Unit
        }
        val recognizer = ChessBoardRecognizer(stubClassifier)

        val outcome = recognizer.recognizeGrayWithDiagnostics(
            gray = img,
            lockedCorners = BoardCorners(x0 = 26, y0 = 114, x1 = 346, y1 = 434),
            lockedColorFingerprint = BoardColorFingerprint(lightLuma = 185f, darkLuma = 95f),
            isManualLock = true
        )

        assertEquals(1, classifyCalls)
        assertEquals(RecognitionPath.LOCKED_FAST_PATH, outcome.diagnostics.path)
        assertNotNull(outcome.result)
        assertTrue("x0=${outcome.result!!.corners.x0}", abs(outcome.result!!.corners.x0 - 20) <= 2)
        assertTrue("y0=${outcome.result!!.corners.y0}", abs(outcome.result!!.corners.y0 - 120) <= 2)
        assertTrue("x1=${outcome.result!!.corners.x1}", abs(outcome.result!!.corners.x1 - 340) <= 2)
        assertTrue("y1=${outcome.result!!.corners.y1}", abs(outcome.result!!.corners.y1 - 440) <= 2)
    }

    @Test
    fun `legacy recognizeGray API remains compatible without lock parameters`() = runTest {
        val img = buildBoardWithExternalDistractions()
        val stubClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray = validKingProbs()
            override fun close() = Unit
        }
        val recognizer = ChessBoardRecognizer(stubClassifier)

        val result = recognizer.recognizeGray(img)
        assertNotNull(result)
        assertTrue(result!!.plausible)
        assertEquals(RecognitionPath.FULL_PIPELINE, result.recognitionPath)
        assertNotNull(result.boardnessScore)
        assertTrue(result.boardnessScore!! > 0.5f)
    }

    @Test
    fun `snapCorners respects explicit maxShiftPx bound`() {
        val w = 400
        val h = 400
        val data = FloatArray(w * h) { 30f }
        drawCheckerboard(data, w, h, x0 = 40, y0 = 40, tileSize = 40, lightLuma = 230f, darkLuma = 90f)
        val img = GrayImage(data, w, h)

        val farBox = BoardCorners(x0 = 66, y0 = 40, x1 = 386, y1 = 360)
        val clamped = BoardDetector.snapCorners(img, farBox, maxShiftPx = 8)
        assertTrue(abs(clamped.x0 - farBox.x0) <= 8)
        assertTrue(abs(clamped.y0 - farBox.y0) <= 8)

        val nearBox = BoardCorners(x0 = 56, y0 = 28, x1 = 376, y1 = 348)
        val halfTile = BoardDetector.lockedSnapMaxShiftPx(nearBox)
        assertEquals(20, halfTile)
        val snapped = BoardDetector.snapCorners(img, nearBox, maxShiftPx = halfTile)
        assertTrue(abs(snapped.x0 - 40) <= 2)
        assertTrue(abs(snapped.y0 - 40) <= 2)
    }

    @Test
    fun `falls back to full pipeline when locked area fails boardness validation`() = runTest {
        val w = 720
        val h = 1280
        val data = FloatArray(w * h) { 45f }
        // Real board at bottom half; top region is uniform gray (no board)
        drawCheckerboard(data, w, h, x0 = 40, y0 = 520, tileSize = 80, lightLuma = 225f, darkLuma = 105f)
        val img = GrayImage(data, w, h)

        val stubClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray = validKingProbs()
            override fun close() = Unit
        }
        val recognizer = ChessBoardRecognizer(stubClassifier)

        val wrongLock = BoardCorners(x0 = 40, y0 = 40, x1 = 440, y1 = 440)
        val outcome = recognizer.recognizeGrayWithDiagnostics(
            gray = img,
            lockedCorners = wrongLock,
            lockedColorFingerprint = BoardColorFingerprint(225f, 105f),
            isManualLock = false
        )

        assertEquals(RecognitionPath.LOCKED_FALLBACK, outcome.diagnostics.path)
        assertTrue(outcome.diagnostics.lockValidationFailed)
        assertFalse(outcome.diagnostics.manualLockFallbackTriggered)
        assertNotNull(outcome.result)
        assertTrue(outcome.result!!.plausible)
        assertTrue("y0=${outcome.result!!.corners.y0}", abs(outcome.result!!.corners.y0 - 520) <= 2)
    }

    @Test
    fun `falls back to full pipeline when color fingerprint does not match`() = runTest {
        val img = buildBoardWithExternalDistractions()
        val stubClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray = validKingProbs()
            override fun close() = Unit
        }
        val recognizer = ChessBoardRecognizer(stubClassifier)

        val outcome = recognizer.recognizeGrayWithDiagnostics(
            gray = img,
            lockedCorners = BoardCorners(40, 360, 680, 1000),
            // Expected dark theme vs actual bright 225/105 board
            lockedColorFingerprint = BoardColorFingerprint(lightLuma = 115f, darkLuma = 45f),
            isManualLock = false
        )

        assertEquals(RecognitionPath.LOCKED_FALLBACK, outcome.diagnostics.path)
        assertTrue(outcome.diagnostics.lockValidationFailed)
        assertNotNull(outcome.result)
        assertTrue(outcome.result!!.plausible)
    }

    @Test
    fun `auto lock releases after two consecutive validation failures and resets streak on success`() {
        val tracker = BoardLockTracker()
        val autoLock = BoardLock.fromPixelCorners(
            corners = BoardCorners(40, 360, 680, 1000),
            frameWidth = 720,
            frameHeight = 1280,
            isManual = false
        )!!
        val failedDiag = RecognitionDiagnostics(
            path = RecognitionPath.LOCKED_FALLBACK,
            boardness = 0.1f,
            lockValidationFailed = true,
            lockMode = BoardLockMode.AUTO,
            frameWidth = 720,
            frameHeight = 1280
        )
        val okDiag = RecognitionDiagnostics(
            path = RecognitionPath.LOCKED_FAST_PATH,
            boardness = 0.95f,
            lockValidationFailed = false,
            lockMode = BoardLockMode.AUTO,
            frameWidth = 720,
            frameHeight = 1280
        )

        // Failure 1 -> keep lock
        val t1 = tracker.onTapCompleted(autoLock, 720, 1280, failedDiag)
        assertFalse(t1.lockChanged)
        assertFalse(t1.autoLockReleased)
        assertEquals(autoLock, t1.nextLock)

        // Success -> reset consecutive failure count
        val t2 = tracker.onTapCompleted(autoLock, 720, 1280, okDiag)
        assertFalse(t2.lockChanged)
        assertEquals(autoLock, t2.nextLock)

        // Failure 1 again -> still keep lock
        val t3 = tracker.onTapCompleted(autoLock, 720, 1280, failedDiag)
        assertFalse(t3.lockChanged)
        assertEquals(autoLock, t3.nextLock)

        // Failure 2 consecutively -> release auto lock
        val t4 = tracker.onTapCompleted(autoLock, 720, 1280, failedDiag)
        assertTrue(t4.lockChanged)
        assertTrue(t4.autoLockReleased)
        assertNull(t4.nextLock)
    }

    @Test
    fun `manual lock tries full pipeline fallback on implausible fast read, keeps lock, and emits warning toast`() = runTest {
        val w = 960
        val h = 520
        val data = FloatArray(w * h) { 30f }
        // Left dimmed board (mean ~0.43) -> classifier returns implausible (missing king)
        drawCheckerboard(data, w, h, x0 = 20, y0 = 100, tileSize = 40, lightLuma = 150f, darkLuma = 70f)
        // Right bright board (mean ~0.68) -> classifier returns valid plausible position
        drawCheckerboard(data, w, h, x0 = 500, y0 = 100, tileSize = 40, lightLuma = 235f, darkLuma = 110f)
        val img = GrayImage(data, w, h)

        val stubClassifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                return if (tilesInput.average() < 0.55) {
                    // Implausible: no kings
                    probsFor(overrides = mapOf(12 to (SquareContent.WHITE_PAWN to 0.96f)))
                } else {
                    validKingProbs()
                }
            }
            override fun close() = Unit
        }
        val recognizer = ChessBoardRecognizer(stubClassifier)

        val manualLockCorners = BoardCorners(20, 100, 340, 420)
        val manualLock = BoardLock.fromPixelCorners(
            corners = manualLockCorners,
            frameWidth = w,
            frameHeight = h,
            isManual = true,
            colorFingerprint = BoardColorFingerprint(lightLuma = 150f, darkLuma = 70f)
        )!!

        val outcome = recognizer.recognizeGrayWithDiagnostics(
            gray = img,
            lockedCorners = manualLockCorners,
            lockedColorFingerprint = manualLock.colorFingerprint,
            isManualLock = true
        )

        assertEquals(RecognitionPath.LOCKED_FALLBACK, outcome.diagnostics.path)
        assertTrue(outcome.diagnostics.lockValidationFailed)
        assertTrue(outcome.diagnostics.manualLockFallbackTriggered)
        assertNotNull(outcome.result)
        assertTrue(outcome.result!!.plausible)
        assertTrue("Expected fallback to right board, x0=${outcome.result!!.corners.x0}", abs(outcome.result!!.corners.x0 - 500) <= 2)

        // Manual lock must never be auto-released even after repeated failures
        val tracker = BoardLockTracker()
        repeat(3) {
            val transition = tracker.onTapCompleted(manualLock, w, h, outcome.diagnostics)
            assertFalse(transition.lockChanged)
            assertFalse(transition.autoLockReleased)
            assertEquals(manualLock, transition.nextLock)
            assertEquals(BoardLockTracker.MANUAL_LOCK_MISMATCH_TOAST, transition.warningToast)
        }
    }
}
