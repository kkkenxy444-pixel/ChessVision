package com.chessvision.app.core

/**
 * Pure-Kotlin chess attack and check detection used to verify whether a side's king
 * is currently attacked before constructing UCI FEN positions for Stockfish.
 */
object ChessAttackDetector {

    private val KNIGHT_OFFSETS = arrayOf(
        -2 to -1, -2 to 1,
        -1 to -2, -1 to 2,
        1 to -2, 1 to 2,
        2 to -1, 2 to 1
    )

    private val KING_OFFSETS = arrayOf(
        -1 to -1, -1 to 0, -1 to 1,
        0 to -1, 0 to 1,
        1 to -1, 1 to 0, 1 to 1
    )

    private val ORTHOGONAL_DIRS = arrayOf(
        -1 to 0, 1 to 0, 0 to -1, 0 to 1
    )

    private val DIAGONAL_DIRS = arrayOf(
        -1 to -1, -1 to 1, 1 to -1, 1 to 1
    )

    fun opponent(side: FenPosition.Side): FenPosition.Side =
        if (side == FenPosition.Side.WHITE) FenPosition.Side.BLACK else FenPosition.Side.WHITE

    /**
     * Returns true if [kingSide]'s king is currently attacked by any piece of the opposing side.
     *
     * [squares] must be in A1..H8 rank-major order (`rank * 8 + file`, size 64).
     */
    fun isKingInCheck(squares: List<SquareContent>, kingSide: FenPosition.Side): Boolean {
        if (squares.size != SquareContent.BOARD_SQUARES) return false
        val targetKing = if (kingSide == FenPosition.Side.WHITE) {
            SquareContent.WHITE_KING
        } else {
            SquareContent.BLACK_KING
        }

        val kingIdx = squares.indexOf(targetKing)
        if (kingIdx < 0) return false
        val kingRank = kingIdx / 8
        val kingFile = kingIdx % 8
        return isSquareAttackedBy(squares, kingRank, kingFile, attackerSide = opponent(kingSide))
    }

    /**
     * Returns true if square `(targetRank, targetFile)` (`0..7` each) is attacked by [attackerSide].
     */
    fun isSquareAttackedBy(
        squares: List<SquareContent>,
        targetRank: Int,
        targetFile: Int,
        attackerSide: FenPosition.Side
    ): Boolean {
        if (squares.size != SquareContent.BOARD_SQUARES) return false
        if (targetRank !in 0..7 || targetFile !in 0..7) return false

        val enemyPawn: SquareContent
        val enemyKnight: SquareContent
        val enemyBishop: SquareContent
        val enemyRook: SquareContent
        val enemyQueen: SquareContent
        val enemyKing: SquareContent
        // White pawns sit on rank-1 attacking upward (+1); black pawns sit on rank+1 attacking downward (-1).
        val pawnSourceRank: Int

        if (attackerSide == FenPosition.Side.WHITE) {
            enemyPawn = SquareContent.WHITE_PAWN
            enemyKnight = SquareContent.WHITE_KNIGHT
            enemyBishop = SquareContent.WHITE_BISHOP
            enemyRook = SquareContent.WHITE_ROOK
            enemyQueen = SquareContent.WHITE_QUEEN
            enemyKing = SquareContent.WHITE_KING
            pawnSourceRank = targetRank - 1
        } else {
            enemyPawn = SquareContent.BLACK_PAWN
            enemyKnight = SquareContent.BLACK_KNIGHT
            enemyBishop = SquareContent.BLACK_BISHOP
            enemyRook = SquareContent.BLACK_ROOK
            enemyQueen = SquareContent.BLACK_QUEEN
            enemyKing = SquareContent.BLACK_KING
            pawnSourceRank = targetRank + 1
        }

        // Pawn attacks
        if (pawnSourceRank in 0..7) {
            if (targetFile > 0 && squares[pawnSourceRank * 8 + (targetFile - 1)] == enemyPawn) {
                return true
            }
            if (targetFile < 7 && squares[pawnSourceRank * 8 + (targetFile + 1)] == enemyPawn) {
                return true
            }
        }

        // Knight attacks
        for ((dr, df) in KNIGHT_OFFSETS) {
            val r = targetRank + dr
            val f = targetFile + df
            if (r in 0..7 && f in 0..7 && squares[r * 8 + f] == enemyKnight) {
                return true
            }
        }

        // Adjacent enemy king
        for ((dr, df) in KING_OFFSETS) {
            val r = targetRank + dr
            val f = targetFile + df
            if (r in 0..7 && f in 0..7 && squares[r * 8 + f] == enemyKing) {
                return true
            }
        }

        // Rook / Queen orthogonal rays
        for ((dr, df) in ORTHOGONAL_DIRS) {
            var r = targetRank + dr
            var f = targetFile + df
            while (r in 0..7 && f in 0..7) {
                val sq = squares[r * 8 + f]
                if (sq != SquareContent.EMPTY) {
                    if (sq == enemyRook || sq == enemyQueen) return true
                    break
                }
                r += dr
                f += df
            }
        }

        // Bishop / Queen diagonal rays
        for ((dr, df) in DIAGONAL_DIRS) {
            var r = targetRank + dr
            var f = targetFile + df
            while (r in 0..7 && f in 0..7) {
                val sq = squares[r * 8 + f]
                if (sq != SquareContent.EMPTY) {
                    if (sq == enemyBishop || sq == enemyQueen) return true
                    break
                }
                r += dr
                f += df
            }
        }

        return false
    }
}
