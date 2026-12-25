package com.chessvision.app.overlay

import com.chessvision.app.core.SquareContent

/**
 * Classification of a transition between two recognized 64-square chessboards.
 */
enum class BoardTransitionKind {
    /** Exact same 64-square placement as the previously confirmed board. */
    UNCHANGED,

    /** First valid board observed (no prior confirmed position). */
    INITIAL_BOARD,

    /** Single legal-shaped chess move performed by White (quiet, capture, promotion, en passant, castling). */
    WHITE_MOVED,

    /** Single legal-shaped chess move performed by Black (quiet, capture, promotion, en passant, castling). */
    BLACK_MOVED,

    /** Both sides moved between scans, or the board jumped/reset to a new game or puzzle. */
    MULTI_MOVE_OR_RESET,

    /** Partial/mid-drag frame or 1-square glitch that cannot represent a completed legal chess move. */
    INCOMPLETE_OR_GLITCH
}

/**
 * Pure chessboard transition classifier comparing two 64-square boards to identify which side
 * moved (for turn-aware automatic overlay updates) while filtering out mid-drag glitches.
 */
object BoardTransitionDetector {

    fun classify(
        previous: List<SquareContent>?,
        current: List<SquareContent>
    ): BoardTransitionKind {
        require(current.size == SquareContent.BOARD_SQUARES) {
            "Current board must have ${SquareContent.BOARD_SQUARES} squares, got ${current.size}."
        }
        if (previous == null) {
            return BoardTransitionKind.INITIAL_BOARD
        }
        require(previous.size == SquareContent.BOARD_SQUARES) {
            "Previous board must have ${SquareContent.BOARD_SQUARES} squares, got ${previous.size}."
        }
        if (previous == current) {
            return BoardTransitionKind.UNCHANGED
        }

        var changedSquares = 0
        var sameColorMutated = 0
        var departedWhite = 0
        var departedBlack = 0
        var vacatedWhite = 0
        var vacatedBlack = 0
        var arrivedWhite = 0
        var arrivedBlack = 0

        var departedWhiteKing = false
        var departedWhiteRook = false
        var arrivedWhiteKing = false
        var arrivedWhiteRook = false

        var departedBlackKing = false
        var departedBlackRook = false
        var arrivedBlackKing = false
        var arrivedBlackRook = false

        for (i in 0 until SquareContent.BOARD_SQUARES) {
            val prev = previous[i]
            val curr = current[i]
            if (prev == curr) continue

            changedSquares++
            if ((prev.isWhite && curr.isWhite) || (prev.isBlack && curr.isBlack)) {
                sameColorMutated++
            }

            if (prev.isWhite) {
                departedWhite++
                if (curr.isEmpty) vacatedWhite++
                if (prev == SquareContent.WHITE_KING) departedWhiteKing = true
                if (prev == SquareContent.WHITE_ROOK) departedWhiteRook = true
            } else if (prev.isBlack) {
                departedBlack++
                if (curr.isEmpty) vacatedBlack++
                if (prev == SquareContent.BLACK_KING) departedBlackKing = true
                if (prev == SquareContent.BLACK_ROOK) departedBlackRook = true
            }

            if (curr.isWhite) {
                arrivedWhite++
                if (curr == SquareContent.WHITE_KING) arrivedWhiteKing = true
                if (curr == SquareContent.WHITE_ROOK) arrivedWhiteRook = true
            } else if (curr.isBlack) {
                arrivedBlack++
                if (curr == SquareContent.BLACK_KING) arrivedBlackKing = true
                if (curr == SquareContent.BLACK_ROOK) arrivedBlackRook = true
            }
        }

        // No legal chess move ever changes only 1 square or leaves zero arriving pieces.
        if (changedSquares == 1 || (arrivedWhite == 0 && arrivedBlack == 0)) {
            return BoardTransitionKind.INCOMPLETE_OR_GLITCH
        }
        if (departedWhite == 0 && departedBlack == 0 && changedSquares <= 2) {
            return BoardTransitionKind.INCOMPLETE_OR_GLITCH
        }

        if (sameColorMutated == 0) {
            // Single move by White: quiet (2), capture/promo (2), en passant (3), or castling (4).
            val isWhiteNormalOrSpecial = arrivedBlack == 0 &&
                vacatedWhite == 1 &&
                arrivedWhite == 1 &&
                ((departedBlack == 0 && changedSquares == 2) ||
                    (departedBlack == 1 && changedSquares in 2..3))

            val isWhiteCastling = arrivedBlack == 0 &&
                departedBlack == 0 &&
                vacatedWhite == 2 &&
                arrivedWhite == 2 &&
                changedSquares == 4 &&
                departedWhiteKing && departedWhiteRook &&
                arrivedWhiteKing && arrivedWhiteRook

            if (isWhiteNormalOrSpecial || isWhiteCastling) {
                return BoardTransitionKind.WHITE_MOVED
            }

            // Single move by Black: quiet (2), capture/promo (2), en passant (3), or castling (4).
            val isBlackNormalOrSpecial = arrivedWhite == 0 &&
                vacatedBlack == 1 &&
                arrivedBlack == 1 &&
                ((departedWhite == 0 && changedSquares == 2) ||
                    (departedWhite == 1 && changedSquares in 2..3))

            val isBlackCastling = arrivedWhite == 0 &&
                departedWhite == 0 &&
                vacatedBlack == 2 &&
                arrivedBlack == 2 &&
                changedSquares == 4 &&
                departedBlackKing && departedBlackRook &&
                arrivedBlackKing && arrivedBlackRook

            if (isBlackNormalOrSpecial || isBlackCastling) {
                return BoardTransitionKind.BLACK_MOVED
            }
        }

        return BoardTransitionKind.MULTI_MOVE_OR_RESET
    }
}
