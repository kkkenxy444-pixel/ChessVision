package com.chessvision.app.recognition

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenComposer
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.OrientationMode
import com.chessvision.app.core.SquareContent

/**
 * Converts `[64, 13]` softmax probabilities into structured 64-square predictions,
 * validates chess position plausibility, detects clipped boards, supports manual square edits,
 * and resolves orientation + FEN.
 */
object RecognitionPostProcessor {

    const val CONFIDENCE_FLOOR = 0.7f
    const val MAX_UNCERTAIN_SQUARES = 2
    const val TOLERANT_MEAN_CONFIDENCE_FLOOR = 0.90f
    const val UNRELIABLE_SQUARE_CONFIDENCE_FLOOR = 0.70f
    const val EMPTY_PLACEMENT = "8/8/8/8/8/8/8/8"
    const val MANUAL_EDIT_CONFIDENCE_SENTINEL = -1f
    private const val CLIP_MARGIN_PX = 4

    /**
     * Converts `[64 * 13]` classifier probabilities (A1..H8 rank order) into [TilePrediction].
     */
    fun probsToTilePrediction(probs: FloatArray): TilePrediction {
        val expectedLength = SquareContent.BOARD_SQUARES * SquareContent.CLASS_COUNT
        require(probs.size == expectedLength) {
            "Expected $expectedLength probability floats ([64, 13]), got ${probs.size}."
        }

        val squares = ArrayList<SquareContent>(SquareContent.BOARD_SQUARES)
        val confidences = FloatArray(SquareContent.BOARD_SQUARES)
        var sum = 0.0
        var minConf = Float.POSITIVE_INFINITY

        for (i in 0 until SquareContent.BOARD_SQUARES) {
            val base = i * SquareContent.CLASS_COUNT
            var bestClass = 0
            var bestProb = Float.NEGATIVE_INFINITY
            for (c in 0 until SquareContent.CLASS_COUNT) {
                val p = probs[base + c]
                if (p > bestProb) {
                    bestProb = p
                    bestClass = c
                }
            }
            squares.add(SquareContent.fromModelIndex(bestClass))
            confidences[i] = bestProb
            sum += bestProb
            if (bestProb < minConf) {
                minConf = bestProb
            }
        }

        val placement = FenComposer.squaresToPlacement(squares)
        return TilePrediction(
            placement = placement,
            squares = squares,
            confidences = confidences,
            meanConfidence = (sum / SquareContent.BOARD_SQUARES).toFloat(),
            minConfidence = minConf
        )
    }

    /**
     * Checks whether a placement satisfies the minimal single-king-per-side invariant.
     */
    fun hasOneKingPerSide(placement: String): Boolean {
        var whiteKings = 0
        var blackKings = 0
        for (ch in placement) {
            when (ch) {
                'K' -> whiteKings++
                'k' -> blackKings++
            }
        }
        return whiteKings == 1 && blackKings == 1
    }

    /**
     * Returns true when detected board corners extend materially outside the captured frame.
     */
    fun isBoardClipped(corners: BoardCorners, frameWidth: Int, frameHeight: Int): Boolean {
        if (frameWidth <= 0 || frameHeight <= 0) return false
        return corners.x0 < -CLIP_MARGIN_PX ||
            corners.y0 < -CLIP_MARGIN_PX ||
            corners.x1 > frameWidth + CLIP_MARGIN_PX ||
            corners.y1 > frameHeight + CLIP_MARGIN_PX
    }

    /**
     * Computes `(meanConfidence, minConfidence)` exclusively across model-predicted squares,
     * ignoring squares edited manually (`manualOverrideMask[i] == true`).
     */
    fun computeModelConfidenceStats(
        confidences: FloatArray,
        manualOverrideMask: BooleanArray
    ): Pair<Float, Float> {
        var sum = 0.0
        var count = 0
        var minConf = Float.POSITIVE_INFINITY
        for (i in confidences.indices) {
            if (i < manualOverrideMask.size && manualOverrideMask[i]) continue
            val c = confidences[i]
            if (c < 0f) continue
            sum += c
            count++
            if (c < minConf) {
                minConf = c
            }
        }
        return if (count == 0) {
            1f to 1f
        } else {
            (sum / count).toFloat() to minConf
        }
    }

