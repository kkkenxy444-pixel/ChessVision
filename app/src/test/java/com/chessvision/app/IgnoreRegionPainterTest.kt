package com.chessvision.app

import com.chessvision.app.core.BoardColorFingerprint
import com.chessvision.app.core.BoardIgnoreRegion
import com.chessvision.app.core.BoardLock
import com.chessvision.app.core.SquareContent
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.BoardIgnoreRegionPainter
import com.chessvision.app.recognition.ChessBoardRecognizer
import com.chessvision.app.recognition.GrayImage
import com.chessvision.app.recognition.TileClassifier
import com.chessvision.app.recognition.TileExtractor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IgnoreRegionPainterTest {

    private fun buildCleanBoard(
        width: Int = 400,
        height: Int = 400,
        x0: Int = 40,
        y0: Int = 40,
        tileSize: Int = 40,
        lightLuma: Float = 230f,
        darkLuma: Float = 90f
    ): GrayImage {
        val data = FloatArray(width * height) { 30f }
        for (y in y0 until (y0 + tileSize * 8)) {
            val row = (y - y0) / tileSize
            for (x in x0 until (x0 + tileSize * 8)) {
                val col = (x - x0) / tileSize
                data[y * width + x] = if ((row + col) % 2 == 0) lightLuma else darkLuma
            }
        }
        return GrayImage(data, width, height)
    }

    private fun fillRect(
        data: FloatArray,
        width: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        luma: Float
    ) {
        for (y in y0 until y1) {
            val rowOffset = y * width
            for (x in x0 until x1) {
                data[rowOffset + x] = luma
            }
        }
    }

    @Test
    fun `painting badge on empty h8 square restores tile identical to clean empty square without mutating original`() {
        val clean = buildCleanBoard(tileSize = 40, lightLuma = 230f, darkLuma = 90f)
        val corners = BoardCorners(40, 40, 360, 360) // 320x320, tileSize = 40px

        // h8 is top-right square (r=0, c=7) -> dark square (90f), x in 320..360, y in 40..80
        val pollutedData = clean.data.copyOf()
        // Spectator eye badge in top-right quadrant of h8: x in 340..360, y in 40..60 (bright white 250f)
        fillRect(pollutedData, clean.width, 340, 40, 360, 60, 250f)
        val originalPollutedSnapshot = pollutedData.copyOf()
        val polluted = GrayImage(pollutedData, clean.width, clean.height)

        // Ignore region covering the badge in board-relative fractions: x=[300/320..320/320], y=[0..20/320]
        val badgeRegion = BoardIgnoreRegion(
            leftFrac = 300f / 320f,
            topFrac = 0f,
            rightFrac = 1f,
            bottomFrac = 20f / 320f
        )

        val painted = BoardIgnoreRegionPainter.paintIgnoreRegions(
            gray = polluted,
            corners = corners,
            ignoreRegions = listOf(badgeRegion)
        )

        // Original frame must NOT be mutated
        assertArrayEquals(originalPollutedSnapshot, polluted.data, 0f)

        // Extracted tiles from painted image must match clean empty board identically
        val cleanTiles = TileExtractor.extractTiles(clean, corners)
        val paintedTiles = TileExtractor.extractTiles(painted.image, corners)
        assertArrayEquals(cleanTiles, paintedTiles, 1e-4f)

        // 25% coverage <= 60% -> h8 (visual index 63) is NOT flagged unreliable
        assertTrue(painted.unreliableVisualSquares.isEmpty())
    }

    @Test
    fun `region spanning two adjacent squares paints each square with its own background color`() {
        val clean = buildCleanBoard(tileSize = 40, lightLuma = 230f, darkLuma = 90f)
        val corners = BoardCorners(40, 40, 360, 360)

        // Region spanning g8 (r=0, c=6, LIGHT 230f, x=280..320) and h8 (r=0, c=7, DARK 90f, x=320..360)
        // Badge occupies x=304..336, y=40..56 (straddling the boundary x=320)
        val pollutedData = clean.data.copyOf()
        fillRect(pollutedData, clean.width, 304, 40, 336, 56, 15f)
        val polluted = GrayImage(pollutedData, clean.width, clean.height)

        val crossRegion = BoardIgnoreRegion(
            leftFrac = (304f - 40f) / 320f,
            topFrac = 0f,
            rightFrac = (336f - 40f) / 320f,
            bottomFrac = 16f / 320f
        )

        val painted = BoardIgnoreRegionPainter.paintIgnoreRegions(
            gray = polluted,
            corners = corners,
            ignoreRegions = listOf(crossRegion)
        )

        // Pixel inside g8 slice (x=310, y=48) painted light (230f); h8 slice (x=328, y=48) painted dark (90f)
        assertEquals(230f, painted.image.data[48 * clean.width + 310], 0.5f)
        assertEquals(90f, painted.image.data[48 * clean.width + 328], 0.5f)

        // Full tile tensor matches clean board identically
        val cleanTiles = TileExtractor.extractTiles(clean, corners)
        val paintedTiles = TileExtractor.extractTiles(painted.image, corners)
        assertArrayEquals(cleanTiles, paintedTiles, 1e-4f)
    }

    @Test
    fun `falls back to median outside pixels when fewer than 2 corners remain and flags unreliable over 60 percent`() {
        val clean = buildCleanBoard(tileSize = 40, lightLuma = 230f, darkLuma = 90f)
        val corners = BoardCorners(40, 40, 360, 360)

        // Cover 75% of h8 (x=320..360, y=40..70 -> 30 of 40 rows = 75% > 60%, covers top 2 corners + middle;
        // also leave bottom strip y=70..80 untouched -> covers 3 of 4 corners if we cover x=320..360, y=40..70 plus bottom-right)
        val pollutedData = clean.data.copyOf()
        fillRect(pollutedData, clean.width, 320, 40, 360, 72, 245f) // 32/40 rows = 80% of h8 (covers all 4 corner patches at 0.16 and 0.84? 0.84*40=33.6 -> y=74 untouched)
        fillRect(pollutedData, clean.width, 340, 72, 360, 80, 245f) // covers bottom-right corner too -> only bottom-left corner untouched (<2 corners!)
        val polluted = GrayImage(pollutedData, clean.width, clean.height)

        val r1 = BoardIgnoreRegion(leftFrac = 280f / 320f, topFrac = 0f, rightFrac = 1f, bottomFrac = 32f / 320f)
        val r2 = BoardIgnoreRegion(leftFrac = 300f / 320f, topFrac = 32f / 320f, rightFrac = 1f, bottomFrac = 40f / 320f)

        val painted = BoardIgnoreRegionPainter.paintIgnoreRegions(
            gray = polluted,
            corners = corners,
            ignoreRegions = listOf(r1, r2)
        )

        // Coverage = (40*32 + 20*8) / 1600 = 1440/1600 = 90% > 60% -> h8 (visual index 63) flagged unreliable!
        assertTrue(63 in painted.unreliableVisualSquares)
        // Painted area still recovered h8's dark luma (90f) from the remaining outside pixels
        assertEquals(90f, painted.image.data[50 * clean.width + 335], 0.5f)
    }

    @Test
    fun `board lock serializes up to 3 ignore regions, keeps v1 compatibility, and clears on unlock`() {
        val regions = listOf(
            BoardIgnoreRegion(0.875f, 0f, 1f, 0.08f),
            BoardIgnoreRegion(0f, 0f, 0.1f, 0.1f),
            BoardIgnoreRegion(0.5f, 0.9f, 0.6f, 1f)
        )
        val lock = BoardLock.fromPixelCorners(
            corners = BoardCorners(40, 320, 680, 960),
            frameWidth = 720,
            frameHeight = 1600,
            isManual = true,
            colorFingerprint = BoardColorFingerprint(228f, 108f),
            ignoreRegions = regions
        )!!
        assertEquals(3, lock.ignoreRegions.size)

        val encoded = lock.serialize()
        val decoded = BoardLock.deserialize(encoded)
        assertNotNull(decoded)
        assertEquals(lock, decoded)
        assertEquals(regions, decoded!!.ignoreRegions)

        // Caps at MAX_IGNORE_REGIONS (3) when more than 3 passed to factory
        val capped = BoardLock.fromPixelCorners(
            corners = BoardCorners(40, 320, 680, 960),
            frameWidth = 720,
            frameHeight = 1600,
            isManual = true,
            ignoreRegions = regions + BoardIgnoreRegion(0.2f, 0.2f, 0.3f, 0.3f)
        )!!
        assertEquals(BoardIgnoreRegion.MAX_IGNORE_REGIONS, capped.ignoreRegions.size)

        // Rejects serialized v2 with > 3 regions
        val tooMany = "v2|0.1|0.2|0.9|0.8|720|1600|true|||" +
            "0.0,0.0,0.1,0.1;0.1,0.1,0.2,0.2;0.2,0.2,0.3,0.3;0.3,0.3,0.4,0.4"
        assertNull(BoardLock.deserialize(tooMany))

        // Backward compatible with v1 (no ignoreRegions field)
        val v1Decoded = BoardLock.deserialize("v1|0.1|0.2|0.9|0.8|720|1600|false||")
        assertNotNull(v1Decoded)
        assertTrue(v1Decoded!!.ignoreRegions.isEmpty())
    }

    @Test
    fun `recognizer applies ignore regions before tile extraction on fast path and full pipeline`() = runTest {
        val clean = buildCleanBoard(tileSize = 40, lightLuma = 230f, darkLuma = 90f)
        val corners = BoardCorners(40, 40, 360, 360)
        val pollutedData = clean.data.copyOf()
        // Bright badge on h8 (x=340..360, y=40..60)
        fillRect(pollutedData, clean.width, 340, 40, 360, 60, 255f)
        val polluted = GrayImage(pollutedData, clean.width, clean.height)

        val badgeRegion = BoardIgnoreRegion(300f / 320f, 0f, 1f, 20f / 320f)
        val cleanH8Tile = TileExtractor.extractTiles(clean, corners)
            .copyOfRange(63 * TileExtractor.TILE_INPUT_SIZE, 64 * TileExtractor.TILE_INPUT_SIZE)

        var seenCleanH8 = false
        val classifier = object : TileClassifier {
            override fun isReady(): Boolean = true
            override fun classifyTiles(tilesInput: FloatArray): FloatArray {
                val h8Tile = tilesInput.copyOfRange(
                    63 * TileExtractor.TILE_INPUT_SIZE,
                    64 * TileExtractor.TILE_INPUT_SIZE
                )
                val maxDiff = h8Tile.indices.maxOf { kotlin.math.abs(h8Tile[it] - cleanH8Tile[it]) }
                if (maxDiff < 0.02f) {
                    seenCleanH8 = true
                }
                val probs = FloatArray(64 * 13)
                for (sq in 0 until 64) {
                    val cls = when (sq) {
                        4 -> SquareContent.WHITE_KING.modelIndex
                        60 -> SquareContent.BLACK_KING.modelIndex
                        else -> SquareContent.EMPTY.modelIndex
                    }
                    probs[sq * 13 + cls] = 0.96f
                }
                return probs
            }
            override fun close() = Unit
        }
        val recognizer = ChessBoardRecognizer(classifier)

        // Fast path with manual lock
        seenCleanH8 = false
        val fastOut = recognizer.recognizeGrayWithDiagnostics(
            gray = polluted,
            lockedCorners = corners,
            isManualLock = true,
            ignoreRegions = listOf(badgeRegion)
        )
        assertNotNull(fastOut.result)
        assertTrue("Expected ignore region painted before TileExtractor on fast path", seenCleanH8)

        // Full pipeline path (no lock, ignoreRegions passed)
        seenCleanH8 = false
        val fullOut = recognizer.recognizeGrayWithDiagnostics(
            gray = polluted,
            lockedCorners = null,
            ignoreRegions = listOf(badgeRegion)
        )
        assertNotNull(fullOut.result)
        assertTrue("Expected ignore region painted before TileExtractor on full pipeline", seenCleanH8)
    }
}
