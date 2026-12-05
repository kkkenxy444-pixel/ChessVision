package com.chessvision.app.core

/**
 * Represents a chess board state encoded in Forsyth-Edwards Notation (FEN).
 */
data class FenPosition(val value: String) {
    init {
        require(value.isNotBlank()) { "FEN string must not be blank." }
    }

    companion object {
        val EMPTY_BOARD = FenPosition("8/8/8/8/8/8/8/8 w - - 0 1")
        val STARTING_POSITION = FenPosition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
    }
}