    /**
     * Collects squares (in A1..H8 order) whose model confidence falls below [confidenceThreshold],
     * skipping manually edited squares. Squares marked in [unreliableSquareIndices] (covered > 60%
     * by an ignore region) are not counted as uncertain if they stay `>= UNRELIABLE_SQUARE_CONFIDENCE_FLOOR` (0.70).
     */
    fun computeUncertainSquares(
        confidences: FloatArray,
        manualOverrideMask: BooleanArray = BooleanArray(confidences.size) { false },
        confidenceThreshold: Float = CONFIDENCE_FLOOR,
        unreliableSquareIndices: Set<Int> = emptySet()
    ): List<UncertainSquare> {
        val uncertain = ArrayList<UncertainSquare>()
        for (i in confidences.indices) {
            if (i < manualOverrideMask.size && manualOverrideMask[i]) continue
            val conf = confidences[i]
            if (conf < 0f) continue
            val isBelow = if (i in unreliableSquareIndices) {
                conf < UNRELIABLE_SQUARE_CONFIDENCE_FLOOR
            } else {
                conf < confidenceThreshold
            }
            if (isBelow) {
                uncertain.add(
                    UncertainSquare(
                        square = SquareContent.algebraicSquare(i),
                        confidence = conf
                    )
                )
            }
        }
        return uncertain
    }

    /**
     * Evaluates confidence, alignment stability, edge clipping, and chess legality invariants.
     */
    fun validatePrediction(
        placement: String,
        squares: List<SquareContent>,
        minConfidence: Float,
        contested: Boolean,
        clipped: Boolean = false,
        confidenceThreshold: Float = CONFIDENCE_FLOOR,
        hasUncertainSquares: Boolean? = null
    ): List<RecognitionIssue> {
        val issues = ArrayList<RecognitionIssue>()
        val isLowConf = hasUncertainSquares ?: (minConfidence < confidenceThreshold)
        if (isLowConf) {
            issues.add(RecognitionIssue.LOW_CONFIDENCE)
        }
        if (contested) {
            issues.add(RecognitionIssue.CONTESTED_ALIGNMENT)
        }
        if (clipped) {
            issues.add(RecognitionIssue.CLIPPED_BOARD)
        }
        if (placement == EMPTY_PLACEMENT) {
            issues.add(RecognitionIssue.EMPTY_BOARD)
        }
        if (!hasOneKingPerSide(placement)) {
            issues.add(RecognitionIssue.MISSING_OR_EXTRA_KING)
        }

        var hasBackRankPawn = false
        var whitePieces = 0
        var blackPieces = 0
        for ((index, sq) in squares.withIndex()) {
            val rank = index / 8
            if ((rank == 0 || rank == 7) &&
                (sq == SquareContent.WHITE_PAWN || sq == SquareContent.BLACK_PAWN)
            ) {
                hasBackRankPawn = true
            }
            if (sq.isWhite) whitePieces++
            else if (sq.isBlack) blackPieces++
        }
        if (hasBackRankPawn) {
            issues.add(RecognitionIssue.PAWN_ON_BACK_RANK)
        }
        if (whitePieces > 16 || blackPieces > 16 || (whitePieces + blackPieces) > 32) {
            issues.add(RecognitionIssue.EXCESSIVE_PIECES)
        }
        return issues
    }

