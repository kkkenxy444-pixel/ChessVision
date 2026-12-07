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
import com.chessvision.app.recognition.UncertainSquare
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private fun recognitionWithUncertain(
        uncertainByIndex: Map<Int, Float>,
        otherConf: Float = 0.96f,
        plausible: Boolean = true,
        extraIssues: List<RecognitionIssue> = emptyList()
    ): RecognitionResult {
        val base = sampleValidRecognition()
        val confs = FloatArray(64) { i -> uncertainByIndex[i] ?: otherConf }
        val mean = confs.average().toFloat()
        val min = confs.minOrNull() ?: 0f
        val uncertainList = uncertainByIndex.entries
            .sortedBy { it.key }
            .map { (idx, c) ->
                UncertainSquare(
                    square = com.chessvision.app.core.SquareContent.algebraicSquare(idx),
                    confidence = c
                )
            }
        val issues = buildList {
            if (uncertainList.isNotEmpty()) add(RecognitionIssue.LOW_CONFIDENCE)
            addAll(extraIssues)
        }
        return base.copy(
            squareConfidences = confs,
            meanConfidence = mean,
            minConfidence = min,
            reliable = issues.isEmpty(),
            plausible = plausible,
            needsReview = issues.isNotEmpty(),
            validationIssues = issues,
            uncertainSquares = uncertainList
        )
    }

    @Test
    fun `rejects null recognition when board is not detected`() {
        val outcome = OverlayAnalysisValidator.validate(null)
        assertTrue(outcome is OverlayValidationOutcome.Rejected)
        assertTrue((outcome as OverlayValidationOutcome.Rejected).message.contains("tidak terdeteksi"))
    }

    @Test
    fun `tolerant gate accepts up to 2 uncertain squares when meanConfidence is at least 0_90, plausible, and unclipped`() {
        // 1 uncertain square: h8 (index 63) at 0.52f, mean ~0.953 >= 0.90 -> ACCEPTED
        val oneUncertain = recognitionWithUncertain(mapOf(63 to 0.52f))
        val out1 = OverlayAnalysisValidator.validate(oneUncertain)
        assertTrue(out1 is OverlayValidationOutcome.Valid)
        val valid1 = out1 as OverlayValidationOutcome.Valid
        assertTrue(valid1.acceptedWithUncertainSquares)
        assertEquals(listOf(UncertainSquare("h8", 0.52f)), valid1.recognition.uncertainSquares)
        assertEquals(
            "Kotak h8 ragu-ragu",
            OverlayAnalysisValidator.formatUncertainSquaresDebugToast(valid1.recognition.uncertainSquares)
        )

        // 2 uncertain squares: g8 (62) and h8 (63), mean ~0.946 >= 0.90 -> ACCEPTED
        val twoUncertain = recognitionWithUncertain(mapOf(62 to 0.58f, 63 to 0.45f))
        val out2 = OverlayAnalysisValidator.validate(twoUncertain)
        assertTrue(out2 is OverlayValidationOutcome.Valid)
        val valid2 = out2 as OverlayValidationOutcome.Valid
        assertTrue(valid2.acceptedWithUncertainSquares)
        assertEquals(2, valid2.recognition.uncertainSquares.size)
        assertEquals(
            "Kotak g8, h8 ragu-ragu",
            OverlayAnalysisValidator.formatUncertainSquaresDebugToast(valid2.recognition.uncertainSquares)
        )

        // Clean board emits no uncertain debug toast
        assertNull(OverlayAnalysisValidator.formatUncertainSquaresDebugToast(emptyList()))
    }

    @Test
    fun `tolerant gate rejects more than 2 uncertain squares, meanConfidence below 0_90, clipped, or contested`() {
        // 3 uncertain squares (> MAX_UNCERTAIN_SQUARES = 2) even with high mean -> REJECTED
        val threeUncertain = recognitionWithUncertain(mapOf(61 to 0.60f, 62 to 0.55f, 63 to 0.50f), otherConf = 0.98f)
        assertTrue(threeUncertain.meanConfidence >= 0.90f)
        val outThree = OverlayAnalysisValidator.validate(threeUncertain)
        assertTrue(outThree is OverlayValidationOutcome.Rejected)
        assertTrue((outThree as OverlayValidationOutcome.Rejected).message.contains("50%"))
        assertTrue(outThree.retryable)

        // 1 uncertain square but meanConfidence < 0.90 -> REJECTED
        val lowMean = recognitionWithUncertain(mapOf(63 to 0.52f), otherConf = 0.88f)
        assertTrue(lowMean.meanConfidence < 0.90f)
        val outLowMean = OverlayAnalysisValidator.validate(lowMean)
        assertTrue(outLowMean is OverlayValidationOutcome.Rejected)
        assertTrue((outLowMean as OverlayValidationOutcome.Rejected).retryable)

        // Clipped board with 1 uncertain square and high mean -> REJECTED
        val clipped = recognitionWithUncertain(
            uncertainByIndex = mapOf(63 to 0.52f),
            extraIssues = listOf(RecognitionIssue.CLIPPED_BOARD)
        )
        assertTrue(OverlayAnalysisValidator.validate(clipped) is OverlayValidationOutcome.Rejected)

        // Contested alignment -> REJECTED (retryable)
        val contested = sampleValidRecognition().copy(
            reliable = false,
            needsReview = true,
            validationIssues = listOf(RecognitionIssue.CONTESTED_ALIGNMENT)
        )
        val outContested = OverlayAnalysisValidator.validate(contested)
        assertTrue(outContested is OverlayValidationOutcome.Rejected)
        assertTrue((outContested as OverlayValidationOutcome.Rejected).retryable)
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
        val validOut = outcome as OverlayValidationOutcome.Valid
        assertFalse(validOut.acceptedWithUncertainSquares)
        assertEquals(valid, validOut.recognition)
    }

    @Test
    fun `app settings defaults to automatic turn mode and supports manual overrides`() {
        val defaults = AppSettings()
        assertEquals(TurnMode.AUTO, defaults.turnMode)

        val blackTurn = defaults.copy(turnMode = TurnMode.BLACK)
        assertEquals(TurnMode.BLACK, blackTurn.turnMode)
    }

    @Test
    fun `marks rejected LOW_CONFIDENCE and CONTESTED_ALIGNMENT as retryable`() {
        val lowMeanConf = recognitionWithUncertain(mapOf(63 to 0.55f), otherConf = 0.85f)
        assertTrue((OverlayAnalysisValidator.validate(lowMeanConf) as OverlayValidationOutcome.Rejected).retryable)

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
    fun `retries exactly once after delay on rejected LOW_CONFIDENCE or CONTESTED_ALIGNMENT`() = runTest {
        val lowConfOutcome = OverlayAnalysisValidator.validate(
            recognitionWithUncertain(mapOf(63 to 0.50f), otherConf = 0.85f)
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
