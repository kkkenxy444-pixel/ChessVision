package com.chessvision.app.engine

import com.chessvision.app.core.FenPosition
import java.util.Locale
import kotlin.math.exp
import kotlin.math.floor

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
 * Parsed UCI move coordinate with optional promotion piece (`q`, `r`, `b`, `n`).
 */
data class UciMove(
    val from: String,
    val to: String,
    val promotion: Char? = null
) {
    val uci: String
        get() = if (promotion != null) "$from$to$promotion" else "$from$to"

    companion object {
        private val PROMOTION_PIECES = setOf('q', 'r', 'b', 'n')

        fun parse(uci: String): UciMove? {
            val normalized = uci.trim().lowercase(Locale.US)
            if (normalized.length !in 4..5) return null
            val from = normalized.substring(0, 2)
            val to = normalized.substring(2, 4)
            if (!isValidSquare(from) || !isValidSquare(to)) return null
            val promotion = if (normalized.length == 5) {
                normalized[4].takeIf { it in PROMOTION_PIECES } ?: return null
            } else {
                null
            }
            return UciMove(from = from, to = to, promotion = promotion)
        }

        private fun isValidSquare(square: String): Boolean =
            square.length == 2 && square[0] in 'a'..'h' && square[1] in '1'..'8'
    }
}

/**
 * Origin of a rendered candidate: a Stockfish search result or an opening book suggestion.
 */
enum class MoveOrigin {
    ENGINE,
    OPENING_BOOK
}

/**
 * Candidate move from a MultiPV search along with its softmax probability share.
 */
data class MoveCandidate(
    val move: UciMove,
    val score: EvaluationScore?,
    val depth: Int,
    val pv: List<String>,
    val percentage: Int,
    val multipv: Int = 1,
    val origin: MoveOrigin = MoveOrigin.ENGINE
)

/**
 * Computes normalized softmax percentages (summing to 100) from candidate evaluation scores.
 */
object CandidateProbabilityCalculator {
    const val DEFAULT_TEMPERATURE_CP = 100.0
    const val MATE_BASE_CP = 10_000.0
    private const val MATE_STEP_CP = 10.0

    fun scoreToEffectiveCp(score: EvaluationScore): Double = when (score) {
        is EvaluationScore.Centipawns -> score.value.toDouble()
        is EvaluationScore.Mate -> when {
            score.moves > 0 -> MATE_BASE_CP - minOf(score.moves, 100) * MATE_STEP_CP
            score.moves < 0 -> -MATE_BASE_CP + minOf(-score.moves, 100) * MATE_STEP_CP
            else -> MATE_BASE_CP
        }
    }

    fun computePercentages(
        scores: List<EvaluationScore?>,
        temperatureCp: Double = DEFAULT_TEMPERATURE_CP
    ): List<Int> {
        if (scores.isEmpty()) return emptyList()
        if (scores.size == 1) return listOf(100)
        require(temperatureCp > 0.0) { "Temperature must be positive, got $temperatureCp." }

        val nonNullCp = scores.mapNotNull { it?.let(::scoreToEffectiveCp) }
        if (nonNullCp.isEmpty()) {
            return distributeUniform(scores.size)
        }

        val missingFallbackCp = nonNullCp.min() - temperatureCp
        val effectiveCp = scores.map { it?.let(::scoreToEffectiveCp) ?: missingFallbackCp }
        val maxCp = effectiveCp.max()

        val weights = effectiveCp.map { cp -> exp((cp - maxCp) / temperatureCp) }
        val weightSum = weights.sum()
        if (!weightSum.isFinite() || weightSum <= 0.0) {
            return distributeUniform(scores.size)
        }

        val rawPcts = weights.map { (it / weightSum) * 100.0 }
        val floored = rawPcts.map { floor(it).toInt() }.toMutableList()
        val remainder = 100 - floored.sum()
        if (remainder > 0) {
            val order = rawPcts.indices.sortedWith(
                compareByDescending<Int> { rawPcts[it] - floored[it] }.thenBy { it }
            )
            for (i in 0 until remainder) {
                floored[order[i]]++
            }
        } else if (remainder < 0) {
            val order = rawPcts.indices.sortedWith(
                compareBy<Int> { rawPcts[it] - floored[it] }.thenByDescending { it }
            )
            var excess = -remainder
            for (idx in order) {
                if (excess == 0) break
                if (floored[idx] > 0) {
                    floored[idx]--
                    excess--
                }
            }
        }
        return floored
    }

    private fun distributeUniform(count: Int): List<Int> {
        val base = 100 / count
        val rem = 100 % count
        return List(count) { idx -> if (idx < rem) base + 1 else base }
    }
}

/**
 * Intermediate search telemetry parsed from a UCI `info` line.
 */
data class UciInfo(
    val depth: Int,
    val score: EvaluationScore?,
    val pv: List<String>,
    val multipv: Int = 1,
    val isBound: Boolean = false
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
    val sideToMove: FenPosition.Side,
    val candidates: List<MoveCandidate> = emptyList()
)
