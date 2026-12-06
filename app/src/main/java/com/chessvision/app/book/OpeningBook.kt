package com.chessvision.app.book

import android.content.Context
import com.chessvision.app.core.FenComposer

/**
 * A single continuation inside an opening book entry, weighted by how often the move was
 * actually played in the source game database.
 *
 * @param uci algebraic move in UCI notation (e.g. `c7c5`).
 * @param san algebraic move in SAN notation when known.
 * @param percentage share of games at this position that continued with this move.
 * @param games absolute number of games behind this move.
 */
data class BookMove(
    val uci: String,
    val san: String?,
    val percentage: Double,
    val games: Int
)

/**
 * Opening book entry for one position.
 *
 * @param eco ECO classification code when the position belongs to a named opening.
 * @param name human readable opening name (e.g. `Sicilian Defense`).
 * @param totalGames games seen at this position in the source database.
 * @param moves most played continuations, ordered by popularity.
 * @param band rating band this entry belongs to, e.g. `all` or `1500-1800`.
 */
data class BookEntry(
    val eco: String?,
    val name: String?,
    val totalGames: Int,
    val moves: List<BookMove>,
    val band: String = OpeningBook.DEFAULT_BAND
) {
    /** Most played continuation at this position, if the book knows one. */
    val topMove: BookMove?
        get() = moves.firstOrNull()

    /** Opening label combining ECO code and name, or `null` when the position is unnamed. */
    val displayName: String?
        get() = when {
            name.isNullOrBlank() -> null
            eco.isNullOrBlank() -> name
            else -> "$eco · $name"
        }
}

/**
 * Read-only opening book built from the Lichess database.
 *
 * The book is keyed by the exact FEN shape ChessVision produces at runtime
 * (`<placement> <side> <castling> - 0 1`), so a lookup is a plain map hit with no
 * per-lookup normalization beyond [normalizeKey].
 *
 * Entries can be grouped into rating bands (for example `1500-1800`) when the book was
 * generated from the Lichess player database. A lookup falls back to the unfiltered band when the
 * requested band does not cover that position.
 *
 * The on-disk format is a compact tab separated stream (no JSON dependency, so the parser
 * is unit testable on the JVM):
 *
 * ```
 * #chessvision-opening-book|v1|source=lichess-masters|generated=2026-12-06
 * <fen key> TAB <eco> TAB <name> TAB <total games> TAB <move count> TAB <band>
 * <uci> TAB <san> TAB <percentage> TAB <games>
 * ...
 * ```
 */
class OpeningBook private constructor(
    private val bands: Map<String, Map<String, BookEntry>>
) {

    /** Number of positions stored across all bands. */
    val size: Int
        get() = bands.values.sumOf { it.size }

    /** Rating bands present in this book. */
    val availableBands: Set<String>
        get() = bands.keys

    /**
     * Returns the book entry for [fen] in the requested rating [band].
     *
     * Falls back to the unfiltered band when the requested band has no entry for that
     * position, so a partially populated banded book still answers every query.
     */
    fun lookup(fen: String, band: String = DEFAULT_BAND): BookEntry? {
        val key = normalizeKey(fen)
        return bands[band]?.get(key) ?: bands[DEFAULT_BAND]?.get(key)
    }

    /** Returns the book entry stored under the exact [key] produced by [normalizeKey]. */
    fun lookupByKey(key: String, band: String = DEFAULT_BAND): BookEntry? {
        return bands[band]?.get(key) ?: bands[DEFAULT_BAND]?.get(key)
    }

    companion object {

        /** Asset file name inside app/src/main/assets. */
        const val ASSET_NAME = "opening_book.tsv"

        /** Band key used for the unfiltered database. */
        const val DEFAULT_BAND = "all"

        /**
         * Rating bands supported by the optional Lichess player database export. The first
         * entry is the unfiltered database and always acts as the fallback.
         */
        val RATING_BANDS: List<String> = listOf(
            DEFAULT_BAND,
            "0-1500",
            "1500-1800",
            "1800-2100",
            "2100-2400",
            "2400-"
        )

        /**
         * Normalizes any FEN into the exact key format used by this book.
         *
         * ChessVision always composes FEN with positional castling rights and without an
         * en-passant square, so the castling field is recomputed from the piece placement
         * instead of trusting the incoming field.
         */
        fun normalizeKey(fen: String): String {
            val parts = fen.trim().split(WHITESPACE)
            if (parts.size < 2) return fen.trim()
            val placement = parts[0]
            val side = parts[1]
            val castling = FenComposer.inferCastling(placement)
            return "$placement $side $castling - 0 1"
        }

        /** Parses the tab separated book format into an [OpeningBook]. */
        fun parse(raw: String): OpeningBook {
            val bands = mutableMapOf<String, MutableMap<String, BookEntry>>()
            var currentKey: String? = null
            var currentEco: String? = null
            var currentName: String? = null
            var currentGames = 0
            var currentBand = DEFAULT_BAND
            var moves = mutableListOf<BookMove>()

            fun flush() {
                val key = currentKey
                if (key != null && moves.isNotEmpty()) {
                    bands.getOrPut(currentBand) { mutableMapOf() }[key] = BookEntry(
                        eco = currentEco,
                        name = currentName,
                        totalGames = currentGames,
                        moves = moves,
                        band = currentBand
                    )
                }
            }

            raw.lineSequence().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
                val fields = trimmed.split('\t')
                if (fields.size >= 5) {
                    flush()
                    currentKey = fields[0]
                    currentEco = fields[1].takeIf { it.isNotBlank() }
                    currentName = fields[2].takeIf { it.isNotBlank() }
                    currentGames = fields[3].toIntOrNull() ?: 0
                    currentBand = fields.getOrNull(5)?.takeIf { it.isNotBlank() } ?: DEFAULT_BAND
                    moves = mutableListOf()
                } else if (fields.size == 4 && currentKey != null) {
                    val uci = fields[0]
                    if (uci.isBlank()) return@forEach
                    moves.add(
                        BookMove(
                            uci = uci,
                            san = fields[1].takeIf { it.isNotBlank() },
                            percentage = fields[2].toDoubleOrNull() ?: 0.0,
                            games = fields[3].toIntOrNull() ?: 0
                        )
                    )
                }
            }
            flush()
            return OpeningBook(bands.mapValues { (_, value) -> value.toMap() })
        }

        /** Loads the book asset bundled in the APK. */
        fun load(context: Context): OpeningBook {
            val appContext = context.applicationContext
            val raw = appContext.assets.open(ASSET_NAME).use { stream ->
                stream.readBytes().toString(Charsets.UTF_8)
            }
            return parse(raw)
        }

        private val WHITESPACE = Regex("\\s+")
    }
}