    /**
     * Builds the final [RecognitionResult] with orientation resolved, 64-square arrays synchronized,
     * castling inferred, and validation flags attached.
     */
    fun buildRecognitionResult(
        prediction: TilePrediction,
        corners: BoardCorners,
        frameWidth: Int,
        frameHeight: Int,
        contested: Boolean,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
        confidenceThreshold: Float = CONFIDENCE_FLOOR,
        orientationMode: OrientationMode = OrientationMode.AUTO,
        unreliableVisualSquares: Set<Int> = emptySet()
    ): RecognitionResult {
        val (resolvedPlacement, orientation) = when (orientationMode) {
            OrientationMode.AUTO -> FenComposer.resolveOrientation(prediction.placement)
            OrientationMode.MANUAL_WHITE -> prediction.placement to BoardOrientation.WHITE_BOTTOM
            OrientationMode.MANUAL_BLACK ->
                FenComposer.flipPlacement(prediction.placement) to BoardOrientation.BLACK_BOTTOM
        }

        val orientedSquares = if (orientation == BoardOrientation.BLACK_BOTTOM) {
            prediction.squares.asReversed()
        } else {
            prediction.squares
        }
        val orientedConfidences = if (orientation == BoardOrientation.BLACK_BOTTOM) {
            FloatArray(prediction.confidences.size) { i ->
                prediction.confidences[prediction.confidences.size - 1 - i]
            }
        } else {
            prediction.confidences.copyOf()
        }
        val orientedUnreliable = if (orientation == BoardOrientation.BLACK_BOTTOM) {
            unreliableVisualSquares.map { SquareContent.BOARD_SQUARES - 1 - it }.toSet()
        } else {
            unreliableVisualSquares.toSet()
        }
        val manualMask = BooleanArray(SquareContent.BOARD_SQUARES) { false }

        return evaluateResult(
            placement = resolvedPlacement,
            squares = orientedSquares,
            squareConfidences = orientedConfidences,
            manualOverrideMask = manualMask,
            orientation = orientation,
            sideToMove = sideToMove,
            contested = contested,
            clipped = isBoardClipped(corners, frameWidth, frameHeight),
            confidenceThreshold = confidenceThreshold,
            corners = corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            unreliableSquareIndices = orientedUnreliable
        )
    }

    /**
     * Applies a manual edit to [squareIndex] (`0..63`, A1..H8 order), clears model confidence on that
     * square ([MANUAL_EDIT_CONFIDENCE_SENTINEL]), recomputes FEN & placement, and re-runs validation.
     */
    fun applyManualSquareEdit(
        result: RecognitionResult,
        squareIndex: Int,
        newContent: SquareContent,
        confidenceThreshold: Float = CONFIDENCE_FLOOR
    ): RecognitionResult {
        require(squareIndex in 0 until SquareContent.BOARD_SQUARES) {
            "Square index must be in 0..63, got $squareIndex."
        }
        val updatedSquares = result.squares.toMutableList()
        updatedSquares[squareIndex] = newContent

        val updatedConfidences = result.squareConfidences.copyOf()
        updatedConfidences[squareIndex] = MANUAL_EDIT_CONFIDENCE_SENTINEL

        val updatedMask = result.manualOverrideMask.copyOf()
        updatedMask[squareIndex] = true

        val updatedPlacement = FenComposer.squaresToPlacement(updatedSquares)
        val contested = RecognitionIssue.CONTESTED_ALIGNMENT in result.validationIssues
        val clipped = RecognitionIssue.CLIPPED_BOARD in result.validationIssues

        return evaluateResult(
            placement = updatedPlacement,
            squares = updatedSquares,
            squareConfidences = updatedConfidences,
            manualOverrideMask = updatedMask,
            orientation = result.orientation,
            sideToMove = result.fen.sideToMove,
            contested = contested,
            clipped = clipped,
            confidenceThreshold = confidenceThreshold,
            corners = result.corners,
            frameWidth = result.frameWidth,
            frameHeight = result.frameHeight,
            unreliableSquareIndices = result.unreliableSquareIndices
        )
    }

    /**
     * Re-evaluates [result] against a new [confidenceThreshold] without altering squares or edits.
     */
    fun revalidateWithThreshold(
        result: RecognitionResult,
        confidenceThreshold: Float
    ): RecognitionResult {
        val contested = RecognitionIssue.CONTESTED_ALIGNMENT in result.validationIssues
        val clipped = RecognitionIssue.CLIPPED_BOARD in result.validationIssues
        return evaluateResult(
            placement = result.placement,
            squares = result.squares,
            squareConfidences = result.squareConfidences,
            manualOverrideMask = result.manualOverrideMask,
            orientation = result.orientation,
            sideToMove = result.fen.sideToMove,
            contested = contested,
            clipped = clipped,
            confidenceThreshold = confidenceThreshold,
            corners = result.corners,
            frameWidth = result.frameWidth,
            frameHeight = result.frameHeight,
            unreliableSquareIndices = result.unreliableSquareIndices
        )
    }

