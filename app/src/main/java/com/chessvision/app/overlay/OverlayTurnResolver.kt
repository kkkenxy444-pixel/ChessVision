package com.chessvision.app.overlay

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenComposer
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.TurnMode
import com.chessvision.app.recognition.RecognitionResult

/**
 * Resolves the side to move after board orientation has been detected from an image.
 */
object OverlayTurnResolver {

    fun resolveSide(turnMode: TurnMode, orientation: BoardOrientation): FenPosition.Side {
        return turnMode.resolveSide(orientation)
    }

    /**
     * Ensures [RecognitionResult.fen] carries the side to move resolved from [turnMode]
     * and the detected [RecognitionResult.orientation].
     */
    fun applyTurn(
        recognition: RecognitionResult,
        turnMode: TurnMode
    ): RecognitionResult {
        val resolvedSide = resolveSide(turnMode, recognition.orientation)
        if (recognition.fen.sideToMove == resolvedSide) {
            return recognition
        }
        return recognition.copy(
            fen = FenComposer.composeFen(recognition.placement, resolvedSide)
        )
    }

    fun formatTurnLabel(side: FenPosition.Side, turnMode: TurnMode): String {
        val sideLabel = if (side == FenPosition.Side.WHITE) "Putih" else "Hitam"
        return if (turnMode == TurnMode.AUTO) {
            "Giliran: $sideLabel (Otomatis)"
        } else {
            "Giliran: $sideLabel"
        }
    }
}
