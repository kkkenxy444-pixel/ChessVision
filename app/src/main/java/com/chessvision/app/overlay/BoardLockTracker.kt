package com.chessvision.app.overlay

import com.chessvision.app.core.BoardLock
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.RecognitionDiagnostics
import kotlin.math.abs
import kotlin.math.max

/**
 * State transition computed after a tap analysis completes while a board lock may be active
 * or eligible for automatic acquisition.
 */
data class BoardLockTransition(
    val nextLock: BoardLock?,
    val lockChanged: Boolean,
    val autoLockReleased: Boolean = false,
    val autoLockCreated: Boolean = false,
    val warningToast: String? = null
)

/**
 * Pure state machine governing board lock lifecycle during overlay tap analysis:
 * - Automatic lock acquisition: after 2 consecutive valid & plausible analyses with corners
 *   matching within [CORNER_MATCH_TOLERANCE] (2%), persists an automatic [BoardLock].
 * - Automatic lock release: released after [AUTO_LOCK_FAILURE_RELEASE_THRESHOLD] consecutive
 *   validation failures (reset on any successful lock validation).
 * - Manual locks: never released or overwritten automatically; when validation or plausibility
 *   fails and fallback is triggered, emits [MANUAL_LOCK_MISMATCH_TOAST].
 */
class BoardLockTracker {

    private data class PendingCandidate(
        val corners: BoardCorners,
        val frameWidth: Int,
        val frameHeight: Int
    )

    private var consecutiveAutoLockFailures: Int = 0
    private var pendingCandidate: PendingCandidate? = null

    fun reset() {
        consecutiveAutoLockFailures = 0
        pendingCandidate = null
    }

    /**
     * Read-only preview returning true when [validRec] will trigger auto-lock creation on this tap
     * (so the caller can run ONNX box refinement once before persisting the lock).
     */
    fun willCreateAutoLock(
        currentLock: BoardLock?,
        validRec: com.chessvision.app.recognition.RecognitionResult,
        autoLockEnabled: Boolean
    ): Boolean {
        if (!autoLockEnabled || !validRec.plausible) return false
        if (currentLock != null && currentLock.matchesFrameSize(validRec.frameWidth, validRec.frameHeight)) {
            return false
        }
        if (currentLock != null && currentLock.isManual) return false
        val prev = pendingCandidate ?: return false
        return prev.frameWidth == validRec.frameWidth &&
            prev.frameHeight == validRec.frameHeight &&
            areCornersWithinTolerance(prev.corners, validRec.corners)
    }

    fun onTapCompleted(
        currentLock: BoardLock?,
        frameWidth: Int,
        frameHeight: Int,
        diagnostics: RecognitionDiagnostics,
        outcome: OverlayValidationOutcome? = null,
        autoLockEnabled: Boolean = true
    ): BoardLockTransition {
        val lockAppliedToFrame = currentLock != null &&
            currentLock.matchesFrameSize(frameWidth, frameHeight)

        if (lockAppliedToFrame) {
            pendingCandidate = null
            if (currentLock.isManual) {
                consecutiveAutoLockFailures = 0
                val toast = if (diagnostics.manualLockFallbackTriggered) {
                    MANUAL_LOCK_MISMATCH_TOAST
                } else {
                    null
                }
                return BoardLockTransition(
                    nextLock = currentLock,
                    lockChanged = false,
                    warningToast = toast
                )
            }

            if (diagnostics.lockValidationFailed) {
                consecutiveAutoLockFailures++
                if (consecutiveAutoLockFailures >= AUTO_LOCK_FAILURE_RELEASE_THRESHOLD) {
                    consecutiveAutoLockFailures = 0
                    return BoardLockTransition(
                        nextLock = null,
                        lockChanged = true,
                        autoLockReleased = true
                    )
                }
                return BoardLockTransition(nextLock = currentLock, lockChanged = false)
            }

            consecutiveAutoLockFailures = 0
            return BoardLockTransition(nextLock = currentLock, lockChanged = false)
        }

        // No active lock applied to this frame (unlocked or frame dimensions changed).
        consecutiveAutoLockFailures = 0

        // Never overwrite an existing manual lock (e.g., while temporarily in another rotation).
        if (currentLock != null && currentLock.isManual) {
            pendingCandidate = null
            return BoardLockTransition(nextLock = currentLock, lockChanged = false)
        }

        if (!autoLockEnabled) {
            pendingCandidate = null
            return BoardLockTransition(nextLock = currentLock, lockChanged = false)
        }

        val validRec = (outcome as? OverlayValidationOutcome.Valid)?.recognition
        if (validRec == null || !validRec.plausible) {
            pendingCandidate = null
            return BoardLockTransition(nextLock = currentLock, lockChanged = false)
        }

        val prev = pendingCandidate
        if (prev != null &&
            prev.frameWidth == validRec.frameWidth &&
            prev.frameHeight == validRec.frameHeight &&
            areCornersWithinTolerance(prev.corners, validRec.corners)
        ) {
            val createdLock = BoardLock.fromPixelCorners(
                corners = validRec.corners,
                frameWidth = validRec.frameWidth,
                frameHeight = validRec.frameHeight,
                isManual = false,
                colorFingerprint = validRec.colorFingerprint
            )
            if (createdLock != null) {
                pendingCandidate = null
                return BoardLockTransition(
                    nextLock = createdLock,
                    lockChanged = true,
                    autoLockCreated = true
                )
            }
        }

        pendingCandidate = PendingCandidate(
            corners = validRec.corners,
            frameWidth = validRec.frameWidth,
            frameHeight = validRec.frameHeight
        )
        return BoardLockTransition(nextLock = currentLock, lockChanged = false)
    }

    companion object {
        const val AUTO_LOCK_FAILURE_RELEASE_THRESHOLD = 2
        const val CORNER_MATCH_TOLERANCE = 0.02f
        const val MANUAL_LOCK_MISMATCH_TOAST = "Area papan mungkin tidak cocok, atur ulang?"

        /**
         * Returns true when all 4 corner coordinates of [a] and [b] agree within [tolerance]
         * (default 2%) of the board dimensions.
         */
        fun areCornersWithinTolerance(
            a: BoardCorners,
            b: BoardCorners,
            tolerance: Float = CORNER_MATCH_TOLERANCE
        ): Boolean {
            if (a.width <= 0 || a.height <= 0 || b.width <= 0 || b.height <= 0) return false
            val tolX = max(a.width, b.width).toFloat() * tolerance
            val tolY = max(a.height, b.height).toFloat() * tolerance
            return abs(a.x0 - b.x0) <= tolX &&
                abs(a.x1 - b.x1) <= tolX &&
                abs(a.y0 - b.y0) <= tolY &&
                abs(a.y1 - b.y1) <= tolY
        }
    }
}
