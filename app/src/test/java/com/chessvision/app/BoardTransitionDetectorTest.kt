package com.chessvision.app

import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import com.chessvision.app.overlay.BoardTransitionDetector
import com.chessvision.app.overlay.BoardTransitionKind
import org.junit.Assert.assertEquals
import org.junit.Test

class BoardTransitionDetectorTest {

    private fun squaresFromFen(fen: String): List<SquareContent> = FenPosition(fen).squares

    @Test
    fun `returns INITIAL_BOARD when previous board is null`() {
        val start = FenPosition.STARTING_POSITION.squares
        assertEquals(
            BoardTransitionKind.INITIAL_BOARD,
            BoardTransitionDetector.classify(null, start)
        )
    }

    @Test
    fun `returns UNCHANGED when board placement is identical`() {
        val start = FenPosition.STARTING_POSITION.squares
        assertEquals(
            BoardTransitionKind.UNCHANGED,
            BoardTransitionDetector.classify(start, start.toList())
        )
    }

    @Test
    fun `detects quiet moves for White and Black`() {
        val start = squaresFromFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        val afterE4 = squaresFromFen("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1")
        val afterE5 = squaresFromFen("rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2")

        assertEquals(
            BoardTransitionKind.WHITE_MOVED,
            BoardTransitionDetector.classify(start, afterE4)
        )
        assertEquals(
            BoardTransitionKind.BLACK_MOVED,
            BoardTransitionDetector.classify(afterE4, afterE5)
        )
    }

    @Test
    fun `detects captures for White and Black`() {
        val beforeCapture = squaresFromFen("rnbqkbnr/ppp1pppp/8/3p4/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2")
        val whiteCaptures = squaresFromFen("rnbqkbnr/ppp1pppp/8/3P4/8/8/PPPP1PPP/RNBQKBNR b KQkq - 0 2")
        val blackRecaptures = squaresFromFen("rnb1kbnr/ppp1pppp/8/3q4/8/8/PPPP1PPP/RNBQKBNR w KQkq - 0 3")

        assertEquals(
            BoardTransitionKind.WHITE_MOVED,
            BoardTransitionDetector.classify(beforeCapture, whiteCaptures)
        )
        assertEquals(
            BoardTransitionKind.BLACK_MOVED,
            BoardTransitionDetector.classify(whiteCaptures, blackRecaptures)
        )
    }

    @Test
    fun `detects quiet and capture promotions for both sides`() {
        val beforeWhiteQuiet = squaresFromFen("4k3/P7/8/8/8/8/8/4K3 w - - 0 1")
        val afterWhiteQuiet = squaresFromFen("Q3k3/8/8/8/8/8/8/4K3 b - - 0 1")

        val beforeWhiteCapture = squaresFromFen("3rk3/4P3/8/8/8/8/8/4K3 w - - 0 1")
        val afterWhiteCapture = squaresFromFen("3Qk3/8/8/8/8/8/8/4K3 b - - 0 1")

        assertEquals(
            BoardTransitionKind.WHITE_MOVED,
            BoardTransitionDetector.classify(beforeWhiteQuiet, afterWhiteQuiet)
        )
        assertEquals(
            BoardTransitionKind.WHITE_MOVED,
            BoardTransitionDetector.classify(beforeWhiteCapture, afterWhiteCapture)
        )

        val beforeBlackPromo = squaresFromFen("4k3/8/8/8/8/8/p7/1R2K3 b - - 0 1")
        val afterBlackCapturePromo = squaresFromFen("4k3/8/8/8/8/8/8/1q2K3 w - - 0 2")
        assertEquals(
            BoardTransitionKind.BLACK_MOVED,
            BoardTransitionDetector.classify(beforeBlackPromo, afterBlackCapturePromo)
        )
    }

