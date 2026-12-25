package com.chessvision.app.overlay

import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionResult
import kotlinx.coroutines.delay

/**
 * Result of validating a recognized chessboard before running Stockfish in overlay mode.
 */
sealed interface OverlayValidationOutcome {
    data class Valid(val recognition: RecognitionResult) : OverlayValidationOutcome
    data class Rejected(
        val message: String,
        val retryable: Boolean = false,
        val boardDetected: Boolean = false
    ) : OverlayValidationOutcome
}

/**
 * Pure validation and single-retry helper mapping recognition failures and low-confidence states
 * to short user-facing toast messages without crashing the overlay service.
 */
object OverlayAnalysisValidator {

    const val RETRY_DELAY_MS = 300L

    fun validate(recognition: RecognitionResult?): OverlayValidationOutcome {
        if (recognition == null) {
            return OverlayValidationOutcome.Rejected(
                message = "Papan catur tidak terdeteksi di layar.",
                retryable = false,
                boardDetected = false
            )
        }
        val issues = recognition.validationIssues
        if (RecognitionIssue.EMPTY_BOARD in issues) {
            return OverlayValidationOutcome.Rejected(
                message = "Papan terdeteksi kosong.",
                retryable = false,
                boardDetected = false
            )
        }
        val retryable = isRetryable(issues)
        if (!recognition.plausible) {
            val detail = formatIssues(issues)
            return OverlayValidationOutcome.Rejected(
                message = "Posisi papan tidak valid ($detail).",
                retryable = retryable,
                boardDetected = true
            )
        }
        if (recognition.needsReview || RecognitionIssue.LOW_CONFIDENCE in issues) {
            val confPct = (recognition.minConfidence * 100f).toInt().coerceIn(0, 100)
            val msg = if (RecognitionIssue.LOW_CONFIDENCE in issues) {
                "Akurasi deteksi rendah ($confPct%). Pastikan papan jelas lalu tap ulang."
            } else {
                val detail = formatIssues(issues)
                "Deteksi perlu ditinjau ($detail). Coba tap ulang."
            }
            return OverlayValidationOutcome.Rejected(
                message = msg,
                retryable = retryable,
                boardDetected = true
            )
        }
        return OverlayValidationOutcome.Valid(recognition)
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
