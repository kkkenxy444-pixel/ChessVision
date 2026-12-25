package com.chessvision.app

import com.chessvision.app.overlay.BoardVisualFingerprint
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.CachedBoardGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardVisualFingerprintTest {

    private fun rgb(r: Int, g: Int, b: Int): Int {
        return (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    }

    private fun makeChessboardImage(
        width: Int = 800,
        height: Int = 1600,
        board: BoardCorners = BoardCorners(0, 400, 800, 1200)
    ): IntArray {
        val pixels = IntArray(width * height) { rgb(25, 28, 34) }
        val sqW = board.width / 8
        val sqH = board.height / 8
        for (y in board.y0 until board.y1) {
            val row = ((y - board.y0) / sqH).coerceIn(0, 7)
            for (x in board.x0 until board.x1) {
                val col = ((x - board.x0) / sqW).coerceIn(0, 7)
                val light = (row + col) % 2 == 0
                pixels[y * width + x] = if (light) rgb(235, 236, 208) else rgb(119, 149, 86)
            }
        }
        return pixels
    }

    @Test
    fun `identical board frames report unchanged`() {
        val board = BoardCorners(0, 400, 800, 1200)
        val img = makeChessboardImage(board = board)

        val fp1 = BoardVisualFingerprint.extract(800, 1600, board) { x, y -> img[y * 800 + x] }
        val fp2 = BoardVisualFingerprint.extract(800, 1600, board) { x, y -> img[y * 800 + x] }

        assertNotNull(fp1)
        assertNotNull(fp2)
        assertTrue(fp1!!.isBoardRegion)
        assertFalse(BoardVisualFingerprint.hasChanged(fp1, fp2))
    }

    @Test
    fun `clock or UI changes outside board region do not trigger change`() {
        val board = BoardCorners(0, 400, 800, 1200)
        val img1 = makeChessboardImage(board = board)
        val img2 = img1.copyOf()

        // Paint bright clock / banner changes above and below the chessboard
        for (y in 50 until 350) {
            for (x in 100 until 700) {
                img2[y * 800 + x] = rgb(255, 80, 80)
            }
        }
        for (y in 1250 until 1550) {
            for (x in 100 until 700) {
                img2[y * 800 + x] = rgb(80, 200, 255)
            }
        }

        val fp1 = BoardVisualFingerprint.extract(800, 1600, board) { x, y -> img1[y * 800 + x] }
        val fp2 = BoardVisualFingerprint.extract(800, 1600, board) { x, y -> img2[y * 800 + x] }

        assertFalse(BoardVisualFingerprint.hasChanged(fp1, fp2))
    }

    @Test
    fun `piece change on a single board square triggers change`() {
        val board = BoardCorners(0, 400, 800, 1200)
        val img1 = makeChessboardImage(board = board)
        val img2 = img1.copyOf()

        // Draw a dark piece inside square (row=4, col=4) -> y in [800, 900), x in [400, 500)
        for (y in 815 until 885) {
            for (x in 415 until 485) {
                img2[y * 800 + x] = rgb(20, 20, 20)
            }
        }

        val fp1 = BoardVisualFingerprint.extract(800, 1600, board) { x, y -> img1[y * 800 + x] }
        val fp2 = BoardVisualFingerprint.extract(800, 1600, board) { x, y -> img2[y * 800 + x] }

        assertTrue(BoardVisualFingerprint.hasChanged(fp1, fp2))
    }

    @Test
    fun `minor pixel noise below threshold does not trigger false change`() {
        val board = BoardCorners(0, 400, 800, 1200)
        val img1 = makeChessboardImage(board = board)
        val img2 = IntArray(img1.size) { idx ->
            val p = img1[idx]
            val r = (((p ushr 16) and 0xFF) + 2).coerceAtMost(255)
            val g = (((p ushr 8) and 0xFF) - 2).coerceAtLeast(0)
            val b = ((p and 0xFF) + 1).coerceAtMost(255)
            rgb(r, g, b)
        }

        val fp1 = BoardVisualFingerprint.extract(800, 1600, board) { x, y -> img1[y * 800 + x] }
        val fp2 = BoardVisualFingerprint.extract(800, 1600, board) { x, y -> img2[y * 800 + x] }

        assertFalse(BoardVisualFingerprint.hasChanged(fp1, fp2))
    }

    @Test
    fun `full screen fallback ignores status bar changes and catches center app switch`() {
        val img1 = makeChessboardImage()
        val imgStatusBarChanged = img1.copyOf()
        // Change top 5% (status bar clock)
        for (y in 0 until 80) {
            for (x in 0 until 800) {
                imgStatusBarChanged[y * 800 + x] = rgb(255, 255, 255)
            }
        }

        val fp1 = BoardVisualFingerprint.extract(800, 1600, null) { x, y -> img1[y * 800 + x] }
        val fpStatus = BoardVisualFingerprint.extract(800, 1600, null) { x, y ->
            imgStatusBarChanged[y * 800 + x]
        }
        assertNotNull(fp1)
        assertFalse(fp1!!.isBoardRegion)
        assertFalse(BoardVisualFingerprint.hasChanged(fp1, fpStatus))

        // Switch app content in the center of screen
        val imgAppSwitched = IntArray(800 * 1600) { rgb(240, 240, 240) }
        val fpSwitched = BoardVisualFingerprint.extract(800, 1600, null) { x, y ->
            imgAppSwitched[y * 800 + x]
        }
        assertTrue(BoardVisualFingerprint.hasChanged(fp1, fpSwitched))
    }

    @Test
    fun `dimension change or out-of-bounds region is handled safely`() {
        val board = BoardCorners(0, 400, 800, 1200)
        val imgPortrait = makeChessboardImage(width = 800, height = 1600, board = board)
        val imgLandscape = IntArray(1600 * 800) { rgb(100, 120, 140) }

        val fpPortrait = BoardVisualFingerprint.extract(800, 1600, board) { x, y ->
            imgPortrait[y * 800 + x]
        }
        // Out-of-bounds board region in landscape safely falls back to center screen
        val fpLandscape = BoardVisualFingerprint.extract(1600, 800, board) { x, y ->
            imgLandscape[y * 1600 + x]
        }
        assertNotNull(fpLandscape)
        assertFalse(fpLandscape!!.isBoardRegion)
        assertTrue(BoardVisualFingerprint.hasChanged(fpPortrait, fpLandscape))
    }

    @Test
    fun `cached board geometry scales downscaled detection corners across full raw bitmap`() {
        // Simulate 1080x2400 raw bitmap where chessboard occupies full width y in [600, 1680)
        // and detector ran on 540x1200 half-scale frame (corners: 0, 300, 540, 840).
        val rawW = 1080
        val rawH = 2400
        val rawBoard = BoardCorners(0, 600, 1080, 1680)
        val cached = CachedBoardGeometry(
            corners = BoardCorners(0, 300, 540, 840),
            frameWidth = 540,
            frameHeight = 1200
        )

        val img1 = makeChessboardImage(width = rawW, height = rawH, board = rawBoard)
        val imgBottomRightMoved = img1.copyOf()
        // Change bottom-right corner square (row=7, col=7 -> x in [945, 1080), y in [1545, 1680)),
        // which would have been MISSED without proportional scaling!
        for (y in 1560 until 1660) {
            for (x in 960 until 1060) {
                imgBottomRightMoved[y * rawW + x] = rgb(15, 15, 15)
            }
        }

        val fp1 = BoardVisualFingerprint.extractScaled(rawW, rawH, cached) { x, y -> img1[y * rawW + x] }
        val fp2 = BoardVisualFingerprint.extractScaled(rawW, rawH, cached) { x, y ->
            imgBottomRightMoved[y * rawW + x]
        }

        assertNotNull(fp1)
        assertTrue(fp1!!.isBoardRegion)
        assertEquals(rawBoard, fp1.region)
        assertTrue(BoardVisualFingerprint.hasChanged(fp1, fp2))
    }
}
