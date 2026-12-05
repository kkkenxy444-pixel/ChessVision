package com.chessvision.app.recognition

import com.chessvision.app.core.AppSettings

/**
 * Temporal stabilization state emitted as captured frames pass through recognition.
 */
enum class StabilizationStatus {
    NO_BOARD,
    STABILIZING,
    STABILIZED,
    KEPT_HIGHER_CONFIDENCE
}

/**
 * Output of [FrameStabilizer.onFrame] describing whether a newly captured frame stabilized,
 * retained a higher-confidence prior result, or saw no board.
 */
data class StabilizationOutcome(
    val status: StabilizationStatus,
    val activeResult: RecognitionResult?,
    val message: String
)

/**
 * Prevents mid-animation flicker and transient lower-confidence frames from overwriting
 * a previously stabilized board position.
 */
class FrameStabilizer(
    private val requiredConsecutiveMatches: Int = DEFAULT_CONSECUTIVE_MATCHES
) {
    private var stabilized: RecognitionResult? = null
    private var pendingPlacement: String? = null
    private var pendingCount: Int = 0

    fun currentResult(): RecognitionResult? = stabilized

    fun reset() {
        stabilized = null
        pendingPlacement = null
        pendingCount = 0
    }

    fun updateManually(result: RecognitionResult) {
        stabilized = result
        pendingPlacement = result.placement
        pendingCount = requiredConsecutiveMatches
    }

    fun onFrame(
        candidate: RecognitionResult?,
        confidenceThreshold: Float = AppSettings.DEFAULT_CONFIDENCE_THRESHOLD,
        forceAccept: Boolean = false
    ): StabilizationOutcome {
        if (candidate == null) {
            pendingPlacement = null
            pendingCount = 0
            return if (stabilized != null && !forceAccept) {
                StabilizationOutcome(
                    status = StabilizationStatus.NO_BOARD,
                    activeResult = stabilized,
                    message = "No chessboard in current frame; keeping last valid board."
                )
            } else {
                StabilizationOutcome(
                    status = StabilizationStatus.NO_BOARD,
                    activeResult = if (forceAccept) null else stabilized,
                    message = "No chessboard detected on screen."
                )
            }
        }

        if (forceAccept) {
            stabilized = candidate
            pendingPlacement = candidate.placement
            pendingCount = requiredConsecutiveMatches
            return StabilizationOutcome(
                status = StabilizationStatus.STABILIZED,
                activeResult = candidate,
                message = buildResultMessage(candidate, confidenceThreshold)
            )
        }

        val current = stabilized

        // Never replace an existing valid reading with an unreliable or implausible frame.
        if (current != null && current.plausible && current.reliable &&
            (!candidate.plausible || !candidate.reliable)
        ) {
            pendingPlacement = null
            pendingCount = 0
            return StabilizationOutcome(
                status = StabilizationStatus.KEPT_HIGHER_CONFIDENCE,
                activeResult = current,
                message = "Ignored unstable frame; kept higher-confidence position."
            )
        }

        // Same placement: retain the reading with higher mean confidence.
        if (current != null && candidate.placement == current.placement) {
            pendingPlacement = candidate.placement
            pendingCount = requiredConsecutiveMatches
            val chosen = if (candidate.meanConfidence >= current.meanConfidence) {
                stabilized = candidate
                candidate
            } else {
                current
            }
            return StabilizationOutcome(
                status = if (chosen === current && candidate.meanConfidence < current.meanConfidence) {
                    StabilizationStatus.KEPT_HIGHER_CONFIDENCE
                } else {
                    StabilizationStatus.STABILIZED
                },
                activeResult = chosen,
                message = buildResultMessage(chosen, confidenceThreshold)
            )
        }

        // Different placement: require consecutive agreeing frames to avoid animation artifacts.
        if (pendingPlacement == candidate.placement) {
            pendingCount++
        } else {
            pendingPlacement = candidate.placement
            pendingCount = 1
        }

        val hasEnoughFrames = pendingCount >= requiredConsecutiveMatches
        val isSingleLowerConfidenceDrop = current != null &&
            candidate.meanConfidence < current.meanConfidence &&
            !hasEnoughFrames

        if (!hasEnoughFrames || isSingleLowerConfidenceDrop) {
            return StabilizationOutcome(
                status = StabilizationStatus.STABILIZING,
                activeResult = current,
                message = "Stabilizing board position..."
            )
        }

        stabilized = candidate
        return StabilizationOutcome(
            status = StabilizationStatus.STABILIZED,
            activeResult = candidate,
            message = buildResultMessage(candidate, confidenceThreshold)
        )
    }

    private fun buildResultMessage(result: RecognitionResult, threshold: Float): String {
        return when {
            !result.plausible ->
                "Detected position is not plausible; review or rescan required."
            RecognitionIssue.CLIPPED_BOARD in result.validationIssues ->
                "Detected board appears partially cropped; verify position."
            !result.reliable ->
                "Low confidence (min ${(result.minConfidence * 100).toInt()}% < ${(threshold * 100).toInt()}%); review before analysis."
            else ->
                "Board stabilized (${(result.meanConfidence * 100).toInt()}% mean confidence)."
        }
    }

    companion object {
        const val DEFAULT_CONSECUTIVE_MATCHES = 2
    }
}
