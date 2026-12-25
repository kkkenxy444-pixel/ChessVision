package com.chessvision.app.engine

import com.chessvision.app.core.FenPosition
import java.util.Locale

/**
 * Evaluation score from the perspective of the side to move.
 * Positive values favor the side to move; negative values favor the opponent.
 */
sealed interface EvaluationScore {

    fun format(): String

    data class Centipawns(val value: Int) : EvaluationScore {
        override fun format(): String {
            val pawns = value / 100.0
            val sign = if (value > 0) "+" else ""
            return String.format(Locale.US, "%s%.2f", sign, pawns)
        }
    }

    data class Mate(val moves: Int) : EvaluationScore {
        override fun format(): String {
            return if (moves > 0) "M$moves" else "-M${-moves}"
        }
    }
}

/**
 * Intermediate search telemetry parsed from a UCI `info` line.
 */
data class UciInfo(
    val depth: Int,
    val score: EvaluationScore?,
    val pv: List<String>
)

/**
 * Final analysis result returned after a UCI `bestmove` response.
 */
data class EngineAnalysis(
    val bestMove: String,
    val ponderMove: String?,
    val depth: Int,
    val score: EvaluationScore?,
    val pv: List<String>,
    val sideToMove: FenPosition.Side
)