    @Test
    fun `detects en passant captures for White and Black`() {
        val beforeWhiteEp = squaresFromFen("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1")
        val afterWhiteEp = squaresFromFen("4k3/8/3P4/8/8/8/8/4K3 b - - 0 1")

        assertEquals(
            BoardTransitionKind.WHITE_MOVED,
            BoardTransitionDetector.classify(beforeWhiteEp, afterWhiteEp)
        )

        val beforeBlackEp = squaresFromFen("4k3/8/8/8/3pP3/8/8/4K3 b - e3 0 1")
        val afterBlackEp = squaresFromFen("4k3/8/8/8/8/4p3/8/4K3 w - - 0 2")

        assertEquals(
            BoardTransitionKind.BLACK_MOVED,
            BoardTransitionDetector.classify(beforeBlackEp, afterBlackEp)
        )
    }

    @Test
    fun `detects kingside and queenside castling for both sides`() {
        val beforeWhiteCastle = squaresFromFen("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1")
        val whiteKingside = squaresFromFen("r3k2r/8/8/8/8/8/8/R4RK1 b kq - 1 1")
        val whiteQueenside = squaresFromFen("r3k2r/8/8/8/8/8/8/2KR3R b kq - 1 1")

        assertEquals(
            BoardTransitionKind.WHITE_MOVED,
            BoardTransitionDetector.classify(beforeWhiteCastle, whiteKingside)
        )
        assertEquals(
            BoardTransitionKind.WHITE_MOVED,
            BoardTransitionDetector.classify(beforeWhiteCastle, whiteQueenside)
        )

        val beforeBlackCastle = squaresFromFen("r3k2r/8/8/8/8/8/8/R4RK1 b kq - 1 1")
        val blackKingside = squaresFromFen("r4rk1/8/8/8/8/8/8/R4RK1 w - - 2 2")
        val blackQueenside = squaresFromFen("2kr3r/8/8/8/8/8/8/R4RK1 w - - 2 2")

        assertEquals(
            BoardTransitionKind.BLACK_MOVED,
            BoardTransitionDetector.classify(beforeBlackCastle, blackKingside)
        )
        assertEquals(
            BoardTransitionKind.BLACK_MOVED,
            BoardTransitionDetector.classify(beforeBlackCastle, blackQueenside)
        )
    }

    @Test
    fun `classifies mid-drag single square vanish or in-place flicker as INCOMPLETE_OR_GLITCH`() {
        val start = FenPosition.STARTING_POSITION.squares
        val midDrag = start.toMutableList().apply {
            // White pawn lifted off e2, not yet placed anywhere
            this[SquareContent.rankFileToIndex(1, 4)] = SquareContent.EMPTY
        }
        val misreadInPlace = start.toMutableList().apply {
            // Single square e2 misread as WHITE_BISHOP
            this[SquareContent.rankFileToIndex(1, 4)] = SquareContent.WHITE_BISHOP
        }

        assertEquals(
            BoardTransitionKind.INCOMPLETE_OR_GLITCH,
            BoardTransitionDetector.classify(start, midDrag)
        )
        assertEquals(
            BoardTransitionKind.INCOMPLETE_OR_GLITCH,
            BoardTransitionDetector.classify(start, misreadInPlace)
        )
    }

    @Test
    fun `classifies fast premove by both sides or board jump as MULTI_MOVE_OR_RESET`() {
        val start = squaresFromFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        val bothMoved = squaresFromFen("rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2")
        val puzzleJump = squaresFromFen("2r2rk1/pp2bppp/2n1pn2/q7/3P4/2NBBN2/PP3PPP/R2Q1RK1 w - - 0 12")

        assertEquals(
            BoardTransitionKind.MULTI_MOVE_OR_RESET,
            BoardTransitionDetector.classify(start, bothMoved)
        )
        assertEquals(
            BoardTransitionKind.MULTI_MOVE_OR_RESET,
            BoardTransitionDetector.classify(start, puzzleJump)
        )
    }

    @Test
    fun `classifies immediate capture plus recapture between scans as MULTI_MOVE_OR_RESET`() {
        val before = squaresFromFen("rnbqkbnr/ppp1pppp/8/3p4/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2")
        val afterExd5Qxd5 = squaresFromFen("rnb1kbnr/ppp1pppp/8/3q4/8/8/PPPP1PPP/RNBQKBNR w KQkq - 0 3")

        assertEquals(
            BoardTransitionKind.MULTI_MOVE_OR_RESET,
            BoardTransitionDetector.classify(before, afterExd5Qxd5)
        )
    }
}
