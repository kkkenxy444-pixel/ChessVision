package com.chessvision.app

import com.chessvision.app.engine.EvaluationScore
import com.chessvision.app.engine.UciOutputParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UciOutputParserTest {

    @Test
    fun `parses bestmove with and without ponder`() {
        assertEquals("f1c4" to "f8c5", UciOutputParser.parseBestMove("bestmove f1c4 ponder f8c5"))
        assertEquals("e2e4" to null, UciOutputParser.parseBestMove("bestmove e2e4"))
        assertEquals("(none)" to null, UciOutputParser.parseBestMove("bestmove (none)"))
        assertNull(UciOutputParser.parseBestMove("info depth 1"))
    }

    @Test
    fun `parses centipawn score, depth, and pv`() {
        val line = "info depth 8 seldepth 13 multipv 1 score cp 35 nodes 6121 nps 64431 time 95 pv f1c4 f8c5 c2c3"
        val info = UciOutputParser.parseInfo(line)!!

        assertEquals(8, info.depth)
        assertEquals(EvaluationScore.Centipawns(35), info.score)
        assertEquals("+0.35", info.score?.format())
        assertEquals(listOf("f1c4", "f8c5", "c2c3"), info.pv)
    }

    @Test
    fun `parses negative centipawn and mate scores`() {
        val negCp = UciOutputParser.parseInfo("info depth 10 score cp -120 pv e7e5")!!
        assertEquals(EvaluationScore.Centipawns(-120), negCp.score)
        assertEquals("-1.20", negCp.score?.format())

        val mateWin = UciOutputParser.parseInfo("info depth 12 score mate 3 pv d1h5 g7g6 h5e5")!!
        assertEquals(EvaluationScore.Mate(3), mateWin.score)
        assertEquals("M3", mateWin.score?.format())

        val mateLoss = UciOutputParser.parseInfo("info depth 12 score mate -2 pv a1a2 b2b1")!!
        assertEquals(EvaluationScore.Mate(-2), mateLoss.score)
        assertEquals("-M2", mateLoss.score?.format())
    }

    @Test
    fun `ignores info string lines`() {
        assertNull(UciOutputParser.parseInfo("info string NNUE evaluation using nn-1a298aa575a0.nnue"))
    }
}
