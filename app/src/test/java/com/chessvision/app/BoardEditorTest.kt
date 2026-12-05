package com.chessvision.app

import com.chessvision.app.core.BoardEditorManager
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.BoardSnapshot
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionPostProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardEditorTest {

    private fun makeLowConfidenceRecognition(): com.chessvision.app.recognition.RecognitionResult {
        val probs = FloatArray(64 * 13)
        for (i in 0 until 64) {
            probs[i * 13 + SquareContent.EMPTY.modelIndex] = 0.96f
        }
        // e1 white king, e8 black king, e4 uncertain pawn (0.52)
        probs[4 * 13 + SquareContent.EMPTY.modelIndex] = 0f
        probs[4 * 13 + SquareContent.WHITE_KING.modelIndex] = 0.96f
        probs[60 * 13 + SquareContent.EMPTY.modelIndex] = 0f
        probs[60 * 13 + SquareContent.BLACK_KING.modelIndex] = 0.96f
        probs[28 * 13 + SquareContent.EMPTY.modelIndex] = 0f
        probs[28 * 13 + SquareContent.WHITE_PAWN.modelIndex] = 0.52f

        val pred = RecognitionPostProcessor.probsToTilePrediction(probs)
        return RecognitionPostProcessor.buildRecognitionResult(
            prediction = pred,
            corners = BoardCorners(0, 0, 400, 400),
            frameWidth = 400,
            frameHeight = 400,
            contested = false,
            confidenceThreshold = 0.70f
        )
    }

    @Test
    fun `manual square edit clears model confidence on edited square, updates FEN, and revalidates`() {
        val initialRec = makeLowConfidenceRecognition()
        assertFalse(initialRec.reliable)
        assertTrue(RecognitionIssue.LOW_CONFIDENCE in initialRec.validationIssues)

        val baseline = BoardSnapshot(
            recognitionResult = initialRec,
            activeFen = initialRec.fen,
            isSamplePosition = false,
            sideToMove = FenPosition.Side.WHITE,
            sampleOrientation = initialRec.orientation
        )
        val editor = BoardEditorManager(baseline)

        // Replace uncertain e4 (index 28) with White Queen
        val edited = editor.editSquare(
            current = baseline,
            squareIndex = 28,
            newContent = SquareContent.WHITE_QUEEN,
            confidenceThreshold = 0.70f
        )
        val rec = edited.recognitionResult!!
        assertEquals(SquareContent.WHITE_QUEEN, rec.squares[28])
        assertTrue(rec.manualOverrideMask[28])
        assertEquals(RecognitionPostProcessor.MANUAL_EDIT_CONFIDENCE_SENTINEL, rec.squareConfidences[28], 1e-5f)
        assertEquals("4k3/8/8/8/4Q3/8/8/4K3", rec.placement)
        assertEquals("4k3/8/8/8/4Q3/8/8/4K3 w - - 0 1", rec.fen.value)
        assertTrue(rec.reliable)
        assertTrue(rec.plausible)
        assertFalse(rec.needsReview)

        // Flipping keeps manualOverrideMask synchronized with rotated square index (63 - 28 = 35)
        val flipped = RecognitionPostProcessor.flipResultOrientation(rec, 0.70f)
        assertEquals(BoardOrientation.BLACK_BOTTOM, flipped.orientation)
        assertTrue(flipped.manualOverrideMask[35])
        assertEquals(SquareContent.WHITE_QUEEN, flipped.squares[35])
    }

    @Test
    fun `undo and reset restore previous and baseline states cleanly`() {
        val sample = FenPosition.SAMPLE_ANALYSIS_POSITION
        val baseline = BoardSnapshot(
            recognitionResult = null,
            activeFen = sample,
            isSamplePosition = true,
            sideToMove = sample.sideToMove,
            sampleOrientation = BoardOrientation.WHITE_BOTTOM
        )
        val editor = BoardEditorManager(baseline)
        assertFalse(editor.canUndo)
        assertNull(editor.undo())

        // Remove white king from e1 (index 4) -> implausible
        val step1 = editor.editSquare(baseline, 4, SquareContent.EMPTY, 0.70f)
        assertFalse(step1.activeFen.isPlausibleForChess())
        assertTrue(editor.canUndo)

        // Place white king on g1 (index 6) -> plausible again
        val step2 = editor.editSquare(step1, 6, SquareContent.WHITE_KING, 0.70f)
        assertTrue(step2.activeFen.isPlausibleForChess())

        val undone = editor.undo()!!
        assertEquals(step1.activeFen, undone.activeFen)

        val reset = editor.resetChanges()
        assertEquals(baseline.activeFen, reset.activeFen)
        assertFalse(editor.canUndo)
        assertFalse(editor.hasManualEdits)
    }
}
