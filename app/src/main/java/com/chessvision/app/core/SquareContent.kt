package com.chessvision.app.core

/**
 * Content of a single chessboard square matching the 13-class order of Fenshot's
 * tile classifier (`"1KQRBNPkqrbnp"`).
 */
enum class SquareContent(val fenChar: Char, val modelIndex: Int) {
    EMPTY('1', 0),
    WHITE_KING('K', 1),
    WHITE_QUEEN('Q', 2),
    WHITE_ROOK('R', 3),
    WHITE_BISHOP('B', 4),
    WHITE_KNIGHT('N', 5),
    WHITE_PAWN('P', 6),
    BLACK_KING('k', 7),
    BLACK_QUEEN('q', 8),
    BLACK_ROOK('r', 9),
    BLACK_BISHOP('b', 10),
    BLACK_KNIGHT('n', 11),
    BLACK_PAWN('p', 12);

    val isEmpty: Boolean
        get() = this == EMPTY

    val isPiece: Boolean
        get() = this != EMPTY

    val isWhite: Boolean
        get() = modelIndex in 1..6

    val isBlack: Boolean
        get() = modelIndex in 7..12

    companion object {
        const val MODEL_CLASS_LABELS = "1KQRBNPkqrbnp"
        const val CLASS_COUNT = 13
        const val BOARD_SQUARES = 64

        private val BY_FEN_CHAR = entries.associateBy { it.fenChar }
        private val BY_MODEL_INDEX = entries.sortedBy { it.modelIndex }.toTypedArray()

        fun fromModelIndex(index: Int): SquareContent {
            require(index in BY_MODEL_INDEX.indices) {
                "Invalid model class index $index; expected 0..${CLASS_COUNT - 1}."
            }
            return BY_MODEL_INDEX[index]
        }

        fun fromFenChar(ch: Char): SquareContent? = BY_FEN_CHAR[ch]

        /**
         * Maps `(rank, file)` where `rank` is `0..7` (rank 1..8) and `file` is `0..7` (`a..h`)
         * to A1..H8 square index `0..63`.
         */
        fun rankFileToIndex(rank: Int, file: Int): Int {
            require(rank in 0..7 && file in 0..7) {
                "Rank and file must be in 0..7, got rank=$rank, file=$file."
            }
            return rank * 8 + file
        }

        fun algebraicSquare(index: Int): String {
            require(index in 0 until BOARD_SQUARES) {
                "Square index must be in 0..63, got $index."
            }
            val rank = index / 8
            val file = index % 8
            return "${'a' + file}${'1' + rank}"
        }
    }
}
