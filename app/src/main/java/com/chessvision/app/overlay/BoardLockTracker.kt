package com.chessvision.app.overlay

import com.chessvision.app.core.BoardLock
import com.chessvision.app.recognition.RecognitionDiagnostics

/**
 * State transition computed after a tap analysis completes while a board lock may be active.
 */
data class BoardLockTransition(
    val nextLock: BoardLock?,
    val lockChanged: Boolean,
    val autoLockReleased: Boolean = false,
    val warningToast: String? = null
)

/**
 * Pure state machine governing locked-board validation failures during overlay tap analysis:
 * - Automatic locks are released after [AUTO_LOCK_FAILURE_RELEASE_THRESHOLD] consecutive
 *   validation failures (reset on any successful lock validation).
 * - Manual locks are never released automatically; when validation or plausibility fails and
 *   fallback is triggered, a short warning toast advises the user to recalibrate.
 */
class BoardLockTracker {

    private var consecutiveAutoLockFailures: Int = 0

    fun reset() {
        consecutiveAutoLockFailures = 0
    }

    fun onTapCompleted(
        currentLock: BoardLock?,
        frameWidth: Int,
        frameHeight: Int,
        diagnostics: RecognitionDiagnostics
    ): BoardLockTransition {
        val lockAppliedToFrame = currentLock != null &&
            currentLock.matchesFrameSize(frameWidth, frameHeight)

        if (!lockAppliedToFrame) {
            consecutiveAutoLockFailures = 0
            return BoardLockTransition(nextLock = currentLock, lockChanged = false)
        }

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

    companion object {
        const val AUTO_LOCK_FAILURE_RELEASE_THRESHOLD = 2
        const val MANUAL_LOCK_MISMATCH_TOAST = "Area papan mungkin tidak cocok, atur ulang?"
    }
}
