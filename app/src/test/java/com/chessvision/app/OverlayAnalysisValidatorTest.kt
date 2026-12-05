package com.chessvision.app

import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.TurnMode
import com.chessvision.app.overlay.OverlayAnalysisValidator
import com.chessvision.app.overlay.OverlayValidationOutcome
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayAnalysisValidatorTest {

    private fun sampleValidRecognition(): RecognitionResult {
        val fen = FenPosition.SAMPLE_ANALYSIS_POSITION
        return RecognitionResult(
            fen = fen,
            placement = fen.placement,
            squares = fen.squares,
            squareConfidences = FloatArray(64) { 0.96f },
            meanConfidence = 0.96f,
            minConfidence = 0.91f,
            reliable = true,
            plausible = true,
            orientation = BoardOrientation.WHITE_BOTTOM,
            needsReview = false,
            validationIssues = emptyList(),
            corners = BoardCorners(20, 200, 620, 800),
            frameWidth = 720,
            frameHeight = 1600
        )
    }

    @Test
    fun `rejects null recognition when board is not detected`() {
        val outcome = OverlayAnalysisValidator.validate(null)
        assertTrue(outcome is OverlayValidationOutcome.Rejected)
        assertTrue((outcome as OverlayValidationOutcome.Rejected).message.contains("tidak terdeteksi"))
    }

    @Test
    fun `rejects low confidence and needsReview positions cleanly`() {
        val lowConf = sampleValidRecognition().copy(
            reliable = false,
            needsReview = true,
            minConfidence = 0.52f,
            validationIssues = listOf(RecognitionIssue.LOW_CONFIDENCE)
        )
        val outcome = OverlayAnalysisValidator.validate(lowConf)
        assertTrue(outcome is OverlayValidationOutcome.Rejected)
        assertTrue((outcome as OverlayValidationOutcome.Rejected).message.contains("52%"))

        val clipped = sampleValidRecognition().copy(
            reliable = false,
            needsReview = true,
            validationIssues = listOf(RecognitionIssue.CLIPPED_BOARD)
        )
        assertTrue(OverlayAnalysisValidator.validate(clipped) is OverlayValidationOutcome.Rejected)
    }

    @Test
    fun `rejects implausible and empty boards cleanly`() {
        val missingKing = sampleValidRecognition().copy(
            plausible = false,
            reliable = false,
            needsReview = true,
            validationIssues = listOf(RecognitionIssue.MISSING_OR_EXTRA_KING)
        )
        assertTrue(OverlayAnalysisValidator.validate(missingKing) is OverlayValidationOutcome.Rejected)

        val empty = sampleValidRecognition().copy(
            plausible = false,
            reliable = false,
            needsReview = true,
            validationIssues = listOf(RecognitionIssue.EMPTY_BOARD)
        )
        assertTrue(OverlayAnalysisValidator.validate(empty) is OverlayValidationOutcome.Rejected)
    }

    @Test
    fun `accepts valid reliable and plausible recognition`() {
        val valid = sampleValidRecognition()
        val outcome = OverlayAnalysisValidator.validate(valid)
        assertTrue(outcome is OverlayValidationOutcome.Valid)
        assertEquals(valid, (outcome as OverlayValidationOutcome.Valid).recognition)
    }

    @Test
    fun `app settings defaults to automatic turn mode and supports manual overrides`() {
        val defaults = AppSettings()
        assertEquals(TurnMode.AUTO, defaults.turnMode)

        val blackTurn = defaults.copy(turnMode = TurnMode.BLACK)
        assertEquals(TurnMode.BLACK, blackTurn.turnMode)
    }
}
