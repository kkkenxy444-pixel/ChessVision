package com.chessvision.app.overlay

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import com.chessvision.app.core.TurnMode
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.CachedBoardGeometry
import com.chessvision.app.recognition.RecognitionResult

/**
 * Decision produced by [AutoOverlayCoordinator] after a valid chessboard recognition in Auto Mode.
 */
sealed interface AutoOverlayAction {
    /** Board position did not change and arrows are already rendered; restore them without Stockfish. */
    data object KeepExisting : AutoOverlayAction

    /** Partial/mid-drag glitch detected; keep current UI state and preserve prior board history. */
    data object IgnoreGlitch : AutoOverlayAction

    /** Our side just moved (or waiting for White's move 1 as Black); clear arrows and wait. */
    data class WaitForOpponent(val recognition: RecognitionResult) : AutoOverlayAction

    /** Our turn on a new or unanalyzed position; run Stockfish and render move arrows. */
    data class Analyze(val recognition: RecognitionResult) : AutoOverlayAction
}

/**
 * Decision produced by [AutoOverlayCoordinator] when an automatic recognition attempt is rejected.
 */
enum class AutoRejectionAction {
    /** Transient low-confidence/contested frame while board is still present; keep existing arrows. */
    KEEP_EXISTING,

    /** Hide stale arrows immediately while keeping board history briefly (e.g. promotion dialog). */
    CLEAR_ARROWS_KEEP_HISTORY,

    /** Board absent long enough that user left the game; clear arrows and reset tracked history. */
    CLEAR_ARROWS_AND_RESET
}

/**
 * Continuous automatic state machine for Automatic Overlay Mode:
 * - Automatically analyzes on initial board detection and on EVERY valid board change
 *   (both after our own move and after the opponent's move), keeping best-move arrows
 *   for our side continuously visible while waiting for the opponent.
 * - Deduplicates identical positions so Stockfish never re-runs on clock ticks or highlights.
 * - Filters out mid-drag glitches and brief promotion popups without losing move history.
 */
