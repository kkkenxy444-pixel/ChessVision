package com.chessvision.app

import com.chessvision.app.capture.CapturePermissionState
import com.chessvision.app.capture.CaptureState
import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.FenPosition
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.ui.ChessVisionUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class FoundationUnitTest {

    @Test
    fun `empty board fen matches standard 8x8 empty notation`() {
        assertEquals("8/8/8/8/8/8/8/8 w - - 0 1", FenPosition.EMPTY_BOARD.value)
    }

    @Test
    fun `blank fen throws illegal argument exception`() {
        assertThrows(IllegalArgumentException::class.java) {
            FenPosition("   ")
        }
    }

    @Test
    fun `initial engine and capture states are offline and idle`() {
        assertEquals(EngineStatus.OFFLINE, EngineStatus.entries.first())
        assertEquals(CaptureState.IDLE, CaptureState.entries.first())
    }

    @Test
    fun `home ui state defaults expose engine, capture, overlay, and settings cleanly`() {
        val state = ChessVisionUiState()
        assertEquals(CaptureState.IDLE, state.captureState)
        assertEquals(CapturePermissionState.NOT_REQUESTED, state.permissionState)
        assertEquals(EngineStatus.OFFLINE, state.engineStatus)
        assertNull(state.captureError)
        assertNull(state.engineError)
        assertNull(state.modelError)
        assertFalse(state.hasOverlayPermission)
        assertFalse(state.isOverlayActive)
        assertEquals(AppSettings(), state.settings)
    }
}
