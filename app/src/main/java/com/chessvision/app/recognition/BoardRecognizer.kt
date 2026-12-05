package com.chessvision.app.recognition

import com.chessvision.app.core.FenPosition

/**
 * Contract for recognizing chessboard positions from captured frames.
 * Implementation is deferred to Milestone 2+.
 */
interface BoardRecognizer {
    fun isReady(): Boolean
    fun emptyBoard(): FenPosition = FenPosition.EMPTY_BOARD
}