class AutoOverlayCoordinator(
    private val boardAbsenceExpireMs: Long = DEFAULT_BOARD_ABSENCE_EXPIRE_MS,
    private val consecutiveRejectClearThreshold: Int = DEFAULT_CONSECUTIVE_REJECT_CLEAR_THRESHOLD
) {
    private var lastConfirmedSquares: List<SquareContent>? = null
    private var previousConfirmedSquares: List<SquareContent>? = null
    private var lastConfirmedSideToMove: FenPosition.Side? = null
    private var hasDisplayedArrowsForCurrentPosition: Boolean = false
    private var boardAbsentSinceMs: Long? = null
    private var consecutiveRejects: Int = 0

    var lastConfirmedOrientation: BoardOrientation? = null
        private set

    var lastConfirmedGeometry: CachedBoardGeometry? = null
        private set

    val lastConfirmedCorners: BoardCorners?
        get() = lastConfirmedGeometry?.corners

    var isWaitingForOpponent: Boolean = false
        private set

    fun onValidRecognition(
        recognition: RecognitionResult,
        turnMode: TurnMode,
        nowMs: Long
    ): AutoOverlayAction {
        val absentSince = boardAbsentSinceMs
        if (absentSince != null && nowMs - absentSince >= boardAbsenceExpireMs) {
            reset()
        }
        boardAbsentSinceMs = null
        consecutiveRejects = 0

        val mySide = recognition.fen.sideToMove
        val orientationOrTurnChanged = lastConfirmedOrientation != null &&
            (recognition.orientation != lastConfirmedOrientation || mySide != lastConfirmedSideToMove)
        if (orientationOrTurnChanged) {
            lastConfirmedSquares = null
            previousConfirmedSquares = null
            isWaitingForOpponent = false
            hasDisplayedArrowsForCurrentPosition = false
        }

        lastConfirmedGeometry = CachedBoardGeometry(
            corners = recognition.corners,
            frameWidth = recognition.frameWidth,
            frameHeight = recognition.frameHeight
        )
        val transition = BoardTransitionDetector.classify(lastConfirmedSquares, recognition.squares)

        return when (transition) {
            BoardTransitionKind.UNCHANGED -> {
                lastConfirmedOrientation = recognition.orientation
                lastConfirmedSideToMove = mySide
                if (hasDisplayedArrowsForCurrentPosition) {
                    AutoOverlayAction.KeepExisting
                } else {
                    AutoOverlayAction.Analyze(recognition)
                }
            }

            BoardTransitionKind.INCOMPLETE_OR_GLITCH -> {
                AutoOverlayAction.IgnoreGlitch
            }

            BoardTransitionKind.INITIAL_BOARD -> {
                previousConfirmedSquares = null
                lastConfirmedSquares = recognition.squares
                lastConfirmedOrientation = recognition.orientation
                lastConfirmedSideToMove = mySide
                isWaitingForOpponent = false
                hasDisplayedArrowsForCurrentPosition = false
                AutoOverlayAction.Analyze(recognition)
            }

            BoardTransitionKind.WHITE_MOVED,
            BoardTransitionKind.BLACK_MOVED,
            BoardTransitionKind.MULTI_MOVE_OR_RESET -> {
                previousConfirmedSquares = lastConfirmedSquares
                lastConfirmedSquares = recognition.squares
                lastConfirmedOrientation = recognition.orientation
                lastConfirmedSideToMove = mySide
                isWaitingForOpponent = false
                hasDisplayedArrowsForCurrentPosition = false
                AutoOverlayAction.Analyze(recognition)
            }
        }
    }

    fun onRejectedRecognition(
        boardDetected: Boolean,
        nowMs: Long
    ): AutoRejectionAction {
        consecutiveRejects++
        if (!boardDetected) {
            lastConfirmedGeometry = null
            val absentSince = boardAbsentSinceMs ?: nowMs.also { boardAbsentSinceMs = it }
            return if (nowMs - absentSince >= boardAbsenceExpireMs) {
                reset()
                AutoRejectionAction.CLEAR_ARROWS_AND_RESET
            } else {
                hasDisplayedArrowsForCurrentPosition = false
                AutoRejectionAction.CLEAR_ARROWS_KEEP_HISTORY
            }
        }

        boardAbsentSinceMs = null
        return if (consecutiveRejects >= consecutiveRejectClearThreshold) {
            hasDisplayedArrowsForCurrentPosition = false
            AutoRejectionAction.CLEAR_ARROWS_KEEP_HISTORY
        } else {
            AutoRejectionAction.KEEP_EXISTING
        }
    }

    /**
     * Records that move arrows for [recognition] were successfully rendered on screen.
     */
    fun markAnalysisDisplayed(recognition: RecognitionResult) {
        boardAbsentSinceMs = null
        consecutiveRejects = 0
        if (lastConfirmedSquares != recognition.squares) {
            previousConfirmedSquares = lastConfirmedSquares
            lastConfirmedSquares = recognition.squares
        }
        lastConfirmedOrientation = recognition.orientation
        lastConfirmedSideToMove = recognition.fen.sideToMove
        lastConfirmedGeometry = CachedBoardGeometry(
            corners = recognition.corners,
            frameWidth = recognition.frameWidth,
            frameHeight = recognition.frameHeight
        )
        isWaitingForOpponent = false
        hasDisplayedArrowsForCurrentPosition = true
    }

    /**
     * Clears state when the user explicitly taps the bubble to force analysis.
     */
    fun onManualTapStarted() {
        isWaitingForOpponent = false
        hasDisplayedArrowsForCurrentPosition = false
        consecutiveRejects = 0
        boardAbsentSinceMs = null
    }

    fun reset() {
        lastConfirmedSquares = null
        previousConfirmedSquares = null
        lastConfirmedOrientation = null
        lastConfirmedSideToMove = null
        lastConfirmedGeometry = null
        isWaitingForOpponent = false
        hasDisplayedArrowsForCurrentPosition = false
        boardAbsentSinceMs = null
        consecutiveRejects = 0
    }

    companion object {
        const val DEFAULT_BOARD_ABSENCE_EXPIRE_MS = 10_000L
        const val DEFAULT_CONSECUTIVE_REJECT_CLEAR_THRESHOLD = 2
    }
}
