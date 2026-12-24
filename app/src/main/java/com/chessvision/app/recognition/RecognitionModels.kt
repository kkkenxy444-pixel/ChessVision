package com.chessvision.app.recognition

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import kotlin.math.roundToInt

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
 * Cached chessboard bounding box paired with the detection frame size it was measured in.
 * Enables proportional coordinate mapping onto raw screen Bitmaps for fast-path cropping
 * and visual change detection.
 */
data class CachedBoardGeometry(
    val corners: BoardCorners,
    val frameWidth: Int,
    val frameHeight: Int
) {
    fun scaleToFrame(targetWidth: Int, targetHeight: Int): BoardCorners? {
        if (frameWidth <= 0 || frameHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
            return null
        }
        val sx = targetWidth.toFloat() / frameWidth.toFloat()
        val sy = targetHeight.toFloat() / frameHeight.toFloat()
        val x0 = (corners.x0 * sx).roundToInt()
        val y0 = (corners.y0 * sy).roundToInt()
        val x1 = (corners.x1 * sx).roundToInt()
        val y1 = (corners.y1 * sy).roundToInt()
        if (x1 <= x0 || y1 <= y0) return null
        return BoardCorners(x0 = x0, y0 = y0, x1 = x1, y1 = y1)
    }

    fun isCompatibleWithFrame(targetWidth: Int, targetHeight: Int): Boolean {
        if (frameWidth <= 0 || frameHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
            return false
        }
        val sameOrientation = (frameHeight >= frameWidth) == (targetHeight >= targetWidth)
        if (!sameOrientation) return false
        val mapped = scaleToFrame(targetWidth, targetHeight) ?: return false
        return mapped.x0 >= 0 &&
            mapped.y0 >= 0 &&
            mapped.x1 <= targetWidth &&
            mapped.y1 <= targetHeight &&
            mapped.width >= MIN_BOARD_DIM &&
            mapped.height >= MIN_BOARD_DIM
    }

    companion object {
        private const val MIN_BOARD_DIM = 32
    }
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
    val manualOverrideMask: BooleanArray = BooleanArray(SquareContent.BOARD_SQUARES) { false }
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
            manualOverrideMask.contentEquals(other.manualOverrideMask)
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
        return result
    }
}
