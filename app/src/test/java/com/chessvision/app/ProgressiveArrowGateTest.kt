package com.chessvision.app

import com.chessvision.app.engine.EvaluationScore
import com.chessvision.app.engine.MoveCandidate
import com.chessvision.app.engine.UciMove
import com.chessvision.app.overlay.ProgressiveArrowGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressiveArrowGateTest {

    private fun candidate(uci: String, multipv: Int, depth: Int, pct: Int): MoveCandidate {
        return MoveCandidate(
            move = UciMove.parse(uci)!!,
            score = EvaluationScore.Centipawns(50 - multipv * 15),
            depth = depth,
            pv = listOf(uci),
            percentage = pct,
            multipv = multipv
        )
    }

    private fun fullThree(depth: Int): List<MoveCandidate> = listOf(
        candidate("e2e4", multipv = 1, depth = depth, pct = 50),
        candidate("d2d4", multipv = 2, depth = depth, pct = 30),
        candidate("g1f3", multipv = 3, depth = depth, pct = 20)
    )

    @Test
    fun `ignores updates below minimum depth 8 even when all 3 PVs are present`() {
        val gate = ProgressiveArrowGate()

        assertFalse(gate.shouldRenderProgress(fullThree(1), depth = 1))
        assertFalse(gate.shouldRenderProgress(fullThree(7), depth = 7))
        assertEquals(0, gate.lastAcceptedDepth)
    }

    @Test
    fun `ignores incomplete MultiPV sets at depth 8 and above`() {
        val gate = ProgressiveArrowGate()

        val onlyTwo = listOf(
            candidate("e2e4", multipv = 1, depth = 8, pct = 60),
            candidate("d2d4", multipv = 2, depth = 8, pct = 40)
        )
        assertFalse(gate.shouldRenderProgress(onlyTwo, depth = 8))

        val missingPv2 = listOf(
            candidate("e2e4", multipv = 1, depth = 8, pct = 50),
            candidate("d2d4", multipv = 3, depth = 8, pct = 30),
            candidate("g1f3", multipv = 4, depth = 8, pct = 20)
        )
        assertFalse(gate.shouldRenderProgress(missingPv2, depth = 8))
        assertEquals(0, gate.lastAcceptedDepth)
    }

    @Test
    fun `renders at depth 8 and updates only on strictly ascending complete depths`() {
        val gate = ProgressiveArrowGate()

        assertTrue(gate.shouldRenderProgress(fullThree(8), depth = 8))
        assertEquals(8, gate.lastAcceptedDepth)

        // Same or lower depth must be rejected to prevent flicker.
        assertFalse(gate.shouldRenderProgress(fullThree(8), depth = 8))
        assertFalse(gate.shouldRenderProgress(fullThree(7), depth = 7))

        // Higher complete depth accepted.
        assertTrue(gate.shouldRenderProgress(fullThree(9), depth = 9))
        assertEquals(9, gate.lastAcceptedDepth)

        // Incomplete depth 10 rejected without advancing lastAcceptedDepth.
        assertFalse(gate.shouldRenderProgress(fullThree(10).take(2), depth = 10))
        assertEquals(9, gate.lastAcceptedDepth)

        // Complete depth 11 accepted.
        assertTrue(gate.shouldRenderProgress(fullThree(11), depth = 11))
        assertEquals(11, gate.lastAcceptedDepth)
    }
}
