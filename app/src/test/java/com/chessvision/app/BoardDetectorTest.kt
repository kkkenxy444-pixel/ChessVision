package com.chessvision.app

import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.BoardDetector
import com.chessvision.app.recognition.GrayImage
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BoardDetectorTest {

    private fun loadGoldenGray(): GrayImage {
        val bytes = javaClass.classLoader!!
            .getResourceAsStream("fixtures/example-gray.u8.bin")!!
            .use { it.readBytes() }
        val width = 606
        val height = 548
        val data = FloatArray(width * height) { i -> (bytes[i].toInt() and 0xFF).toFloat() }
        return GrayImage(data, width, height)
    }

    private fun buildSyntheticCheckerboard(
        width: Int = 400,
        height: Int = 400,
        boardX0: Int = 40,
        boardY0: Int = 40,
        tileSize: Int = 40
    ): GrayImage {
        val data = FloatArray(width * height) { 30f }
        val boardX1 = boardX0 + tileSize * 8
        val boardY1 = boardY0 + tileSize * 8
        for (y in boardY0 until boardY1) {
            val row = (y - boardY0) / tileSize
            for (x in boardX0 until boardX1) {
                val col = (x - boardX0) / tileSize
                val isLight = (row + col) % 2 == 0
                data[y * width + x] = if (isLight) 230f else 90f
            }
        }
        return GrayImage(data, width, height)
    }

    @Test
    fun `detects reference corners on golden Fenshot screenshot`() {
        val corners = BoardDetector.findChessboardCorners(loadGoldenGray())
        assertNotNull(corners)
        // example-meta.json expected corners: [30, 14, 542, 526]
        assertTrue("x0=${corners!!.x0}", abs(corners.x0 - 30) <= 2)
        assertTrue("y0=${corners.y0}", abs(corners.y0 - 14) <= 2)
        assertTrue("x1=${corners.x1}", abs(corners.x1 - 542) <= 2)
        assertTrue("y1=${corners.y1}", abs(corners.y1 - 526) <= 2)
    }

    @Test
    fun `detects synthetic 8x8 digital checkerboard and scores high boardness`() {
        val img = buildSyntheticCheckerboard()
        val corners = BoardDetector.findChessboardCorners(img)
        assertNotNull(corners)
        assertTrue(abs(corners!!.x0 - 40) <= 2)
        assertTrue(abs(corners.y0 - 40) <= 2)
        assertTrue(abs(corners.x1 - 360) <= 2)
        assertTrue(abs(corners.y1 - 360) <= 2)

        val score = BoardDetector.boardness(img, corners)
        assertTrue("Expected high boardness, got $score", score > 0.9f)
    }

    @Test
    fun `snapCorners recovers exact alignment from slightly shifted box`() {
        val img = buildSyntheticCheckerboard()
        val shifted = BoardCorners(45, 36, 365, 356)
        val snapped = BoardDetector.snapCorners(img, shifted)
        assertTrue(abs(snapped.x0 - 40) <= 2)
        assertTrue(abs(snapped.y0 - 40) <= 2)
    }

    @Test
    fun `returns null on uniform or tiny images`() {
        val uniform = GrayImage(FloatArray(400 * 400) { 90f }, 400, 400)
        assertNull(BoardDetector.findChessboardCorners(uniform))

        val tiny = GrayImage(FloatArray(16 * 16), 16, 16)
        assertNull(BoardDetector.findChessboardCorners(tiny))
    }
}
