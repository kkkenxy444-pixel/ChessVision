package com.chessvision.app.overlay

/**
 * Snapshot of per-stage durations recorded during a single tap-to-analyze execution.
 */
data class TapAnalysisTiming(
    val totalMs: Long,
    val frameWaitMs: Long,
    val onnxMs: Long,
    val mutexWaitMs: Long,
    val engineMs: Long,
    val engineInitMs: Long,
    val engineSearchMs: Long,
    val retryUsed: Boolean,
    val outcome: String,
    val refineMs: Long = 0L
) {
    fun formatLogMessage(): String {
        val refinePart = if (refineMs > 0L) " refine=${refineMs}ms" else ""
        return "total=${totalMs}ms frame=${frameWaitMs}ms onnx=${onnxMs}ms (mutex=${mutexWaitMs}ms) " +
            "retry=$retryUsed engine=${engineMs}ms (init=${engineInitMs}ms, search=${engineSearchMs}ms)" +
            "$refinePart outcome=$outcome"
    }

    fun formatDebugToast(): String {
        return if (refineMs > 0L) {
            "total $totalMs ms (frame $frameWaitMs, ONNX $onnxMs, refine $refineMs, engine $engineMs)"
        } else {
            "total $totalMs ms (frame $frameWaitMs, ONNX $onnxMs, engine $engineMs)"
        }
    }
}

/**
 * Accumulates monotonic durations across tap-to-analyze stages (including optional single retry
 * and ONNX-confidence box refinement).
 */
class OverlayTimingTracker(
    private val clockMs: () -> Long
) {
    private val startedAtMs: Long = clockMs()
    private var frameWaitMs: Long = 0L
    private var onnxMs: Long = 0L
    private var mutexWaitMs: Long = 0L
    private var refineMs: Long = 0L
    private var engineInitMs: Long = 0L
    private var engineSearchMs: Long = 0L
    private var retryUsed: Boolean = false

    fun addFrameWaitMs(durationMs: Long) {
        frameWaitMs += durationMs.coerceAtLeast(0L)
    }

    fun addOnnxMs(durationMs: Long, mutexWaitDurationMs: Long = 0L) {
        onnxMs += durationMs.coerceAtLeast(0L)
        mutexWaitMs += mutexWaitDurationMs.coerceAtLeast(0L)
    }

    fun addRefineMs(durationMs: Long) {
        refineMs += durationMs.coerceAtLeast(0L)
    }

    fun markRetryUsed() {
        retryUsed = true
    }

    fun addEngineInitMs(durationMs: Long) {
        engineInitMs += durationMs.coerceAtLeast(0L)
    }

    fun addEngineSearchMs(durationMs: Long) {
        engineSearchMs += durationMs.coerceAtLeast(0L)
    }

    fun finish(outcome: String): TapAnalysisTiming {
        val total = (clockMs() - startedAtMs).coerceAtLeast(0L)
        val engineTotal = engineInitMs + engineSearchMs
        return TapAnalysisTiming(
            totalMs = total,
            frameWaitMs = frameWaitMs,
            onnxMs = onnxMs,
            mutexWaitMs = mutexWaitMs,
            engineMs = engineTotal,
            engineInitMs = engineInitMs,
            engineSearchMs = engineSearchMs,
            retryUsed = retryUsed,
            outcome = outcome,
            refineMs = refineMs
        )
    }

    companion object {
        const val LOG_TAG = "ChessVisionTiming"
    }
}
