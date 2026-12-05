package com.chessvision.app.core

/**
 * Perspective from which a chessboard image was captured.
 */
enum class BoardOrientation {
    WHITE_BOTTOM,
    BLACK_BOTTOM
}

/**
 * Helpers for converting 64-square predictions into full FEN strings, inferring
 * castling rights, and resolving board orientation from pawn-advance direction.
 * Ported from Fenshot (`fen.ts` and `compose.ts`).
 */
object FenComposer {

    /**
     * Encodes 64 squares in A1..H8 rank-major order (`rank * 8 + file`) into a
     * run-length compressed FEN piece placement string (ranks 8..1).
     */
    fun squaresToPlacement(squares: List<SquareContent>): String {
        require(squares.size == SquareContent.BOARD_SQUARES) {
            "Expected 64 squares, got ${squares.size}."
        }
        val ranks = ArrayList<String>(8)
        for (rank in 7 downTo 0) {
            val sb = StringBuilder(8)
            var emptyRun = 0
            for (file in 0..7) {
                val sq = squares[rank * 8 + file]
                if (sq.isEmpty) {
                    emptyRun++
                } else {
                    if (emptyRun > 0) {
                        sb.append(emptyRun)
                        emptyRun = 0
                    }
                    sb.append(sq.fenChar)
                }
            }
            if (emptyRun > 0) {
                sb.append(emptyRun)
            }
            ranks.add(sb.toString())
        }
        return ranks.joinToString("/")
    }

    /**
     * Expands a FEN piece placement string into 64 squares in A1..H8 rank-major order.
     */
    fun placementToSquares(placement: String): List<SquareContent> {
        val dummyFen = "$placement w - - 0 1"
        return FenPosition(dummyFen).squares
    }

    /**
     * Mirrors a FEN piece placement 180 degrees (used when a board was captured
     * with Black at the bottom).
     */
    fun flipPlacement(placement: String): String {
        return placement
            .split('/')
            .reversed()
            .joinToString("/") { rank -> rank.reversed() }
    }

    /**
     * Infers board orientation from pawn-advance direction: in natural chess positions
     * white pawns have a lower mean rank than black pawns. If inverted, returns the
     * 180-degree rotated placement and [BoardOrientation.BLACK_BOTTOM].
     */
    fun resolveOrientation(placement: String): Pair<String, BoardOrientation> {
        fun naturalness(p: String): Double? {
            val ranks = p.split('/')
            if (ranks.size != 8) return null
            var whiteSum = 0.0
            var whiteCount = 0
            var blackSum = 0.0
            var blackCount = 0
            for ((idx, row) in ranks.withIndex()) {
                val rank = 8 - idx
                for (ch in row) {
                    when (ch) {
                        'P' -> {
                            whiteSum += rank
                            whiteCount++
                        }
                        'p' -> {
                            blackSum += rank
                            blackCount++
                        }
                    }
                }
            }
            if (whiteCount == 0 || blackCount == 0) return null
            return (blackSum / blackCount) - (whiteSum / whiteCount)
        }

        val asRead = naturalness(placement)
        val rotated = flipPlacement(placement)
        val asRotated = naturalness(rotated)
        if (asRead != null && asRotated != null && asRotated > asRead) {
            return rotated to BoardOrientation.BLACK_BOTTOM
        }
        return placement to BoardOrientation.WHITE_BOTTOM
    }

    /**
     * Infers castling rights purely from king and rook positions on their home squares.
     */
    fun inferCastling(placement: String): String {
        val rows = placement.split('/')
        if (rows.size != 8) return "-"
        val white = expandRank(rows[7])
        val black = expandRank(rows[0])
        if (white.length != 8 || black.length != 8) return "-"

        val rights = StringBuilder()
        if (white[4] == 'K') {
            if (white[7] == 'R') rights.append('K')
            if (white[0] == 'R') rights.append('Q')
        }
        if (black[4] == 'k') {
            if (black[7] == 'r') rights.append('k')
            if (black[0] == 'r') rights.append('q')
        }
        return if (rights.isEmpty()) "-" else rights.toString()
    }

    /**
     * Builds a validated 6-field [FenPosition] from a placement string and active side.
     */
    fun composeFen(
        placement: String,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE
    ): FenPosition {
        val castling = inferCastling(placement)
        return FenPosition("$placement ${sideToMove.fenToken} $castling - 0 1")
    }

    private fun expandRank(rank: String): String {
        val sb = StringBuilder(8)
        for (ch in rank) {
            if (ch in '1'..'8') {
                repeat(ch - '0') { sb.append('.') }
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }
}
