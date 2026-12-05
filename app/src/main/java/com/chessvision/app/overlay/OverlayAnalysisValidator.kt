package com.chessvision.app.overlay

import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionResult

/**
 * Result of validating a recognized chessboard before running Stockfish in overlay mode.
 */
sealed interface OverlayValidationOutcome {
    data class Valid(val recognition: RecognitionResult) : OverlayValidationOutcome
    data class Rejected(val message: String) : OverlayValidationOutcome
}

/**
 * Pure validation helper mapping recognition failures and low-confidence states to short
 * user-facing toast messages without crashing the overlay service.
 */
object OverlayAnalysisValidator {

    fun validate(recognition: RecognitionResult?): OverlayValidationOutcome {
        if (recognition == null) {
            return OverlayValidationOutcome.Rejected("Papan catur tidak terdeteksi di layar.")
        }
        if (RecognitionIssue.EMPTY_BOARD in recognition.validationIssues) {
            return OverlayValidationOutcome.Rejected("Papan terdeteksi kosong.")
        }
        if (!recognition.plausible) {
            val detail = formatIssues(recognition.validationIssues)
            return OverlayValidationOutcome.Rejected("Posisi papan tidak valid ($detail).")
        }
        if (recognition.needsReview || RecognitionIssue.LOW_CONFIDENCE in recognition.validationIssues) {
            val confPct = (recognition.minConfidence * 100f).toInt().coerceIn(0, 100)
            return if (RecognitionIssue.LOW_CONFIDENCE in recognition.validationIssues) {
                OverlayValidationOutcome.Rejected(
                    "Akurasi deteksi rendah ($confPct%). Pastikan papan jelas lalu tap ulang."
                )
            } else {
                val detail = formatIssues(recognition.validationIssues)
                OverlayValidationOutcome.Rejected(
                    "Deteksi perlu ditinjau ($detail). Coba tap ulang."
                )
            }
        }
        return OverlayValidationOutcome.Valid(recognition)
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
