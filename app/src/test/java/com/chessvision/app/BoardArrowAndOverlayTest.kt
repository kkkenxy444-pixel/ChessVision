package com.chessvision.app

import com.chessvision.app.core.BoardArrowGeometry
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.BoardRectF
import com.chessvision.app.core.SquareContent
import com.chessvision.app.overlay.OverlayArrowPolygonBuilder
import com.chessvision.app.overlay.OverlayArrowUnblender
import com.chessvision.app.overlay.OverlayVisualStyle
import com.chessvision.app.recognition.BoardCorners
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class BoardArrowAndOverlayTest {

    @Test
    fun `parseUciMove parses standard and promotion moves and rejects invalid tokens`() {
        val e2e4 = BoardArrowGeometry.parseUciMove("e2e4")
        assertNotNull(e2e4)
        assertEquals(SquareContent.rankFileToIndex(1, 4), e2e4!!.fromIndex)
        assertEquals(SquareContent.rankFileToIndex(3, 4), e2e4.toIndex)
        assertNull(e2e4.promotion)
        assertEquals("e2→e4", e2e4.formatted())

        val promo = BoardArrowGeometry.parseUciMove("a7a8q")
        assertNotNull(promo)
        assertEquals('q', promo!!.promotion)
        assertEquals("a7→a8=Q", promo.formatted())

        assertNull(BoardArrowGeometry.parseUciMove("(none)"))
        assertNull(BoardArrowGeometry.parseUciMove("0000"))
        assertNull(BoardArrowGeometry.parseUciMove("e2e2"))
        assertNull(BoardArrowGeometry.parseUciMove("z9a1"))
        assertNull(BoardArrowGeometry.parseUciMove(null))
    }

    @Test
    fun `squareCenterNormalized mirrors coordinates accurately between white and black bottom`() {
        val a1 = SquareContent.rankFileToIndex(0, 0)
        val whiteBottomA1 = BoardArrowGeometry.squareCenterNormalized(a1, BoardOrientation.WHITE_BOTTOM)
        assertEquals(0.5f / 8f, whiteBottomA1.x, 1e-5f)
        assertEquals(7.5f / 8f, whiteBottomA1.y, 1e-5f)

        val blackBottomA1 = BoardArrowGeometry.squareCenterNormalized(a1, BoardOrientation.BLACK_BOTTOM)
        assertEquals(7.5f / 8f, blackBottomA1.x, 1e-5f)
        assertEquals(0.5f / 8f, blackBottomA1.y, 1e-5f)
    }

    @Test
    fun `mapCornersToTarget scales capture coordinates to display space and builds 7 arrow vertices`() {
        val corners = BoardCorners(x0 = 40, y0 = 200, x1 = 440, y1 = 600)
        val mapped = BoardArrowGeometry.mapCornersToTarget(
            corners = corners,
            frameWidth = 480,
            frameHeight = 960,
            targetWidth = 1080,
            targetHeight = 2160,
            offsetX = 0f,
            offsetY = 60f
        )
        assertNotNull(mapped)
        assertEquals(90f, mapped!!.left, 0.01f)
        assertEquals(390f, mapped.top, 0.01f)
        assertEquals(990f, mapped.right, 0.01f)
        assertEquals(1290f, mapped.bottom, 0.01f)

        val move = BoardArrowGeometry.parseUciMove("e2e4")!!
        val vertices = OverlayArrowPolygonBuilder.buildForMove(move, BoardOrientation.WHITE_BOTTOM, mapped)
        assertEquals(7, vertices.size)
    }

    @Test
    fun `unblendRegionPixels accurately recovers underlying board pixels when overlay arrow is present`() {
        val alphaInt = OverlayVisualStyle.ARROW_ALPHA_INT
        val alpha = alphaInt / 255f
        val invAlpha = 1f - alpha

        val originalBg = intArrayOf(
            packArgb(255, 240, 217, 181), // light square
            packArgb(255, 181, 136, 99),  // dark square
            packArgb(255, 35, 35, 35),    // dark piece pixel
            packArgb(255, 245, 245, 245), // white piece pixel
            packArgb(255, 120, 150, 110)  // untouched outside mask
        )

        val mask = intArrayOf(
            (alphaInt shl 24) or (OverlayVisualStyle.ARROW_RED shl 16) or (OverlayVisualStyle.ARROW_GREEN shl 8) or OverlayVisualStyle.ARROW_BLUE,
            (alphaInt shl 24) or (OverlayVisualStyle.ARROW_RED shl 16) or (OverlayVisualStyle.ARROW_GREEN shl 8) or OverlayVisualStyle.ARROW_BLUE,
            (alphaInt shl 24) or (OverlayVisualStyle.ARROW_RED shl 16) or (OverlayVisualStyle.ARROW_GREEN shl 8) or OverlayVisualStyle.ARROW_BLUE,
            (alphaInt shl 24) or (OverlayVisualStyle.ARROW_RED shl 16) or (OverlayVisualStyle.ARROW_GREEN shl 8) or OverlayVisualStyle.ARROW_BLUE,
            0 // outside arrow
        )

        // Simulate Android SRC_OVER compositing
        val screen = IntArray(originalBg.size) { i ->
            val mA = (mask[i] ushr 24) and 0xFF
            if (mA == 0) {
                originalBg[i]
            } else {
                val r = (originalBg[i] ushr 16) and 0xFF
                val g = (originalBg[i] ushr 8) and 0xFF
                val b = originalBg[i] and 0xFF
                val cr = (alpha * OverlayVisualStyle.ARROW_RED + invAlpha * r).roundToInt().coerceIn(0, 255)
                val cg = (alpha * OverlayVisualStyle.ARROW_GREEN + invAlpha * g).roundToInt().coerceIn(0, 255)
                val cb = (alpha * OverlayVisualStyle.ARROW_BLUE + invAlpha * b).roundToInt().coerceIn(0, 255)
                packArgb(255, cr, cg, cb)
            }
        }

        val applied = OverlayArrowUnblender.unblendRegionPixels(screen, mask)
        assertTrue(applied)

        for (i in originalBg.indices) {
            assertTrue(abs(((screen[i] ushr 16) and 0xFF) - ((originalBg[i] ushr 16) and 0xFF)) <= 2)
            assertTrue(abs(((screen[i] ushr 8) and 0xFF) - ((originalBg[i] ushr 8) and 0xFF)) <= 2)
            assertTrue(abs((screen[i] and 0xFF) - (originalBg[i] and 0xFF)) <= 2)
        }
    }

    @Test
    fun `unblendRegionPixels leaves frame untouched when arrow was not yet composited`() {
        val alphaInt = OverlayVisualStyle.ARROW_ALPHA_INT
        val darkSquare = packArgb(255, 60, 45, 35) // green channel 45 is way below alpha * 197 (~108)
        val screen = IntArray(10) { darkSquare }
        val original = screen.copyOf()
        val mask = IntArray(10) { OverlayVisualStyle.ARROW_ARGB }

        val applied = OverlayArrowUnblender.unblendRegionPixels(screen, mask)
        assertFalse(applied)
        assertTrue(screen.contentEquals(original))
        assertEquals(alphaInt, OverlayVisualStyle.ARROW_ALPHA_INT)
    }

    private fun packArgb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
}
