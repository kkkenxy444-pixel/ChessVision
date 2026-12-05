package com.chessvision.app.core

import com.chessvision.app.recognition.RecognitionPostProcessor
import com.chessvision.app.recognition.RecognitionResult

/**
 * Immutable snapshot of the active board state for Undo and Reset Changes operations.
 */
data class BoardSnapshot(
    val recognitionResult: RecognitionResult?,
    val activeFen: FenPosition,
    val isSamplePosition: Boolean,
    val sideToMove: FenPosition.Side,
    val sampleOrientation: BoardOrientation
)

/**
 * Manages manual per-square board edits, Undo history, and Reset Changes without losing
 * recognition metadata or corrupting orientation/coordinates.
 */
class BoardEditorManager(initialSnapshot: BoardSnapshot) {

    private var baseline: BoardSnapshot = initialSnapshot
    private val undoStack = ArrayDeque<BoardSnapshot>()

    val canUndo: Boolean
        get() = undoStack.isNotEmpty()

    val hasManualEdits: Boolean
        get() = undoStack.isNotEmpty()

    fun setBaseline(snapshot: BoardSnapshot) {
        baseline = snapshot
        undoStack.clear()
    }

    fun editSquare(
        current: BoardSnapshot,
        squareIndex: Int,
        newContent: SquareContent,
        confidenceThreshold: Float
    ): BoardSnapshot {
        require(squareIndex in 0 until SquareContent.BOARD_SQUARES) {
            "Square index must be in 0..63, got $squareIndex."
        }
        val currentSquares = current.recognitionResult?.squares ?: current.activeFen.squares
        if (currentSquares[squareIndex] == newContent) {
            return current
        }

        undoStack.addLast(current)

        val updatedRec = current.recognitionResult?.let { rec ->
            RecognitionPostProcessor.applyManualSquareEdit(
                result = rec,
                squareIndex = squareIndex,
                newContent = newContent,
                confidenceThreshold = confidenceThreshold
            )
        }

        val updatedFen = if (updatedRec != null) {
            updatedRec.fen
        } else {
            val mutable = current.activeFen.squares.toMutableList()
            mutable[squareIndex] = newContent
            val placement = FenComposer.squaresToPlacement(mutable)
            FenComposer.composeFen(placement, current.sideToMove)
        }

        return current.copy(
            recognitionResult = updatedRec,
            activeFen = updatedFen,
            isSamplePosition = false
        )
    }

    fun undo(): BoardSnapshot? {
        if (undoStack.isEmpty()) return null
        return undoStack.removeLast()
    }

    fun resetChanges(): BoardSnapshot {
        undoStack.clear()
        return baseline
    }
}
