package com.chessvision.app

import com.chessvision.app.engine.CandidateProbabilityCalculator
import com.chessvision.app.engine.EvaluationScore
import com.chessvision.app.engine.UciMove
import com.chessvision.app.engine.UciOutputParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals(1, info.multipv)
        assertEquals(EvaluationScore.Centipawns(35), info.score)
        assertEquals("+0.35", info.score?.format())
        assertEquals(listOf("f1c4", "f8c5", "c2c3"), info.pv)
    }

    @Test
    fun `parses multipv lines and defaults multipv to 1 when absent`() {
        val pv2 = UciOutputParser.parseInfo("info depth 9 seldepth 14 multipv 2 score cp -15 pv d2d4 d7d5")!!
        assertEquals(9, pv2.depth)
        assertEquals(2, pv2.multipv)
        assertEquals(EvaluationScore.Centipawns(-15), pv2.score)
        assertEquals(listOf("d2d4", "d7d5"), pv2.pv)

        val pv3 = UciOutputParser.parseInfo("info depth 9 multipv 3 score mate 2 pv g1f3")!!
        assertEquals(3, pv3.multipv)
        assertEquals(EvaluationScore.Mate(2), pv3.score)

        val omitted = UciOutputParser.parseInfo("info depth 6 score cp 12 pv e2e4 e7e5")!!
        assertEquals(1, omitted.multipv)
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

    @Test
    fun `detects lowerbound and upperbound score qualifiers`() {
        val lower = UciOutputParser.parseInfo("info depth 10 multipv 1 score cp 85 lowerbound nodes 1200 pv e2e4")!!
        assertTrue(lower.isBound)
        assertEquals(EvaluationScore.Centipawns(85), lower.score)
        assertEquals(listOf("e2e4"), lower.pv)

        val upper = UciOutputParser.parseInfo("info depth 10 multipv 2 score mate 3 upperbound pv d1h5")!!
        assertTrue(upper.isBound)
        assertEquals(EvaluationScore.Mate(3), upper.score)

        val exact = UciOutputParser.parseInfo("info depth 10 multipv 1 score cp 90 nodes 1500 pv e2e4 e7e5")!!
        assertEquals(false, exact.isBound)
    }

    @Test
    fun `parses uci moves with and without promotion`() {
        assertEquals(UciMove("e2", "e4", null), UciMove.parse("e2e4"))
        assertEquals(UciMove("e7", "e8", 'q'), UciMove.parse("E7E8Q"))
        assertEquals(UciMove("a2", "a1", 'n'), UciMove.parse("a2a1n"))
        assertNull(UciMove.parse("(none)"))
        assertNull(UciMove.parse("e2e9"))
        assertNull(UciMove.parse("e7e8k"))
        assertNull(UciMove.parse("e2"))
    }

    @Test
    fun `softmax percentages sum to 100 and preserve score ordering`() {
        val equal = CandidateProbabilityCalculator.computePercentages(
            listOf(
                EvaluationScore.Centipawns(25),
                EvaluationScore.Centipawns(25),
                EvaluationScore.Centipawns(25)
            )
        )
        assertEquals(100, equal.sum())
        assertEquals(listOf(34, 33, 33), equal)

        val ranked = CandidateProbabilityCalculator.computePercentages(
            listOf(
                EvaluationScore.Centipawns(140),
                EvaluationScore.Centipawns(30),
                EvaluationScore.Centipawns(-60)
            )
        )
        assertEquals(100, ranked.sum())
        assertTrue(ranked[0] > ranked[1] && ranked[1] > ranked[2])

        val negative = CandidateProbabilityCalculator.computePercentages(
            listOf(
                EvaluationScore.Centipawns(-40),
                EvaluationScore.Centipawns(-120),
                EvaluationScore.Centipawns(-260)
            )
        )
        assertEquals(100, negative.sum())
        assertTrue(negative[0] > negative[1] && negative[1] > negative[2])
    }

    @Test
    fun `softmax treats winning and losing mate scores appropriately`() {
        val mateVsCp = CandidateProbabilityCalculator.computePercentages(
            listOf(
                EvaluationScore.Mate(2),
                EvaluationScore.Centipawns(450),
                EvaluationScore.Centipawns(120)
            )
        )
        assertEquals(100, mateVsCp.sum())
        assertEquals(100, mateVsCp[0])

        val twoWinMates = CandidateProbabilityCalculator.computePercentages(
            listOf(
                EvaluationScore.Mate(1),
                EvaluationScore.Mate(4)
            )
        )
        assertEquals(100, twoWinMates.sum())
        assertTrue(twoWinMates[0] > twoWinMates[1])

        val cpVsLoseMate = CandidateProbabilityCalculator.computePercentages(
            listOf(
                EvaluationScore.Centipawns(-400),
                EvaluationScore.Mate(-2),
                EvaluationScore.Mate(-1)
            )
        )
        assertEquals(100, cpVsLoseMate.sum())
        assertEquals(100, cpVsLoseMate[0])

        val twoLoseMates = CandidateProbabilityCalculator.computePercentages(
            listOf(
                EvaluationScore.Mate(-5),
                EvaluationScore.Mate(-1)
            )
        )
        assertEquals(100, twoLoseMates.sum())
        assertTrue(twoLoseMates[0] > twoLoseMates[1])
    }

    @Test
    fun `softmax handles empty, single, and null scores`() {
        assertEquals(emptyList<Int>(), CandidateProbabilityCalculator.computePercentages(emptyList()))
        assertEquals(listOf(100), CandidateProbabilityCalculator.computePercentages(listOf(null)))

        val allNull = CandidateProbabilityCalculator.computePercentages(listOf(null, null, null))
        assertEquals(100, allNull.sum())
        assertEquals(listOf(34, 33, 33), allNull)
    }
}
