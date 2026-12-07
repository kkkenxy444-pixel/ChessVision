package com.chessvision.app.recognition

import com.chessvision.app.core.BoardColorFingerprint
import com.chessvision.app.core.BoardLockMode
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent

/**
 * Execution path taken by [ChessBoardRecognizer] for a given frame.
 */
enum class RecognitionPath(val label: String) {
    FULL_PIPELINE("full"),
    LOCKED_FAST_PATH("fast"),
    LOCKED_FALLBACK("fallback")
}

/**
 * Summary of ONNX-confidence-guided local bounding-box refinement.
 */
data class BoxRefinementReport(
    val used: Boolean = false,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
    val sizeDelta: Int = 0,
    val meanBefore: Float = 0f,
    val meanAfter: Float = 0f,
    val candidatesEvaluated: Int = 0,
    val durationMs: Long = 0L,
    val timedOut: Boolean = false
)

/**
 * Diagnostic metadata emitted alongside every recognition attempt, including when no board is found.
 */
data class RecognitionDiagnostics(
    val path: RecognitionPath = RecognitionPath.FULL_PIPELINE,
    val boardness: Float? = null,
    val lockValidationFailed: Boolean = false,
    val manualLockFallbackTriggered: Boolean = false,
    val lockedAreaBoardness: Float? = null,
    val lockMode: BoardLockMode = BoardLockMode.NONE,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val refinement: BoxRefinementReport = BoxRefinementReport()
)

/**
 * Combined recognition result and diagnostic metadata.
 */
data class RecognitionOutcome(
    val result: RecognitionResult?,
    val diagnostics: RecognitionDiagnostics
)

/**
 * Axis-aligned bounding box of a detected chessboard in grayscale image coordinates.
 */
data class BoardCorners(
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int
) {
    val width: Int get() = x1 - x0
    val height: Int get() = y1 - y0
}

/**
 * Row-major grayscale image buffer with pixel luma values in `[0f, 255f]`.
 */
class GrayImage(
    val data: FloatArray,
    val width: Int,
    val height: Int
) {
    init {
        require(width >= 0 && height >= 0) {
            "Image dimensions must be non-negative: ${width}x$height"
        }
        require(data.size == width * height) {
            "GrayImage buffer size ${data.size} does not match ${width}x$height"
        }
    }
}

/**
 * Validation flags explaining why a recognized board requires user review or rejection.
 */
enum class RecognitionIssue {
    LOW_CONFIDENCE,
    CONTESTED_ALIGNMENT,
    CLIPPED_BOARD,
    EMPTY_BOARD,
    MISSING_OR_EXTRA_KING,
    PAWN_ON_BACK_RANK,
    EXCESSIVE_PIECES
}

/**
 * A board square whose model confidence fell below the acceptance threshold.
 */
data class UncertainSquare(
    val square: String,
    val confidence: Float
)

/**
 * Raw 64-square prediction from the tile classifier before orientation and FEN composition.
 */
data class TilePrediction(
    val placement: String,
    val squares: List<SquareContent>,
    val confidences: FloatArray,
    val meanConfidence: Float,
    val minConfidence: Float
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TilePrediction) return false
        return placement == other.placement &&
            squares == other.squares &&
            confidences.contentEquals(other.confidences) &&
            meanConfidence == other.meanConfidence &&
            minConfidence == other.minConfidence
    }

    override fun hashCode(): Int {
        var result = placement.hashCode()
        result = 31 * result + squares.hashCode()
        result = 31 * result + confidences.contentHashCode()
        result = 31 * result + meanConfidence.hashCode()
        result = 31 * result + minConfidence.hashCode()
        return result
    }
}

/**
 * Complete board recognition output ready for validation, UI display, and Stockfish analysis.
 *
 * [squares], [squareConfidences], and [manualOverrideMask] are stored in A1..H8 rank-major order
 * (`rank * 8 + file`) synchronized with [fen] and [orientation].
 * Any square with `manualOverrideMask[i] == true` was edited manually by the user and must not
 * be interpreted as a model confidence prediction.
 */
data class RecognitionResult(
    val fen: FenPosition,
    val placement: String,
    val squares: List<SquareContent>,
    val squareConfidences: FloatArray,
    val meanConfidence: Float,
    val minConfidence: Float,
    val reliable: Boolean,
    val plausible: Boolean,
    val orientation: BoardOrientation,
    val needsReview: Boolean,
    val validationIssues: List<RecognitionIssue>,
    val corners: BoardCorners,
    val frameWidth: Int,
    val frameHeight: Int,
    val manualOverrideMask: BooleanArray = BooleanArray(SquareContent.BOARD_SQUARES) { false },
    val recognitionPath: RecognitionPath = RecognitionPath.FULL_PIPELINE,
    val boardnessScore: Float? = null,
    val lockValidationFailed: Boolean = false,
    val colorFingerprint: BoardColorFingerprint? = null,
    val unreliableSquareIndices: Set<Int> = emptySet(),
    val uncertainSquares: List<UncertainSquare> = emptyList()
) {
    val hasManualEdits: Boolean
        get() = manualOverrideMask.any { it }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RecognitionResult) return false
        return fen == other.fen &&
            placement == other.placement &&
            squares == other.squares &&
            squareConfidences.contentEquals(other.squareConfidences) &&
            meanConfidence == other.meanConfidence &&
            minConfidence == other.minConfidence &&
            reliable == other.reliable &&
            plausible == other.plausible &&
            orientation == other.orientation &&
            needsReview == other.needsReview &&
            validationIssues == other.validationIssues &&
            corners == other.corners &&
            frameWidth == other.frameWidth &&
            frameHeight == other.frameHeight &&
            manualOverrideMask.contentEquals(other.manualOverrideMask) &&
            recognitionPath == other.recognitionPath &&
            boardnessScore == other.boardnessScore &&
            lockValidationFailed == other.lockValidationFailed &&
            colorFingerprint == other.colorFingerprint &&
            unreliableSquareIndices == other.unreliableSquareIndices &&
            uncertainSquares == other.uncertainSquares
    }

    override fun hashCode(): Int {
        var result = fen.hashCode()
        result = 31 * result + placement.hashCode()
        result = 31 * result + squares.hashCode()
        result = 31 * result + squareConfidences.contentHashCode()
        result = 31 * result + meanConfidence.hashCode()
        result = 31 * result + minConfidence.hashCode()
        result = 31 * result + reliable.hashCode()
        result = 31 * result + plausible.hashCode()
        result = 31 * result + orientation.hashCode()
        result = 31 * result + needsReview.hashCode()
        result = 31 * result + validationIssues.hashCode()
        result = 31 * result + corners.hashCode()
        result = 31 * result + frameWidth
        result = 31 * result + frameHeight
        result = 31 * result + manualOverrideMask.contentHashCode()
        result = 31 * result + recognitionPath.hashCode()
        result = 31 * result + (boardnessScore?.hashCode() ?: 0)
        result = 31 * result + lockValidationFailed.hashCode()
        result = 31 * result + (colorFingerprint?.hashCode() ?: 0)
        result = 31 * result + unreliableSquareIndices.hashCode()
        result = 31 * result + uncertainSquares.hashCode()
        return result
    }
}
