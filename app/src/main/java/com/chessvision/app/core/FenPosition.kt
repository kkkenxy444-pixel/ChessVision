package com.chessvision.app.core

/**
 * Represents a validated chess board state encoded in Forsyth-Edwards Notation (FEN).
 */
data class FenPosition(val value: String) {

    enum class Side(val fenToken: String) {
        WHITE("w"),
        BLACK("b")
    }

    val placement: String
    val sideToMove: Side
    val castlingRights: String
    val enPassantSquare: String
    val halfmoveClock: Int
    val fullmoveNumber: Int
    val squares: List<SquareContent>

    init {
        val trimmed = value.trim()
        require(trimmed.isNotEmpty()) { "FEN string must not be blank." }
        val fields = trimmed.split(Regex("\\s+"))
        require(fields.size == 6) {
            "FEN must have exactly 6 space-separated fields, got ${fields.size}."
        }
        placement = fields[0]
        squares = parseAndValidatePlacement(placement)
        sideToMove = validateActiveColor(fields[1])
        castlingRights = validateCastling(fields[2])
        enPassantSquare = validateEnPassant(fields[3], sideToMove, squares)
        halfmoveClock = validateHalfmove(fields[4])
        fullmoveNumber = validateFullmove(fields[5])
    }

    /**
     * Returns the piece or empty state at `(rank, file)` where `rank` is `0..7` (rank 1..8)
     * and `file` is `0..7` (`a..h`).
     */
    fun squareAt(rank: Int, file: Int): SquareContent =
        squares[SquareContent.rankFileToIndex(rank, file)]

    /**
     * Returns the piece or empty state at an algebraic coordinate such as `"e4"`.
     */
    fun squareAt(algebraic: String): SquareContent {
        require(algebraic.length == 2 && algebraic[0] in 'a'..'h' && algebraic[1] in '1'..'8') {
            "Invalid algebraic coordinate '$algebraic'."
        }
        return squareAt(rank = algebraic[1] - '1', file = algebraic[0] - 'a')
    }

    /**
     * Returns true if the board contains exactly one white king ('K') and one black king ('k').
     */
    fun hasBothKings(): Boolean {
        var whiteKings = 0
        var blackKings = 0
        for (sq in squares) {
            when (sq) {
                SquareContent.WHITE_KING -> whiteKings++
                SquareContent.BLACK_KING -> blackKings++
                else -> Unit
            }
        }
        return whiteKings == 1 && blackKings == 1
    }

    /**
     * Returns true if no pawns appear on rank 1 or rank 8.
     */
    fun hasNoBackRankPawns(): Boolean {
        for (file in 0..7) {
            val rank1 = squareAt(0, file)
            val rank8 = squareAt(7, file)
            if (rank1 == SquareContent.WHITE_PAWN || rank1 == SquareContent.BLACK_PAWN ||
                rank8 == SquareContent.WHITE_PAWN || rank8 == SquareContent.BLACK_PAWN
            ) {
                return false
            }
        }
        return true
    }

    /**
     * Returns true if total and per-side piece counts do not exceed standard chess limits.
     */
    fun hasValidPieceCounts(): Boolean {
        var whitePieces = 0
        var blackPieces = 0
        for (sq in squares) {
            if (sq.isWhite) whitePieces++
            else if (sq.isBlack) blackPieces++
        }
        return whitePieces in 1..16 && blackPieces in 1..16 && (whitePieces + blackPieces) <= 32
    }

    /**
     * Returns true when every declared castling right corresponds to king and rook on their
     * standard home squares.
     */
    fun hasConsistentCastlingRights(): Boolean {
        if (castlingRights == "-") return true
        if ('K' in castlingRights &&
            (squareAt("e1") != SquareContent.WHITE_KING || squareAt("h1") != SquareContent.WHITE_ROOK)
        ) {
            return false
        }
        if ('Q' in castlingRights &&
            (squareAt("e1") != SquareContent.WHITE_KING || squareAt("a1") != SquareContent.WHITE_ROOK)
        ) {
            return false
        }
        if ('k' in castlingRights &&
            (squareAt("e8") != SquareContent.BLACK_KING || squareAt("h8") != SquareContent.BLACK_ROOK)
        ) {
            return false
        }
        if ('q' in castlingRights &&
            (squareAt("e8") != SquareContent.BLACK_KING || squareAt("a8") != SquareContent.BLACK_ROOK)
        ) {
            return false
        }
        return true
    }

