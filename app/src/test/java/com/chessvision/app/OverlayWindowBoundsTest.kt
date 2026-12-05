package com.chessvision.app

import com.chessvision.app.overlay.OverlayWindowBounds
import com.chessvision.app.overlay.WindowPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayWindowBoundsTest {

    @Test
    fun `clamps floating bubble inside screen bounds`() {
        assertEquals(
            WindowPosition(0, 0),
            OverlayWindowBounds.clampBubblePosition(
                x = -50,
                y = -20,
                bubbleWidth = 120,
                bubbleHeight = 120,
                screenWidth = 1080,
                screenHeight = 2400
            )
        )

        assertEquals(
            WindowPosition(960, 2280),
            OverlayWindowBounds.clampBubblePosition(
                x = 1200,
                y = 2500,
                bubbleWidth = 120,
                bubbleHeight = 120,
                screenWidth = 1080,
                screenHeight = 2400
            )
        )
    }

    @Test
    fun `places quick menu to the left when bubble is on right half and right when on left half`() {
        val rightBubbleMenu = OverlayWindowBounds.computeMenuPosition(
            bubbleX = 940,
            bubbleY = 800,
            bubbleWidth = 120,
            bubbleHeight = 120,
            menuWidth = 360,
            menuHeight = 280,
            screenWidth = 1080,
            screenHeight = 2400,
            marginPx = 20
        )
        assertTrue(rightBubbleMenu.x + 360 <= 940)
        assertEquals(560, rightBubbleMenu.x)
        assertEquals(800, rightBubbleMenu.y)

        val leftBubbleMenu = OverlayWindowBounds.computeMenuPosition(
            bubbleX = 20,
            bubbleY = 2250,
            bubbleWidth = 120,
            bubbleHeight = 120,
            menuWidth = 360,
            menuHeight = 280,
            screenWidth = 1080,
            screenHeight = 2400,
            marginPx = 20
        )
        assertEquals(160, leftBubbleMenu.x)
        assertEquals(2100, leftBubbleMenu.y)
    }
}
