package com.chessvision.app.overlay

import com.chessvision.app.engine.MoveCandidate

/**
 * Flicker-free gate for progressive overlay arrow updates during Stockfish search.
 * Accepts an update only once [minDepth] is reached, all [requiredCandidates] MultiPV lines
 * (`1..requiredCandidates`) are present for that depth, and depth strictly increases.
 */
class ProgressiveArrowGate(
    val minDepth: Int = DEFAULT_MIN_DEPTH,
    val requiredCandidates: Int = DEFAULT_REQUIRED_CANDIDATES
) {
    var lastAcceptedDepth: Int = 0
        private set

    fun shouldRenderProgress(candidates: List<MoveCandidate>, depth: Int): Boolean {
        if (depth < minDepth) return false
        if (depth <= lastAcceptedDepth) return false
        if (candidates.size < requiredCandidates) return false
        val presentMultiPvs = candidates.mapTo(HashSet(candidates.size)) { it.multipv }
        for (pvIndex in 1..requiredCandidates) {
            if (pvIndex !in presentMultiPvs) return false
        }
        lastAcceptedDepth = depth
        return true
    }

    companion object {
        const val DEFAULT_MIN_DEPTH = 8
        const val DEFAULT_REQUIRED_CANDIDATES = MoveArrowsOverlayView.MAX_VISIBLE_CANDIDATES
    }
}
