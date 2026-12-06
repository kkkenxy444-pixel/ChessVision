package com.chessvision.app.overlay

/**
 * Decides when an automatic re-analysis should run based on successive recognition frames.
 *
 * Two guards are applied:
 * 1. **Stability** — a position must be recognized identically at least
 *    [requiredStableFrames] times in a row. A board captured mid-animation (piece sliding)
 *    otherwise produces a transient position that would trigger a wasted analysis.
 * 2. **Change detection** — an analysis is only requested when the stable position differs
 *    from the position that was analyzed last.
 *
 * The class holds no Android or coroutine dependency so it can be unit tested directly.
 */
class AutoReanalysisPolicy(
    private val requiredStableFrames: Int = DEFAULT_REQUIRED_STABLE_FRAMES
) {

    private var candidateFen: String? = null
    private var stableFrames: Int = 0
    private var lastAnalyzedFen: String? = null

    /** Position that was analyzed last, or `null` when nothing was analyzed yet. */
    val analyzedFen: String?
        get() = lastAnalyzedFen

    /**
     * Records the position that finished analysis, so the same position is not re-analyzed.
     */
    fun onAnalyzed(fen: String) {
        lastAnalyzedFen = fen
        candidateFen = null
        stableFrames = 0
    }

    /** Clears all tracking state, used when the overlay restarts or the game resets. */
    fun reset() {
        candidateFen = null
        stableFrames = 0
        lastAnalyzedFen = null
    }

    /**
     * Feeds a newly recognized position into the policy.
     *
     * @param fen the recognized position, or `null` when no board was found in the frame.
     */
    fun observe(fen: String?): Decision {
        if (fen.isNullOrBlank()) {
            candidateFen = null
            stableFrames = 0
            return Decision.NoBoard
        }
        if (fen == candidateFen) {
            stableFrames++
        } else {
            candidateFen = fen
            stableFrames = 1
        }
        if (stableFrames < requiredStableFrames) {
            return Decision.WaitingForStability(fen)
        }
        if (fen == lastAnalyzedFen) {
            return Decision.Unchanged(fen)
        }
        return Decision.Reanalyze(fen)
    }

    /** Outcome of feeding one recognition frame into [AutoReanalysisPolicy]. */
    sealed interface Decision {

        /** No chessboard was found in the captured frame. */
        data object NoBoard : Decision

        /** The position was seen, but not yet often enough to be considered stable. */
        data class WaitingForStability(val fen: String) : Decision

        /** The position is stable and identical to the one analyzed last. */
        data class Unchanged(val fen: String) : Decision

        /** The position is stable and differs from the one analyzed last. */
        data class Reanalyze(val fen: String) : Decision
    }

    companion object {
        /** Number of consecutive identical frames required before acting on a position. */
        const val DEFAULT_REQUIRED_STABLE_FRAMES = 2
    }
}
