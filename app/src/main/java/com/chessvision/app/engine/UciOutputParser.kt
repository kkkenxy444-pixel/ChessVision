package com.chessvision.app.engine

/**
 * Stateless parser for UCI protocol `info` and `bestmove` output lines.
 * All evaluation scores preserve Stockfish's side-to-move perspective.
 */
object UciOutputParser {

    /**
     * Parses a UCI `info` line into [UciInfo], or returns null if the line does not carry
     * search depth information (e.g., `info string ...`).
     */
    fun parseInfo(line: String): UciInfo? {
        val tokens = line.trim().split(Regex("\\s+"))
        if (tokens.firstOrNull() != "info") return null

        var depth: Int? = null
        var multipv = 1
        var score: EvaluationScore? = null
        var pv: List<String> = emptyList()
        var isBound = false

        var i = 1
        while (i < tokens.size) {
            when (tokens[i]) {
                "string" -> return null
                "depth" -> {
                    depth = tokens.getOrNull(i + 1)?.toIntOrNull()
                    i += 2
                }
                "multipv" -> {
                    val parsed = tokens.getOrNull(i + 1)?.toIntOrNull()
                    if (parsed != null && parsed >= 1) {
                        multipv = parsed
                    }
                    i += 2
                }
                "score" -> {
                    val kind = tokens.getOrNull(i + 1)
                    val rawVal = tokens.getOrNull(i + 2)?.toIntOrNull()
                    if (rawVal != null) {
                        score = when (kind) {
                            "cp" -> EvaluationScore.Centipawns(rawVal)
                            "mate" -> EvaluationScore.Mate(rawVal)
                            else -> score
                        }
                    }
                    i += 3
                    val boundToken = tokens.getOrNull(i)
                    if (boundToken == "lowerbound" || boundToken == "upperbound") {
                        isBound = true
                        i++
                    }
                }
                "pv" -> {
                    pv = tokens.subList(i + 1, tokens.size)
                    break
                }
                else -> i++
            }
        }

        val resolvedDepth = depth ?: return null
        return UciInfo(depth = resolvedDepth, score = score, pv = pv, multipv = multipv, isBound = isBound)
    }

    /**
     * Parses a UCI `bestmove <move> [ponder <move>]` line into `(bestMove, ponderMove)`.
     */
    fun parseBestMove(line: String): Pair<String, String?>? {
        val tokens = line.trim().split(Regex("\\s+"))
        if (tokens.firstOrNull() != "bestmove") return null
        val move = tokens.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        val ponder = if (tokens.getOrNull(2) == "ponder") tokens.getOrNull(3) else null
        return move to ponder
    }
}
