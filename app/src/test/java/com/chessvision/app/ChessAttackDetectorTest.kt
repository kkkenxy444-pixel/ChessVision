package com.chessvision.app

import com.chessvision.app.core.ChessAttackDetector
import com.chessvision.app.core.FenPosition
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChessAttackDetectorTest {

    @Test
    fun `starting position and quiet move after white plays e4 have neither king in check`() {
        val start = FenPosition.STARTING_POSITION
        assertFalse(ChessAttackDetector.isKingInCheck(start.squares, FenPosition.Side.WHITE))
        assertFalse(ChessAttackDetector.isKingInCheck(start.squares, FenPosition.Side.BLACK))

        val afterE4 = FenPosition("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1")
        assertFalse(ChessAttackDetector.isKingInCheck(afterE4.squares, FenPosition.Side.WHITE))
        assertFalse(ChessAttackDetector.isKingInCheck(afterE4.squares, FenPosition.Side.BLACK))
    }

    @Test
    fun `detects checks from queen, rook, bishop, knight, and pawn`() {
        // White queen on h5 checking black king on e8 (f7 pawn removed)
        val queenCheck = FenPosition("rnbqkbnr/ppppp1pp/8/7Q/4P3/8/PPPP1PPP/RNB1KBNR b KQkq - 0 1")
        assertTrue(ChessAttackDetector.isKingInCheck(queenCheck.squares, FenPosition.Side.BLACK))
        assertFalse(ChessAttackDetector.isKingInCheck(queenCheck.squares, FenPosition.Side.WHITE))

        // White rook on e1 checking black king on e8 (open e-file)
        val rookCheck = FenPosition("4k3/8/8/8/8/8/8/4R2K b - - 0 1")
        assertTrue(ChessAttackDetector.isKingInCheck(rookCheck.squares, FenPosition.Side.BLACK))

        // Black bishop on b4 checking white king on e1
        val bishopCheck = FenPosition("4k3/8/8/8/1b6/8/8/4K3 w - - 0 1")
        assertTrue(ChessAttackDetector.isKingInCheck(bishopCheck.squares, FenPosition.Side.WHITE))

        // White knight on f6 checking black king on e8
        val knightCheck = FenPosition("4k3/8/5N2/8/8/8/8/4K3 b - - 0 1")
        assertTrue(ChessAttackDetector.isKingInCheck(knightCheck.squares, FenPosition.Side.BLACK))

        // White pawn on d7 checking black king on e8
        val pawnCheck = FenPosition("4k3/3P4/8/8/8/8/8/4K3 b - - 0 1")
        assertTrue(ChessAttackDetector.isKingInCheck(pawnCheck.squares, FenPosition.Side.BLACK))
    }

    @Test
    fun `blocked sliding ray does not report check`() {
        // Pawn on e7 blocks white rook on e1 from checking black king on e8
        val blocked = FenPosition("4k3/4p3/8/8/8/8/8/4R2K b - - 0 1")
        assertFalse(ChessAttackDetector.isKingInCheck(blocked.squares, FenPosition.Side.BLACK))
    }
}
