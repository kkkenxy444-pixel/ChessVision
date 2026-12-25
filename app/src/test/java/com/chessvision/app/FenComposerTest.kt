package com.chessvision.app

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenComposer
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import org.junit.Assert.assertEquals
import org.junit.Test

class FenComposerTest {

    private val startPlacement = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"

    @Test
    fun `inferCastling grants and drops rights from king and rook home squares`() {
        assertEquals("KQkq", FenComposer.inferCastling(startPlacement))
        assertEquals("KQq", FenComposer.inferCastling("rnbqkbn1/pppppppp/7r/8/8/8/PPPPPPPP/RNBQKBNR"))
        assertEquals("-", FenComposer.inferCastling("rnbq1bnr/ppppkppp/8/8/8/8/PPPPKPPP/RNBQ1BNR"))
        assertEquals("-", FenComposer.inferCastling("r1bq1rk1/pppp1ppp/2n2n2/2b1p3/2B1P3/2NP1N2/PPP2PPP/R1BQ1RK1"))
    }

    @Test
    fun `composeFen creates valid six-field FEN`() {
        val fen = FenComposer.composeFen(startPlacement, FenPosition.Side.WHITE)
        assertEquals("$startPlacement w KQkq - 0 1", fen.value)

        val noCastle = "rnbq1bnr/ppppkppp/8/8/8/8/PPPPKPPP/RNBQ1BNR"
        val blackTurn = FenComposer.composeFen(noCastle, FenPosition.Side.BLACK)
        assertEquals("$noCastle b - - 0 1", blackTurn.value)
    }

    @Test
    fun `flipPlacement rotates placement 180 degrees and is an involution`() {
        assertEquals(startPlacement, FenComposer.flipPlacement(FenComposer.flipPlacement(startPlacement)))
        assertEquals(
            "RNBKQBNR/PPPPPPPP/8/8/8/8/pppppppp/rnbkqbnr",
            FenComposer.flipPlacement(startPlacement)
        )
    }

    @Test
    fun `resolveOrientation detects white-bottom, black-bottom, and no-pawn fallback`() {
        val (whiteRes, whiteOrient) = FenComposer.resolveOrientation(startPlacement)
        assertEquals(BoardOrientation.WHITE_BOTTOM, whiteOrient)
        assertEquals(startPlacement, whiteRes)

        val blackPovRead = "2K2R2/1P5P/1bPr2P1/4p3/8/7N/pp6/1k6"
        val (blackRes, blackOrient) = FenComposer.resolveOrientation(blackPovRead)
        assertEquals(BoardOrientation.BLACK_BOTTOM, blackOrient)
        assertEquals(FenComposer.flipPlacement(blackPovRead), blackRes)

        val noPawns = "4k3/8/8/8/8/8/8/4K3"
        val (_, noPawnOrient) = FenComposer.resolveOrientation(noPawns)
        assertEquals(BoardOrientation.WHITE_BOTTOM, noPawnOrient)
    }

    @Test
    fun `squaresToPlacement and placementToSquares round-trip all 64 squares`() {
        val squares = FenComposer.placementToSquares(startPlacement)
        assertEquals(64, squares.size)
        assertEquals(SquareContent.WHITE_ROOK, squares[0]) // a1
        assertEquals(SquareContent.WHITE_KING, squares[4]) // e1
        assertEquals(SquareContent.BLACK_KING, squares[60]) // e8
        assertEquals(startPlacement, FenComposer.squaresToPlacement(squares))
    }

    @Test
    fun `composeFen drops castling when king or rook moved and keeps en passant as dash`() {
        // White king on d1 (off e1), rooks still on a1/h1 -> no white castling rights
        val kingOnD1 = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/R2K3R"
        assertEquals("kq", FenComposer.inferCastling(kingOnD1))
        assertEquals("$kingOnD1 w kq - 0 1", FenComposer.composeFen(kingOnD1).value)

        // Rooks off a1/h1 while king is on e1 -> no castling rights
        val rooksMoved = "1r2k1r1/pppppppp/8/8/8/8/PPPPPPPP/1R2K1R1"
        assertEquals("-", FenComposer.inferCastling(rooksMoved))
        assertEquals("$rooksMoved b - - 0 1", FenComposer.composeFen(rooksMoved, FenPosition.Side.BLACK).value)
    }
}
