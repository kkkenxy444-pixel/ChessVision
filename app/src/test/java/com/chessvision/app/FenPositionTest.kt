package com.chessvision.app

import com.chessvision.app.core.FenPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FenPositionTest {

    @Test
    fun `valid starting and sample FENs are accepted`() {
        val start = FenPosition.parsePlayable(FenPosition.STARTING_POSITION.value)
        assertEquals(FenPosition.Side.WHITE, start.sideToMove)

        val sample = FenPosition.parsePlayable(FenPosition.SAMPLE_ANALYSIS_POSITION.value)
        assertEquals(FenPosition.Side.WHITE, sample.sideToMove)

        val blackEp = FenPosition.parsePlayable("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1")
        assertEquals(FenPosition.Side.BLACK, blackEp.sideToMove)
    }

    @Test
    fun `invalid FENs are rejected`() {
        val invalidInputs = listOf(
            "",
            "   ",
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0", // missing field
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP w KQkq - 0 1", // 7 ranks
            "rnbqkbnr/pppppppp/7/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", // rank sum 7
            "rnbqkbnr/pppppppp/44/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", // consecutive digits
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNX w KQkq - 0 1", // invalid piece X
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR x KQkq - 0 1", // invalid color
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w qK - 0 1", // bad castling order
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq e3 0 1", // ep rank mismatch
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - -1 1", // negative halfmove
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 0" // zero fullmove
        )

        for (bad in invalidInputs) {
            assertFalse("Expected invalid FEN: $bad", FenPosition.isValid(bad))
        }
    }

    @Test
    fun `parsePlayable rejects board without kings`() {
        assertTrue(FenPosition.isValid(FenPosition.EMPTY_BOARD.value))
        assertThrows(IllegalArgumentException::class.java) {
            FenPosition.parsePlayable(FenPosition.EMPTY_BOARD.value)
        }
    }
}
