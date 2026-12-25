package com.chessvision.app

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.overlay.BoardCoordinateMapper
import com.chessvision.app.recognition.BoardCorners
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardCoordinateMapperTest {

    private val corners = BoardCorners(x0 = 40, y0 = 320, x1 = 680, y1 = 960) // 640x640 -> 80px/sq
    private val frameWidth = 720
    private val frameHeight = 1600
    private val screenWidth = 1080
    private val screenHeight = 2400 // 1.5x scale from captured frame

    @Test
    fun `maps corners and e2 accurately for white at bottom with frame scaling`() {
        // a1: col=0, row=7 -> frame (40 + 0.5*80, 320 + 7.5*80) = (80, 920) -> screen (120, 1380)
        val a1 = BoardCoordinateMapper.squareCenterToScreen(
            square = "a1",
            corners = corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            orientation = BoardOrientation.WHITE_BOTTOM,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )!!
        assertEquals(120f, a1.x, 0.01f)
        assertEquals(1380f, a1.y, 0.01f)

        // h8: col=7, row=0 -> frame (40 + 7.5*80, 320 + 0.5*80) = (640, 360) -> screen (960, 540)
        val h8 = BoardCoordinateMapper.squareCenterToScreen(
            square = "h8",
            corners = corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            orientation = BoardOrientation.WHITE_BOTTOM,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )!!
        assertEquals(960f, h8.x, 0.01f)
        assertEquals(540f, h8.y, 0.01f)

        // e2: file=4, rank=1 -> col=4, row=6 -> frame (40 + 4.5*80, 320 + 6.5*80) = (400, 840) -> screen (600, 1260)
        val e2 = BoardCoordinateMapper.squareCenterToScreen(
            square = "e2",
            corners = corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            orientation = BoardOrientation.WHITE_BOTTOM,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )!!
        assertEquals(600f, e2.x, 0.01f)
        assertEquals(1260f, e2.y, 0.01f)
    }

    @Test
    fun `maps squares accurately when black is at bottom`() {
        // a1: col=7, row=0 -> frame (640, 360) -> screen (960, 540)
        val a1 = BoardCoordinateMapper.squareCenterToScreen(
            square = "a1",
            corners = corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            orientation = BoardOrientation.BLACK_BOTTOM,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )!!
        assertEquals(960f, a1.x, 0.01f)
        assertEquals(540f, a1.y, 0.01f)

        // h8: col=0, row=7 -> frame (80, 920) -> screen (120, 1380)
        val h8 = BoardCoordinateMapper.squareCenterToScreen(
            square = "h8",
            corners = corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            orientation = BoardOrientation.BLACK_BOTTOM,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )!!
        assertEquals(120f, h8.x, 0.01f)
        assertEquals(1380f, h8.y, 0.01f)

        // e2: file=4, rank=1 -> col=3, row=1 -> frame (40 + 3.5*80, 320 + 1.5*80) = (320, 440) -> screen (480, 660)
        val e2 = BoardCoordinateMapper.squareCenterToScreen(
            square = "e2",
            corners = corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            orientation = BoardOrientation.BLACK_BOTTOM,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )!!
        assertEquals(480f, e2.x, 0.01f)
        assertEquals(660f, e2.y, 0.01f)
    }

    @Test
    fun `computes scaled square size and knight L-shape elbow`() {
        // 80px/sq * 1.5 = 120px/sq
        val sqSize = BoardCoordinateMapper.squareSizeOnScreen(
            corners = corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )
        assertEquals(120f, sqSize, 0.01f)

        assertTrue(BoardCoordinateMapper.isKnightMove("g1", "f3"))
        assertTrue(BoardCoordinateMapper.isKnightMove("b1", "d2"))
        assertFalse(BoardCoordinateMapper.isKnightMove("e2", "e4"))

        val g1 = BoardCoordinateMapper.squareCenterToScreen("g1", corners, frameWidth, frameHeight, BoardOrientation.WHITE_BOTTOM, screenWidth, screenHeight)!!
        val f3 = BoardCoordinateMapper.squareCenterToScreen("f3", corners, frameWidth, frameHeight, BoardOrientation.WHITE_BOTTOM, screenWidth, screenHeight)!!
        val g3 = BoardCoordinateMapper.squareCenterToScreen("g3", corners, frameWidth, frameHeight, BoardOrientation.WHITE_BOTTOM, screenWidth, screenHeight)!!

        val elbow = BoardCoordinateMapper.knightElbowPoint("g1", "f3", g1, f3)
        assertNotNull(elbow)
        assertEquals(g3.x, elbow!!.x, 0.01f)
        assertEquals(g3.y, elbow.y, 0.01f)

        assertNull(BoardCoordinateMapper.knightElbowPoint("e2", "e4", g1, f3))
    }

    @Test
    fun `returns null for invalid square names or degenerate dimensions`() {
        assertNull(BoardCoordinateMapper.parseSquare(""))
        assertNull(BoardCoordinateMapper.parseSquare("e9"))
        assertNull(BoardCoordinateMapper.parseSquare("i4"))
        assertNull(BoardCoordinateMapper.parseSquare("e24"))

        assertNull(
            BoardCoordinateMapper.squareCenterToScreen(
                square = "z1",
                corners = corners,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                orientation = BoardOrientation.WHITE_BOTTOM,
                screenWidth = screenWidth,
                screenHeight = screenHeight
            )
        )
        assertNull(
            BoardCoordinateMapper.squareCenterToScreen(
                square = "e2",
                corners = BoardCorners(100, 100, 100, 500),
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                orientation = BoardOrientation.WHITE_BOTTOM,
                screenWidth = screenWidth,
                screenHeight = screenHeight
            )
        )
        assertNull(
            BoardCoordinateMapper.squareCenterToScreen(
                square = "e2",
                corners = corners,
                frameWidth = 0,
                frameHeight = frameHeight,
                orientation = BoardOrientation.WHITE_BOTTOM,
                screenWidth = screenWidth,
                screenHeight = screenHeight
            )
        )
    }
}
