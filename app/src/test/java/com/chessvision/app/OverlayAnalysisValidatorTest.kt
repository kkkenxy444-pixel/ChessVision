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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `app settings defaults to automatic turn and automatic overlay mode`() {
        val defaults = AppSettings()
        assertEquals(TurnMode.AUTO, defaults.turnMode)
        assertTrue(defaults.autoAnalysisEnabled)

        val blackTurn = defaults.copy(turnMode = TurnMode.BLACK, autoAnalysisEnabled = false)
        assertEquals(TurnMode.BLACK, blackTurn.turnMode)
        assertFalse(blackTurn.autoAnalysisEnabled)
    }

    @Test
    fun `rejected outcome distinguishes missing board from detected invalid board`() {
        val missing = OverlayAnalysisValidator.validate(null) as OverlayValidationOutcome.Rejected
        assertFalse(missing.boardDetected)

        val empty = OverlayAnalysisValidator.validate(
            sampleValidRecognition().copy(
                plausible = false,
                reliable = false,
                needsReview = true,
                validationIssues = listOf(RecognitionIssue.EMPTY_BOARD)
            )
        ) as OverlayValidationOutcome.Rejected
        assertFalse(empty.boardDetected)

        val lowConf = OverlayAnalysisValidator.validate(
            sampleValidRecognition().copy(
                reliable = false,
                needsReview = true,
                minConfidence = 0.55f,
                validationIssues = listOf(RecognitionIssue.LOW_CONFIDENCE)
            )
        ) as OverlayValidationOutcome.Rejected
        assertTrue(lowConf.boardDetected)
    }

    @Test
    fun `marks LOW_CONFIDENCE and CONTESTED_ALIGNMENT as retryable`() {
        val lowConf = sampleValidRecognition().copy(
            reliable = false,
            needsReview = true,
            minConfidence = 0.55f,
            validationIssues = listOf(RecognitionIssue.LOW_CONFIDENCE)
        )
        assertTrue((OverlayAnalysisValidator.validate(lowConf) as OverlayValidationOutcome.Rejected).retryable)

        val contested = sampleValidRecognition().copy(
            reliable = false,
            needsReview = true,
            validationIssues = listOf(RecognitionIssue.CONTESTED_ALIGNMENT)
        )
        assertTrue((OverlayAnalysisValidator.validate(contested) as OverlayValidationOutcome.Rejected).retryable)

        val notDetected = OverlayAnalysisValidator.validate(null) as OverlayValidationOutcome.Rejected
        assertFalse(notDetected.retryable)

        val clippedOnly = sampleValidRecognition().copy(
            reliable = false,
            needsReview = true,
            validationIssues = listOf(RecognitionIssue.CLIPPED_BOARD)
        )
        assertFalse((OverlayAnalysisValidator.validate(clippedOnly) as OverlayValidationOutcome.Rejected).retryable)
    }

    @Test
    fun `retries exactly once after delay on LOW_CONFIDENCE or CONTESTED_ALIGNMENT`() = runTest {
        val lowConfOutcome = OverlayAnalysisValidator.validate(
            sampleValidRecognition().copy(
                reliable = false,
                needsReview = true,
                minConfidence = 0.50f,
                validationIssues = listOf(RecognitionIssue.LOW_CONFIDENCE)
            )
        )
        val validOutcome = OverlayAnalysisValidator.validate(sampleValidRecognition())

        var attempts = 0
        var delayedMs = 0L
        val recovered = OverlayAnalysisValidator.executeWithSingleRetry(
            delayFn = { ms -> delayedMs += ms }
        ) { idx ->
            attempts++
            if (idx == 0) lowConfOutcome else validOutcome
        }
        assertEquals(2, attempts)
        assertEquals(300L, delayedMs)
        assertTrue(recovered is OverlayValidationOutcome.Valid)

        // Stops after 1 retry even if second attempt is also retryable
        var failAttempts = 0
        var failDelayMs = 0L
        val stillRejected = OverlayAnalysisValidator.executeWithSingleRetry(
            delayFn = { ms -> failDelayMs += ms }
        ) {
            failAttempts++
            lowConfOutcome
        }
        assertEquals(2, failAttempts)
        assertEquals(300L, failDelayMs)
        assertTrue(stillRejected is OverlayValidationOutcome.Rejected)

        // Does not retry non-retryable rejections
        var nonRetryAttempts = 0
        val noRetry = OverlayAnalysisValidator.executeWithSingleRetry(
            delayFn = { failDelayMs += it }
        ) {
            nonRetryAttempts++
            OverlayAnalysisValidator.validate(null)
        }
        assertEquals(1, nonRetryAttempts)
        assertTrue(noRetry is OverlayValidationOutcome.Rejected)
    }
}
