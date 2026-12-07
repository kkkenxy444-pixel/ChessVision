package com.chessvision.app.overlay

import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionPostProcessor
import com.chessvision.app.recognition.RecognitionResult
import com.chessvision.app.recognition.UncertainSquare
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Result of validating a recognized chessboard before running Stockfish in overlay mode.
 */
sealed interface OverlayValidationOutcome {
    data class Valid(
        val recognition: RecognitionResult,
        val acceptedWithUncertainSquares: Boolean = false,
        val decisionReason: String = "accepted_clean"
    ) : OverlayValidationOutcome

    data class Rejected(
        val message: String,
        val retryable: Boolean = false
    ) : OverlayValidationOutcome
}

/**
 * Pure validation and single-retry helper mapping recognition failures and low-confidence states
 * to short user-facing toast messages without crashing the overlay service.
 *
 * Tolerant acceptance gate: accepts a recognition with uncertain squares if
 * (a) the count of squares below threshold is `<= MAX_UNCERTAIN_SQUARES` (2),
 * (b) `meanConfidence >= TOLERANT_MEAN_CONFIDENCE_FLOOR` (0.90), and
 * (c) the placement is plausible (one king per side, no back-rank pawns, legal piece counts)
 * and neither clipped nor contested.
 */
object OverlayAnalysisValidator {

    const val RETRY_DELAY_MS = 300L
    const val MAX_UNCERTAIN_SQUARES = RecognitionPostProcessor.MAX_UNCERTAIN_SQUARES
    const val TOLERANT_MEAN_CONFIDENCE_FLOOR = RecognitionPostProcessor.TOLERANT_MEAN_CONFIDENCE_FLOOR

    fun validate(
        recognition: RecognitionResult?,
        confidenceThreshold: Float = RecognitionPostProcessor.CONFIDENCE_FLOOR
    ): OverlayValidationOutcome {
        if (recognition == null) {
            return OverlayValidationOutcome.Rejected(
                message = "Papan catur tidak terdeteksi di layar.",
                retryable = false
            )
        }
        val issues = recognition.validationIssues
        if (RecognitionIssue.EMPTY_BOARD in issues) {
            return OverlayValidationOutcome.Rejected(
                message = "Papan terdeteksi kosong.",
                retryable = false
            )
        }
        val retryable = isRetryable(issues)
        if (!recognition.plausible) {
            val detail = formatIssues(issues)
            return OverlayValidationOutcome.Rejected(
                message = "Posisi papan tidak valid ($detail).",
                retryable = retryable
            )
        }
        if (RecognitionIssue.CLIPPED_BOARD in issues || RecognitionIssue.CONTESTED_ALIGNMENT in issues) {
            val detail = formatIssues(issues)
            return OverlayValidationOutcome.Rejected(
                message = "Deteksi perlu ditinjau ($detail). Coba tap ulang.",
                retryable = retryable
            )
        }

        val uncertainSquares = if (recognition.uncertainSquares.isNotEmpty()) {
            recognition.uncertainSquares
        } else if (RecognitionIssue.LOW_CONFIDENCE in issues || recognition.needsReview) {
            RecognitionPostProcessor.computeUncertainSquares(
                confidences = recognition.squareConfidences,
                manualOverrideMask = recognition.manualOverrideMask,
                confidenceThreshold = confidenceThreshold,
                unreliableSquareIndices = recognition.unreliableSquareIndices
            )
        } else {
            emptyList()
        }

        val hasConfidenceWarning = recognition.needsReview ||
            RecognitionIssue.LOW_CONFIDENCE in issues ||
            uncertainSquares.isNotEmpty()
        if (!hasConfidenceWarning) {
            return OverlayValidationOutcome.Valid(
                recognition = recognition,
                acceptedWithUncertainSquares = false,
                decisionReason = "accepted_clean"
            )
        }

        val effectiveUncertainCount = if (uncertainSquares.isNotEmpty()) {
            uncertainSquares.size
        } else {
            1
        }
        val passesTolerantGate = effectiveUncertainCount <= MAX_UNCERTAIN_SQUARES &&
            recognition.meanConfidence >= TOLERANT_MEAN_CONFIDENCE_FLOOR

        if (passesTolerantGate) {
            val normalized = if (recognition.uncertainSquares != uncertainSquares) {
                recognition.copy(uncertainSquares = uncertainSquares)
            } else {
                recognition
            }
            val sqSummary = uncertainSquares.joinToString(",") { it.square }.ifEmpty { "unknown" }
            val reason = String.format(
                Locale.US,
                "accepted_tolerant(uncertain=%d[%s], mean=%.4f)",
                effectiveUncertainCount,
                sqSummary,
                recognition.meanConfidence
            )
            return OverlayValidationOutcome.Valid(
                recognition = normalized,
                acceptedWithUncertainSquares = true,
                decisionReason = reason
            )
        }

        val confPct = (recognition.minConfidence * 100f).toInt().coerceIn(0, 100)
        val msg = if (RecognitionIssue.LOW_CONFIDENCE in issues || uncertainSquares.isNotEmpty()) {
            "Akurasi deteksi rendah ($confPct%). Pastikan papan jelas lalu tap ulang."
        } else {
            val detail = formatIssues(issues)
            "Deteksi perlu ditinjau ($detail). Coba tap ulang."
        }
        return OverlayValidationOutcome.Rejected(
            message = msg,
            retryable = retryable
        )
    }

    /**
     * Formats the debug-only toast for accepted positions that contain uncertain squares
     * (e.g. `"Kotak h8 ragu-ragu"`).
     */
    fun formatUncertainSquaresDebugToast(uncertainSquares: List<UncertainSquare>): String? {
        if (uncertainSquares.isEmpty()) return null
        val names = uncertainSquares.joinToString(", ") { it.square }
        return "Kotak $names ragu-ragu"
    }

    /**
     * Executes [attempt] and retries once after [retryDelayMs] when validation fails due to
     * [RecognitionIssue.LOW_CONFIDENCE] or [RecognitionIssue.CONTESTED_ALIGNMENT].
     */
    suspend fun executeWithSingleRetry(
        retryDelayMs: Long = RETRY_DELAY_MS,
        delayFn: suspend (Long) -> Unit = { delay(it) },
        attempt: suspend (attemptIndex: Int) -> OverlayValidationOutcome?
    ): OverlayValidationOutcome? {
        val first = attempt(0) ?: return null
        if (first is OverlayValidationOutcome.Rejected && first.retryable) {
            delayFn(retryDelayMs)
            return attempt(1)
        }
        return first
    }

    private fun isRetryable(issues: List<RecognitionIssue>): Boolean {
        return RecognitionIssue.LOW_CONFIDENCE in issues ||
            RecognitionIssue.CONTESTED_ALIGNMENT in issues
    }

    private fun formatIssues(issues: List<RecognitionIssue>): String {
        if (issues.isEmpty()) return "tidak valid"
        return issues.joinToString(", ") { issue ->
            when (issue) {
                RecognitionIssue.LOW_CONFIDENCE -> "akurasi rendah"
                RecognitionIssue.CONTESTED_ALIGNMENT -> "grid kurang pas"
                RecognitionIssue.CLIPPED_BOARD -> "papan terpotong"
                RecognitionIssue.EMPTY_BOARD -> "papan kosong"
                RecognitionIssue.MISSING_OR_EXTRA_KING -> "raja tidak lengkap"
                RecognitionIssue.PAWN_ON_BACK_RANK -> "pion di baris akhir"
                RecognitionIssue.EXCESSIVE_PIECES -> "jumlah bidak berlebih"
            }
        }
    }
}