    /**
     * Returns true if the position satisfies structural chess plausibility invariants:
     * one king per side, no back-rank pawns, and legal piece counts.
     */
    fun isPlausibleForChess(): Boolean =
        hasBothKings() && hasNoBackRankPawns() && hasValidPieceCounts()

    companion object {
        private val PIECE_CHARS = setOf('p', 'n', 'b', 'r', 'q', 'k', 'P', 'N', 'B', 'R', 'Q', 'K')
        private val CASTLING_REGEX = Regex("^(-|K?Q?k?q?)$")

        val EMPTY_BOARD = FenPosition("8/8/8/8/8/8/8/8 w - - 0 1")
        val STARTING_POSITION = FenPosition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        val SAMPLE_ANALYSIS_POSITION = FenPosition(
            "r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 2 3"
        )

        fun parse(fen: String): Result<FenPosition> = runCatching { FenPosition(fen) }

        fun isValid(fen: String): Boolean = parse(fen).isSuccess

        fun parsePlayable(fen: String): FenPosition {
            val position = FenPosition(fen.trim())
            require(position.hasBothKings()) {
                "Playable FEN must contain exactly one white king and one black king."
            }
            return position
        }

        private fun parseAndValidatePlacement(placement: String): List<SquareContent> {
            val ranks = placement.split('/')
            require(ranks.size == 8) { "FEN piece placement must have 8 ranks." }
            val board = MutableList(SquareContent.BOARD_SQUARES) { SquareContent.EMPTY }

            for ((fenRankIdx, rankStr) in ranks.withIndex()) {
                require(rankStr.isNotEmpty()) { "FEN rank ${fenRankIdx + 1} must not be empty." }
                val boardRank = 7 - fenRankIdx
                var file = 0
                var prevWasDigit = false
                for (ch in rankStr) {
                    when {
                        ch in '1'..'8' -> {
                            require(!prevWasDigit) {
                                "FEN rank ${fenRankIdx + 1} has consecutive digits."
                            }
                            val emptyCount = ch - '0'
                            require(file + emptyCount <= 8) {
                                "FEN rank ${fenRankIdx + 1} exceeds 8 squares."
                            }
                            file += emptyCount
                            prevWasDigit = true
                        }
                        ch in PIECE_CHARS -> {
                            require(file < 8) {
                                "FEN rank ${fenRankIdx + 1} exceeds 8 squares."
                            }
                            val content = SquareContent.fromFenChar(ch)
                                ?: throw IllegalArgumentException("Unknown piece '$ch'.")
                            board[SquareContent.rankFileToIndex(boardRank, file)] = content
                            file += 1
                            prevWasDigit = false
                        }
                        else -> throw IllegalArgumentException(
                            "Invalid character '$ch' in FEN rank ${fenRankIdx + 1}."
                        )
                    }
                }
                require(file == 8) {
                    "FEN rank ${fenRankIdx + 1} must cover 8 squares, got $file."
                }
            }
            return board
        }

        private fun validateActiveColor(color: String): Side = when (color) {
            "w" -> Side.WHITE
            "b" -> Side.BLACK
            else -> throw IllegalArgumentException("Invalid active color '$color'; expected 'w' or 'b'.")
        }

        private fun validateCastling(castling: String): String {
            require(castling.isNotEmpty() && CASTLING_REGEX.matches(castling)) {
                "Invalid castling availability '$castling'."
            }
            return castling
        }

        private fun validateEnPassant(
            ep: String,
            side: Side,
            squares: List<SquareContent>
        ): String {
            if (ep == "-") return ep
            require(ep.length == 2 && ep[0] in 'a'..'h') {
                "Invalid en passant square '$ep'."
            }
            val expectedRankChar = if (side == Side.WHITE) '6' else '3'
            require(ep[1] == expectedRankChar) {
                "En passant square '$ep' is inconsistent with active color $side."
            }
            val file = ep[0] - 'a'
            val targetRank = ep[1] - '1'
            require(squares[SquareContent.rankFileToIndex(targetRank, file)].isEmpty) {
                "En passant square '$ep' must be empty."
            }
            return ep
        }

        private fun validateHalfmove(halfmove: String): Int {
            val count = halfmove.toIntOrNull()
            require(count != null && count >= 0) {
                "Invalid halfmove clock '$halfmove'."
            }
            return count
        }

        private fun validateFullmove(fullmove: String): Int {
            val count = fullmove.toIntOrNull()
            require(count != null && count >= 1) {
                "Invalid fullmove number '$fullmove'."
            }
            return count
        }
    }
}
