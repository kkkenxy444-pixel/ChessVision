package com.chessvision.app

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.FrameStabilizer
import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionResult
import com.chessvision.app.recognition.StabilizationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameStabilizerTest {

    private fun makeResult(
        fen: FenPosition,
        meanConf: Float,
        minConf: Float,
        reliable: Boolean = true,
        plausible: Boolean = true
    ): RecognitionResult {
        return RecognitionResult(
            fen = fen,
            placement = fen.placement,
            squares = fen.squares,
            squareConfidences = FloatArray(64) { minConf },
            meanConfidence = meanConf,
            minConfidence = minConf,
            reliable = reliable,
            plausible = plausible,
            orientation = BoardOrientation.WHITE_BOTTOM,
            needsReview = !reliable || !plausible,
            validationIssues = if (reliable) emptyList() else listOf(RecognitionIssue.LOW_CONFIDENCE),
            corners = BoardCorners(10, 10, 410, 410),
            frameWidth = 480,
            frameHeight = 800
        )
    }

    @Test
    fun `requires consecutive matching frames to stabilize and protects against mid-animation flicker`() {
        val stabilizer = FrameStabilizer(requiredConsecutiveMatches = 2)
        val posA = makeResult(FenPosition.STARTING_POSITION, meanConf = 0.96f, minConf = 0.92f)
        val posB = makeResult(FenPosition.SAMPLE_ANALYSIS_POSITION, meanConf = 0.95f, minConf = 0.90f)

        val frame1 = stabilizer.onFrame(posA)
        assertEquals(StabilizationStatus.STABILIZING, frame1.status)
        assertNull(frame1.activeResult)

        val frame2 = stabilizer.onFrame(posA)
        assertEquals(StabilizationStatus.STABILIZED, frame2.status)
        assertEquals(posA.placement, frame2.activeResult?.placement)

        // Single unstable/unreliable frame during piece animation must NOT replace posA
        val animationNoise = makeResult(posB.fen, meanConf = 0.60f, minConf = 0.40f, reliable = false)
        val frame3 = stabilizer.onFrame(animationNoise)
        assertEquals(StabilizationStatus.KEPT_HIGHER_CONFIDENCE, frame3.status)
        assertEquals(posA.placement, frame3.activeResult?.placement)

        // Single lower-confidence frame of a new position waits for confirmation
        val frame4 = stabilizer.onFrame(posB)
        assertEquals(StabilizationStatus.STABILIZING, frame4.status)
        assertEquals(posA.placement, frame4.activeResult?.placement)

        // Second consecutive matching frame promotes posB
        val frame5 = stabilizer.onFrame(posB)
        assertEquals(StabilizationStatus.STABILIZED, frame5.status)
        assertEquals(posB.placement, frame5.activeResult?.placement)
    }

    @Test
    fun `same placement retains higher confidence reading and forceAccept accepts immediately`() {
        val stabilizer = FrameStabilizer(requiredConsecutiveMatches = 2)
        val high = makeResult(FenPosition.STARTING_POSITION, meanConf = 0.98f, minConf = 0.95f)
        val lowerSame = makeResult(FenPosition.STARTING_POSITION, meanConf = 0.89f, minConf = 0.82f)

        val forced = stabilizer.onFrame(high, forceAccept = true)
        assertEquals(StabilizationStatus.STABILIZED, forced.status)
        assertNotNull(forced.activeResult)

        val kept = stabilizer.onFrame(lowerSame)
        assertEquals(StabilizationStatus.KEPT_HIGHER_CONFIDENCE, kept.status)
        assertTrue(kept.activeResult!!.meanConfidence == 0.98f)
    }
}