    /**
     * Rotates an existing [RecognitionResult] 180 degrees manually and recomputes FEN and
     * validation flags (back-rank pawns, castling rights, orientation, manual edit mask).
     */
    fun flipResultOrientation(
        result: RecognitionResult,
        confidenceThreshold: Float = CONFIDENCE_FLOOR
    ): RecognitionResult {
        val flippedPlacement = FenComposer.flipPlacement(result.placement)
        val flippedSquares = result.squares.asReversed()
        val flippedConfidences = FloatArray(result.squareConfidences.size) { i ->
            result.squareConfidences[result.squareConfidences.size - 1 - i]
        }
        val flippedMask = BooleanArray(result.manualOverrideMask.size) { i ->
            result.manualOverrideMask[result.manualOverrideMask.size - 1 - i]
        }
        val flippedUnreliable = result.unreliableSquareIndices
            .map { SquareContent.BOARD_SQUARES - 1 - it }
            .toSet()
        val nextOrientation = if (result.orientation == BoardOrientation.WHITE_BOTTOM) {
            BoardOrientation.BLACK_BOTTOM
        } else {
            BoardOrientation.WHITE_BOTTOM
        }
        val contested = RecognitionIssue.CONTESTED_ALIGNMENT in result.validationIssues
        val clipped = RecognitionIssue.CLIPPED_BOARD in result.validationIssues

        return evaluateResult(
            placement = flippedPlacement,
            squares = flippedSquares,
            squareConfidences = flippedConfidences,
            manualOverrideMask = flippedMask,
            orientation = nextOrientation,
            sideToMove = result.fen.sideToMove,
            contested = contested,
            clipped = clipped,
            confidenceThreshold = confidenceThreshold,
            corners = result.corners,
            frameWidth = result.frameWidth,
            frameHeight = result.frameHeight,
            unreliableSquareIndices = flippedUnreliable
        )
    }

    private fun evaluateResult(
        placement: String,
        squares: List<SquareContent>,
        squareConfidences: FloatArray,
        manualOverrideMask: BooleanArray,
        orientation: BoardOrientation,
        sideToMove: FenPosition.Side,
        contested: Boolean,
        clipped: Boolean,
        confidenceThreshold: Float,
        corners: BoardCorners,
        frameWidth: Int,
        frameHeight: Int,
        unreliableSquareIndices: Set<Int> = emptySet()
    ): RecognitionResult {
        val (meanConf, minConf) = computeModelConfidenceStats(squareConfidences, manualOverrideMask)
        val uncertainSquares = computeUncertainSquares(
            confidences = squareConfidences,
            manualOverrideMask = manualOverrideMask,
            confidenceThreshold = confidenceThreshold,
            unreliableSquareIndices = unreliableSquareIndices
        )
        val hasUncertain = uncertainSquares.isNotEmpty()
        val fen = FenComposer.composeFen(placement, sideToMove)
        val issues = validatePrediction(
            placement = placement,
            squares = squares,
            minConfidence = minConf,
            contested = contested,
            clipped = clipped,
            confidenceThreshold = confidenceThreshold,
            hasUncertainSquares = hasUncertain
        )
        val reliable = !hasUncertain && !contested && !clipped
        val plausible = RecognitionIssue.EMPTY_BOARD !in issues &&
            RecognitionIssue.MISSING_OR_EXTRA_KING !in issues &&
            RecognitionIssue.PAWN_ON_BACK_RANK !in issues &&
            RecognitionIssue.EXCESSIVE_PIECES !in issues

        return RecognitionResult(
            fen = fen,
            placement = placement,
            squares = squares,
            squareConfidences = squareConfidences,
            meanConfidence = meanConf,
            minConfidence = minConf,
            reliable = reliable,
            plausible = plausible,
            orientation = orientation,
            needsReview = !reliable || !plausible || issues.isNotEmpty(),
            validationIssues = issues,
            corners = corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            manualOverrideMask = manualOverrideMask,
            unreliableSquareIndices = unreliableSquareIndices,
            uncertainSquares = uncertainSquares
        )
    }
}
