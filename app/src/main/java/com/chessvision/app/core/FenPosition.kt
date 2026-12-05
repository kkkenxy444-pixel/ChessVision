package com.chessvision.app.core

/**
 * Represents a validated chess board state encoded in Forsyth-Edwards Notation (FEN).
 */
data class FenPosition(val value: String) {

    enum class Side {
        WHITE,
        BLACK
    }

    val sideToMove: Side

    init {
        val trimmed = value.trim()
        require(trimmed.isNotEmpty()) { "FEN string must not be blank." }
        val fields = trimmed.split(Regex("\\s+"))
        require(fields.size == 6) {
            "FEN must have exactly 6 space-separated fields, got ${fields.size}."
        }
        validatePlacement(fields[0])
        sideToMove = validateActiveColor(fields[1])
        validateCastling(fields[2])
        validateEnPassant(fields[3], sideToMove)
        validateHalfmove(fields[4])
        validateFullmove(fields[5])
    }

    /**
     * Returns true if the board contains exactly one white king ('K') and one black king ('k'),
     * which is required for legal engine analysis.
     */
    fun hasBothKings(): Boolean {
        val placement = value.trim().substringBefore(' ')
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

    companion object {
        val EMPTY_BOARD = FenPosition("8/8/8/8/8/8/8/8 w - - 0 1")
        val STARTING_POSITION = FenPosition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        val SAMPLE_ANALYSIS_POSITION = FenPosition(
            "r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 2 3"
        )

        private val PIECE_CHARS = setOf('p', 'n', 'b', 'r', 'q', 'k', 'P', 'N', 'B', 'R', 'Q', 'K')
        private val CASTLING_REGEX = Regex("^(-|K?Q?k?q?)$")

        fun isValid(fen: String): Boolean = runCatching { FenPosition(fen) }.isSuccess

        fun parsePlayable(fen: String): FenPosition {
            val position = FenPosition(fen.trim())
            require(position.hasBothKings()) {
                "Playable FEN must contain exactly one white king and one black king."
            }
            return position
        }

        private fun validatePlacement(placement: String) {
            val ranks = placement.split('/')
            require(ranks.size == 8) { "FEN piece placement must have 8 ranks." }
            for ((index, rank) in ranks.withIndex()) {
                require(rank.isNotEmpty()) { "FEN rank ${index + 1} must not be empty." }
                var fileCount = 0
                var prevWasDigit = false
                for (ch in rank) {
                    when {
                        ch in '1'..'8' -> {
                            require(!prevWasDigit) {
                                "FEN rank ${index + 1} has consecutive digits."
                            }
                            fileCount += ch - '0'
                            prevWasDigit = true
                        }
                        ch in PIECE_CHARS -> {
                            fileCount += 1
                            prevWasDigit = false
                        }
                        else -> throw IllegalArgumentException(
                            "Invalid character '$ch' in FEN rank ${index + 1}."
                        )
                    }
                }
                require(fileCount == 8) {
                    "FEN rank ${index + 1} must cover 8 squares, got $fileCount."
                }
            }
        }

        private fun validateActiveColor(color: String): Side = when (color) {
            "w" -> Side.WHITE
            "b" -> Side.BLACK
            else -> throw IllegalArgumentException("Invalid active color '$color'; expected 'w' or 'b'.")
        }

        private fun validateCastling(castling: String) {
            require(castling.isNotEmpty() && CASTLING_REGEX.matches(castling)) {
                "Invalid castling availability '$castling'."
            }
        }

        private fun validateEnPassant(ep: String, side: Side) {
            if (ep == "-") return
            require(ep.length == 2 && ep[0] in 'a'..'h') {
                "Invalid en passant square '$ep'."
            }
            val expectedRank = if (side == Side.WHITE) '6' else '3'
            require(ep[1] == expectedRank) {
                "En passant square '$ep' is inconsistent with active color $side."
            }
        }

        private fun validateHalfmove(halfmove: String) {
            val count = halfmove.toIntOrNull()
            require(count != null && count >= 0) {
                "Invalid halfmove clock '$halfmove'."
            }
        }

        private fun validateFullmove(fullmove: String) {
            val count = fullmove.toIntOrNull()
            require(count != null && count >= 1) {
                "Invalid fullmove number '$fullmove'."
            }
        }
    }
}
