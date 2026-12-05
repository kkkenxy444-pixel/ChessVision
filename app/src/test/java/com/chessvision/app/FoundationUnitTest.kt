package com.chessvision.app

import com.chessvision.app.capture.CaptureState
import com.chessvision.app.core.FenPosition
import com.chessvision.app.engine.EngineStatus
import org.junit.Assert.assertEquals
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
}
