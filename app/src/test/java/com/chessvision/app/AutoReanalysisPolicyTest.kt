package com.chessvision.app

import com.chessvision.app.overlay.AutoReanalysisPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoReanalysisPolicyTest {

    private val fenA = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    private val fenB = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1"

    @Test
    fun `waits until the position is stable before acting`() {
        val policy = AutoReanalysisPolicy(requiredStableFrames = 2)

        val first = policy.observe(fenA)
        assertTrue(first is AutoReanalysisPolicy.Decision.WaitingForStability)

        val second = policy.observe(fenA)
        assertTrue(second is AutoReanalysisPolicy.Decision.Reanalyze)
    }

    @Test
    fun `does not reanalyze the position analyzed last`() {
        val policy = AutoReanalysisPolicy(requiredStableFrames = 2)
        policy.onAnalyzed(fenA)

        assertTrue(policy.observe(fenA) is AutoReanalysisPolicy.Decision.WaitingForStability)
        assertTrue(policy.observe(fenA) is AutoReanalysisPolicy.Decision.Unchanged)
    }

    @Test
    fun `reanalyzes when a new stable position appears`() {
        val policy = AutoReanalysisPolicy(requiredStableFrames = 2)
        policy.onAnalyzed(fenA)

        policy.observe(fenB)
        val decision = policy.observe(fenB)

        assertTrue(decision is AutoReanalysisPolicy.Decision.Reanalyze)
        assertEquals(fenB, (decision as AutoReanalysisPolicy.Decision.Reanalyze).fen)
    }

    @Test
    fun `a missing board resets the stability counter`() {
        val policy = AutoReanalysisPolicy(requiredStableFrames = 2)

        policy.observe(fenA)
        assertTrue(policy.observe(null) is AutoReanalysisPolicy.Decision.NoBoard)
        assertTrue(policy.observe(fenA) is AutoReanalysisPolicy.Decision.WaitingForStability)
    }

    @Test
    fun `reset clears the tracked position`() {
        val policy = AutoReanalysisPolicy(requiredStableFrames = 1)
        policy.onAnalyzed(fenA)
        assertEquals(fenA, policy.analyzedFen)

        policy.reset()
        assertNull(policy.analyzedFen)
        assertTrue(policy.observe(fenA) is AutoReanalysisPolicy.Decision.Reanalyze)
    }
}
