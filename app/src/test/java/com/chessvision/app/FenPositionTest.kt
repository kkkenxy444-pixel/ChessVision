package com.chessvision.app

import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FenPositionTest {

    @Test
    fun `parses all six fields and 64 squares from valid FENs`() {
        val start = FenPosition.parsePlayable(FenPosition.STARTING_POSITION.value)
        assertEquals("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR", start.placement)
        assertEquals(FenPosition.Side.WHITE, start.sideToMove)
        assertEquals("KQkq", start.castlingRights)
        assertEquals("-", start.enPassantSquare)
        assertEquals(0, start.halfmoveClock)
        assertEquals(1, start.fullmoveNumber)
        assertEquals(64, start.squares.size)
        assertEquals(SquareContent.WHITE_ROOK, start.squareAt("a1"))
        assertEquals(SquareContent.WHITE_KING, start.squareAt("e1"))
        assertEquals(SquareContent.BLACK_KING, start.squareAt("e8"))
        assertEquals(SquareContent.EMPTY, start.squareAt("e4"))
        assertTrue(start.hasConsistentCastlingRights())
        assertTrue(start.isPlausibleForChess())

        val blackEp = FenPosition.parsePlayable("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1")
        assertEquals(FenPosition.Side.BLACK, blackEp.sideToMove)
        assertEquals("e3", blackEp.enPassantSquare)
        assertEquals(SquareContent.WHITE_PAWN, blackEp.squareAt("e4"))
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
            "rnbqkbnr/pppppppp/8/8/4P3/4N3/PPPP1PPP/RNBQKB1R b KQkq e3 0 1", // occupied ep square
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - -1 1", // negative halfmove
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 0" // zero fullmove
        )

        for (bad in invalidInputs) {
            assertFalse("Expected invalid FEN: $bad", FenPosition.isValid(bad))
        }
    }

    @Test
    fun `parsePlayable and plausibility detect missing kings, back-rank pawns, and castling mismatch`() {
        assertTrue(FenPosition.isValid(FenPosition.EMPTY_BOARD.value))
        assertThrows(IllegalArgumentException::class.java) {
            FenPosition.parsePlayable(FenPosition.EMPTY_BOARD.value)
        }

        val pawnRank1 = FenPosition("4k3/8/8/8/8/8/8/P3K3 w - - 0 1")
        assertFalse(pawnRank1.hasNoBackRankPawns())
        assertFalse(pawnRank1.isPlausibleForChess())

        val badCastle = FenPosition("rnbqkbn1/pppppppp/7r/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        assertFalse(badCastle.hasConsistentCastlingRights())
    }
}
