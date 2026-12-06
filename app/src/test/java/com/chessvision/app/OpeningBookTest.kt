package com.chessvision.app

import com.chessvision.app.book.OpeningBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpeningBookTest {

    private val sample: String = "#chessvision-opening-book|v1|source=test|generated=2026-12-06\n" +
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1\t\t\t2997412\t3\tall\n" +
        "e2e4\te4\t46.1\t1368125\n" +
        "d2d4\td4\t36.1\t1070515\n" +
        "g1f3\tNf3\t10.2\t303299\n" +
        "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1\tC20\tKing's Pawn Game\t332635\t2\tall\n" +
        "g1f3\tNf3\t92.5\t307179\n" +
        "f1c4\tBc4\t2.9\t9627\n" +
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1\t\t\t4200\t2\t1500-1800\n" +
        "d2d4\td4\t71.0\t3000\n" +
        "e2e4\te4\t29.0\t1200\n"

    @Test
    fun `parses positions and their weighted moves`() {
        val book = OpeningBook.parse(sample)

        assertEquals(3, book.size)

        val start = book.lookup("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        assertNotNull(start)
        assertEquals(3, start!!.moves.size)
        assertEquals("e2e4", start.topMove?.uci)
        assertEquals(46.1, start.topMove?.percentage ?: 0.0, 0.001)
        assertEquals(1368125, start.topMove?.games)
        assertEquals(OpeningBook.DEFAULT_BAND, start.band)
    }

    @Test
    fun `reads eco code and opening name`() {
        val book = OpeningBook.parse(sample)

        val entry = book.lookup("rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1")
        assertNotNull(entry)
        assertEquals("C20", entry?.eco)
        assertEquals("King's Pawn Game", entry?.name)
        assertEquals("C20 · King's Pawn Game", entry?.displayName)
        assertEquals(332635, entry?.totalGames)
    }

    @Test
    fun `returns null for positions outside the book`() {
        val book = OpeningBook.parse(sample)

        assertNull(book.lookup("8/8/8/8/8/8/8/K6k w - - 0 1"))
    }

    @Test
    fun `selects the requested rating band`() {
        val book = OpeningBook.parse(sample)

        val entry = book.lookup(
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
            "1500-1800"
        )

        assertNotNull(entry)
        assertEquals("1500-1800", entry?.band)
        assertEquals("d2d4", entry?.topMove?.uci)
        assertEquals(71.0, entry?.topMove?.percentage ?: 0.0, 0.001)
    }

    @Test
    fun `falls back to the unfiltered band when the band misses the position`() {
        val book = OpeningBook.parse(sample)

        val entry = book.lookup(
            "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1",
            "1500-1800"
        )

        assertNotNull(entry)
        assertEquals(OpeningBook.DEFAULT_BAND, entry?.band)
        assertEquals("g1f3", entry?.topMove?.uci)
    }

    @Test
    fun `exposes the available bands`() {
        val book = OpeningBook.parse(sample)

        assertTrue(book.availableBands.contains(OpeningBook.DEFAULT_BAND))
        assertTrue(book.availableBands.contains("1500-1800"))
    }

    @Test
    fun `normalizes fen to the chessvision shape`() {
        val normalized = OpeningBook.normalizeKey(
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq e3 0 1"
        )

        assertEquals(
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
            normalized
        )
    }

    @Test
    fun `recomputes castling rights from the piece placement`() {
        // White king is on g1, so white castling rights must not survive normalization.
        val normalized = OpeningBook.normalizeKey("r3k2r/8/8/8/8/8/8/R4RK1 w KQkq - 5 12")

        assertEquals("r3k2r/8/8/8/8/8/8/R4RK1 w kq - 0 1", normalized)
    }

    @Test
    fun `lookup ignores en passant and move counters`() {
        val book = OpeningBook.parse(sample)

        val entry = book.lookup("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq e3 17 42")

        assertNotNull(entry)
        assertTrue(entry!!.moves.isNotEmpty())
    }
}
