package com.chessvision.app

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.TurnMode
import com.chessvision.app.overlay.OverlayTurnResolver
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.RecognitionResult
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayTurnResolverTest {

    private fun sampleRecognition(
        orientation: BoardOrientation,
        fenSide: FenPosition.Side = FenPosition.Side.WHITE
    ): RecognitionResult {
        val baseFen = if (fenSide == FenPosition.Side.WHITE) {
            FenPosition.SAMPLE_ANALYSIS_POSITION
        } else {
            FenPosition("r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R b KQkq - 0 1")
        }
        return RecognitionResult(
            fen = baseFen,
            placement = baseFen.placement,
            squares = baseFen.squares,
            squareConfidences = FloatArray(64) { 0.95f },
            meanConfidence = 0.95f,
            minConfidence = 0.92f,
            reliable = true,
            plausible = true,
            orientation = orientation,
            needsReview = false,
            validationIssues = emptyList(),
            corners = BoardCorners(0, 0, 400, 400),
            frameWidth = 400,
            frameHeight = 400
        )
    }

    @Test
    fun `auto turn mode picks bottom side from detected orientation`() {
        assertEquals(
            FenPosition.Side.WHITE,
            OverlayTurnResolver.resolveSide(TurnMode.AUTO, BoardOrientation.WHITE_BOTTOM)
        )
        assertEquals(
            FenPosition.Side.BLACK,
            OverlayTurnResolver.resolveSide(TurnMode.AUTO, BoardOrientation.BLACK_BOTTOM)
        )
    }

    @Test
    fun `manual turn modes override detected orientation`() {
        assertEquals(
            FenPosition.Side.WHITE,
            OverlayTurnResolver.resolveSide(TurnMode.WHITE, BoardOrientation.BLACK_BOTTOM)
        )
        assertEquals(
            FenPosition.Side.BLACK,
            OverlayTurnResolver.resolveSide(TurnMode.BLACK, BoardOrientation.WHITE_BOTTOM)
        )
    }

    @Test
    fun `applyTurn recomposes FEN side after orientation is resolved`() {
        val blackBottomRecognizedAsWhite = sampleRecognition(
            orientation = BoardOrientation.BLACK_BOTTOM,
            fenSide = FenPosition.Side.WHITE
        )
        val autoApplied = OverlayTurnResolver.applyTurn(blackBottomRecognizedAsWhite, TurnMode.AUTO)
        assertEquals(FenPosition.Side.BLACK, autoApplied.fen.sideToMove)

        val manualOverride = OverlayTurnResolver.applyTurn(blackBottomRecognizedAsWhite, TurnMode.WHITE)
        assertEquals(FenPosition.Side.WHITE, manualOverride.fen.sideToMove)
    }

    @Test
    fun `formats readable turn labels for toast and bubble`() {
        assertEquals(
            "Giliran: Hitam (Otomatis)",
            OverlayTurnResolver.formatTurnLabel(FenPosition.Side.BLACK, TurnMode.AUTO)
        )
        assertEquals(
            "Giliran: Putih",
            OverlayTurnResolver.formatTurnLabel(FenPosition.Side.WHITE, TurnMode.WHITE)
        )
    }
}
