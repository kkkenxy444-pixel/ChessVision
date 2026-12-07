package com.chessvision.app

import com.chessvision.app.overlay.OverlayCaptureVisibilityHelper
import com.chessvision.app.overlay.OverlayVisibilityTarget
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayCaptureVisibilityTest {

    private class FakeOverlayVisibilityTarget : OverlayVisibilityTarget {
        override var isBubbleVisible: Boolean = true
        override var isQuickMenuVisible: Boolean = true
        override var isMenuBackdropVisible: Boolean = true
        override var isArrowsVisible: Boolean = true
    }

    @Test
    fun `hides all overlay surfaces before capture and restores bubble, menu, and backdrop`() {
        val target = FakeOverlayVisibilityTarget()
        var bubbleDuringCapture = true
        var menuDuringCapture = true
        var backdropDuringCapture = true
        var arrowsDuringCapture = true

        OverlayCaptureVisibilityHelper.withOverlaysHiddenForCapture(target) {
            bubbleDuringCapture = target.isBubbleVisible
            menuDuringCapture = target.isQuickMenuVisible
            backdropDuringCapture = target.isMenuBackdropVisible
            arrowsDuringCapture = target.isArrowsVisible
        }

        assertFalse(bubbleDuringCapture)
        assertFalse(menuDuringCapture)
        assertFalse(backdropDuringCapture)
        assertFalse(arrowsDuringCapture)

        assertTrue(target.isBubbleVisible)
        assertTrue(target.isQuickMenuVisible)
        assertTrue(target.isMenuBackdropVisible)
    }

    @Test
    fun `restores overlay visibility in finally even when capture throws`() {
        val target = FakeOverlayVisibilityTarget()

        try {
            OverlayCaptureVisibilityHelper.withOverlaysHiddenForCapture(target) {
                assertFalse(target.isBubbleVisible)
                assertFalse(target.isQuickMenuVisible)
                assertFalse(target.isMenuBackdropVisible)
                throw IllegalStateException("Simulated capture failure")
            }
        } catch (_: IllegalStateException) {
        }

        assertTrue(target.isBubbleVisible)
        assertTrue(target.isQuickMenuVisible)
        assertTrue(target.isMenuBackdropVisible)
    }
}
