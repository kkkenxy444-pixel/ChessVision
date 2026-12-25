package com.chessvision.app

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import com.chessvision.app.core.TurnMode
import com.chessvision.app.overlay.AutoOverlayAction
import com.chessvision.app.overlay.AutoOverlayCoordinator
import com.chessvision.app.overlay.AutoRejectionAction
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.RecognitionResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoOverlayCoordinatorTest {

    private fun recognition(
        fenString: String,
        orientation: BoardOrientation = BoardOrientation.WHITE_BOTTOM,
        corners: BoardCorners = BoardCorners(0, 400, 1000, 1400)
    ): RecognitionResult {
        val fen = FenPosition(fenString)
        return RecognitionResult(
            fen = fen,
            placement = fen.placement,
            squares = fen.squares,
            squareConfidences = FloatArray(64) { 0.96f },
            meanConfidence = 0.96f,
            minConfidence = 0.92f,
            reliable = true,
            plausible = true,
            orientation = orientation,
            needsReview = false,
            validationIssues = emptyList(),
            corners = corners,
            frameWidth = 1080,
            frameHeight = 2400
        )
    }

    @Test
    fun `full White game loop continuously analyzes after our move and after opponent move`() {
        val coordinator = AutoOverlayCoordinator()

        val start = recognition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        val afterE4 = recognition("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1")
        val afterE4E5 = recognition("rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2")

        // Initial starting position as White -> Analyze immediately
        val a1 = coordinator.onValidRecognition(start, TurnMode.AUTO, nowMs = 1_000L)
        assertTrue(a1 is AutoOverlayAction.Analyze)
        coordinator.markAnalysisDisplayed(start)
        assertFalse(coordinator.isWaitingForOpponent)

        // Identical frame while White thinks -> KeepExisting (no Stockfish re-run)
        val a2 = coordinator.onValidRecognition(start, TurnMode.AUTO, nowMs = 2_000L)
        assertEquals(AutoOverlayAction.KeepExisting, a2)

        // White plays e2-e4 -> Analyze immediately for White so arrows remain visible while Black thinks!
        val a3 = coordinator.onValidRecognition(afterE4, TurnMode.AUTO, nowMs = 3_000L)
        assertTrue(a3 is AutoOverlayAction.Analyze)
        assertFalse(coordinator.isWaitingForOpponent)
        coordinator.markAnalysisDisplayed(afterE4)

        // Identical frame while Black thinks -> KeepExisting (keeps arrows without re-running Stockfish)
        val a4 = coordinator.onValidRecognition(afterE4, TurnMode.AUTO, nowMs = 4_000L)
        assertEquals(AutoOverlayAction.KeepExisting, a4)

        // Black replies e7-e5 -> Analyze immediately for White on the updated position!
        val a5 = coordinator.onValidRecognition(afterE4E5, TurnMode.AUTO, nowMs = 5_000L)
        assertTrue(a5 is AutoOverlayAction.Analyze)
        assertFalse(coordinator.isWaitingForOpponent)
    }

    @Test
    fun `playing Black in AUTO turn continuously analyzes at start and after every move`() {
        val coordinator = AutoOverlayCoordinator()

        val startBlack = recognition(
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR b KQkq - 0 1",
            orientation = BoardOrientation.BLACK_BOTTOM
        )
        val afterWhiteE4 = recognition(
            "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1",
            orientation = BoardOrientation.BLACK_BOTTOM
        )
        val afterBlackE5 = recognition(
            "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 2",
            orientation = BoardOrientation.BLACK_BOTTOM
        )

        // Starting position as Black -> Analyze immediately for Black
        val a1 = coordinator.onValidRecognition(startBlack, TurnMode.AUTO, nowMs = 1_000L)
        assertTrue(a1 is AutoOverlayAction.Analyze)
        assertFalse(coordinator.isWaitingForOpponent)
        coordinator.markAnalysisDisplayed(startBlack)

        // White plays 1. e4 -> analyze for Black!
        val a2 = coordinator.onValidRecognition(afterWhiteE4, TurnMode.AUTO, nowMs = 2_000L)
        assertTrue(a2 is AutoOverlayAction.Analyze)
        coordinator.markAnalysisDisplayed(afterWhiteE4)
        assertFalse(coordinator.isWaitingForOpponent)

        // Black plays 1... e5 -> still analyzes continuously for Black while waiting for White's move 2
        val a3 = coordinator.onValidRecognition(afterBlackE5, TurnMode.AUTO, nowMs = 3_000L)
        assertTrue(a3 is AutoOverlayAction.Analyze)
        assertFalse(coordinator.isWaitingForOpponent)
    }

    @Test
    fun `fast premove where both sides moved immediately analyzes`() {
        val coordinator = AutoOverlayCoordinator()
        val start = recognition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        val afterE4E5 = recognition("rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2")

        coordinator.onValidRecognition(start, TurnMode.AUTO, nowMs = 1_000L)
        coordinator.markAnalysisDisplayed(start)

        val action = coordinator.onValidRecognition(afterE4E5, TurnMode.AUTO, nowMs = 2_000L)
        assertTrue(action is AutoOverlayAction.Analyze)
        assertFalse(coordinator.isWaitingForOpponent)
    }

    @Test
    fun `mid-drag glitch is ignored without corrupting board history`() {
        val coordinator = AutoOverlayCoordinator()
        val start = recognition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        val midDragSquares = start.squares.toMutableList().apply {
            this[SquareContent.rankFileToIndex(1, 4)] = SquareContent.EMPTY
        }
        val midDrag = start.copy(squares = midDragSquares)
        val afterE4 = recognition("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1")

        coordinator.onValidRecognition(start, TurnMode.AUTO, nowMs = 1_000L)
        coordinator.markAnalysisDisplayed(start)

        // Mid-drag frame -> IgnoreGlitch
        assertEquals(
            AutoOverlayAction.IgnoreGlitch,
            coordinator.onValidRecognition(midDrag, TurnMode.AUTO, nowMs = 1_500L)
        )

        // Pawn lands on e4 -> triggers continuous Analyze for White
        val afterDrop = coordinator.onValidRecognition(afterE4, TurnMode.AUTO, nowMs = 2_000L)
        assertTrue(afterDrop is AutoOverlayAction.Analyze)
        assertFalse(coordinator.isWaitingForOpponent)
    }

    @Test
    fun `takeback immediately re-analyzes reverted position`() {
        val coordinator = AutoOverlayCoordinator()
        val start = recognition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        val afterE4 = recognition("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1")

        coordinator.onValidRecognition(start, TurnMode.AUTO, nowMs = 1_000L)
        coordinator.markAnalysisDisplayed(start)

        // White plays e2-e4 -> Analyze
        assertTrue(
            coordinator.onValidRecognition(afterE4, TurnMode.AUTO, nowMs = 2_000L)
                is AutoOverlayAction.Analyze
        )
        coordinator.markAnalysisDisplayed(afterE4)

        // User undoes e2-e4 -> board reverts to start -> Analyze immediately!
        val undoAction = coordinator.onValidRecognition(start, TurnMode.AUTO, nowMs = 3_000L)
        assertTrue(undoAction is AutoOverlayAction.Analyze)
        assertFalse(coordinator.isWaitingForOpponent)
    }

    @Test
    fun `brief board absence keeps history for promotion popup while long absence resets`() {
        val coordinator = AutoOverlayCoordinator(boardAbsenceExpireMs = 10_000L)
        val beforePromo = recognition("4k3/P7/8/8/8/8/8/4K3 w - - 0 1")
        val afterPromo = recognition("Q3k3/8/8/8/8/8/8/4K3 w - - 0 1")

        coordinator.onValidRecognition(beforePromo, TurnMode.AUTO, nowMs = 1_000L)
        coordinator.markAnalysisDisplayed(beforePromo)

        // Promotion picker covers board for 2 seconds -> clears arrows immediately, keeps history
        val reject = coordinator.onRejectedRecognition(boardDetected = false, nowMs = 2_000L)
        assertEquals(AutoRejectionAction.CLEAR_ARROWS_KEEP_HISTORY, reject)
        assertNull(coordinator.lastConfirmedCorners)

        // Board returns 2 seconds later with promoted queen -> Analyze continuously!
        val afterDialog = coordinator.onValidRecognition(afterPromo, TurnMode.AUTO, nowMs = 4_000L)
        assertTrue(afterDialog is AutoOverlayAction.Analyze)

        // Now user leaves chess app for 12 seconds -> history expires cleanly
        val r1 = coordinator.onRejectedRecognition(boardDetected = false, nowMs = 5_000L)
        assertEquals(AutoRejectionAction.CLEAR_ARROWS_KEEP_HISTORY, r1)
        val r2 = coordinator.onRejectedRecognition(boardDetected = false, nowMs = 16_000L)
        assertEquals(AutoRejectionAction.CLEAR_ARROWS_AND_RESET, r2)
        assertFalse(coordinator.isWaitingForOpponent)

        // Returning to any board starts fresh as INITIAL_BOARD -> Analyze
        val backAction = coordinator.onValidRecognition(afterPromo, TurnMode.AUTO, nowMs = 17_000L)
        assertTrue(backAction is AutoOverlayAction.Analyze)
    }

    @Test
    fun `transient low confidence keeps arrows once then clears on consecutive failure`() {
        val coordinator = AutoOverlayCoordinator(consecutiveRejectClearThreshold = 2)
        val start = recognition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")

        coordinator.onValidRecognition(start, TurnMode.AUTO, nowMs = 1_000L)
        coordinator.markAnalysisDisplayed(start)

        assertEquals(
            AutoRejectionAction.KEEP_EXISTING,
            coordinator.onRejectedRecognition(boardDetected = true, nowMs = 2_000L)
        )
        assertEquals(
            AutoRejectionAction.CLEAR_ARROWS_KEEP_HISTORY,
            coordinator.onRejectedRecognition(boardDetected = true, nowMs = 3_000L)
        )
    }

    @Test
    fun `orientation change resets history cleanly and manual tap forces re-analysis`() {
        val coordinator = AutoOverlayCoordinator()
        val startWhite = recognition(
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
            orientation = BoardOrientation.WHITE_BOTTOM
        )
        val afterE4White = recognition(
            "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1",
            orientation = BoardOrientation.WHITE_BOTTOM
        )

        coordinator.onValidRecognition(startWhite, TurnMode.AUTO, nowMs = 1_000L)
        coordinator.markAnalysisDisplayed(startWhite)
        assertTrue(
            coordinator.onValidRecognition(afterE4White, TurnMode.AUTO, nowMs = 2_000L)
                is AutoOverlayAction.Analyze
        )
        coordinator.markAnalysisDisplayed(afterE4White)
        assertEquals(
            AutoOverlayAction.KeepExisting,
            coordinator.onValidRecognition(afterE4White, TurnMode.AUTO, nowMs = 2_500L)
        )

        // Manual tap forces re-analysis even on unchanged board
        coordinator.onManualTapStarted()
        assertTrue(
            coordinator.onValidRecognition(afterE4White, TurnMode.AUTO, nowMs = 3_000L)
                is AutoOverlayAction.Analyze
        )
        coordinator.markAnalysisDisplayed(afterE4White)

        // New game as Black (flipped orientation) resets history cleanly
        val midGameBlack = recognition(
            "rnbqkbnr/pppp1ppp/8/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R b KQkq - 1 2",
            orientation = BoardOrientation.BLACK_BOTTOM
        )
        val flipped = coordinator.onValidRecognition(midGameBlack, TurnMode.AUTO, nowMs = 5_000L)
        assertTrue(flipped is AutoOverlayAction.Analyze)
        assertEquals(BoardOrientation.BLACK_BOTTOM, coordinator.lastConfirmedOrientation)
    }
}
