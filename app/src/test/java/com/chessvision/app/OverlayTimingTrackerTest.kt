package com.chessvision.app

import com.chessvision.app.overlay.OverlayTimingTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayTimingTrackerTest {

    @Test
    fun `records single-attempt stage timings and formats log and debug toast`() {
        var now = 1_000L
        val tracker = OverlayTimingTracker { now }

        now += 120L
        tracker.addFrameWaitMs(120L)

        now += 410L
        tracker.addOnnxMs(durationMs = 410L, mutexWaitDurationMs = 15L)

        now += 20L
        tracker.addEngineInitMs(20L)

        now += 2_450L
        tracker.addEngineSearchMs(2_450L)

        val snapshot = tracker.finish("success")

        assertEquals("ChessVisionTiming", OverlayTimingTracker.LOG_TAG)
        assertEquals(3_000L, snapshot.totalMs)
        assertEquals(120L, snapshot.frameWaitMs)
        assertEquals(410L, snapshot.onnxMs)
        assertEquals(15L, snapshot.mutexWaitMs)
        assertEquals(2_470L, snapshot.engineMs)
        assertEquals(20L, snapshot.engineInitMs)
        assertEquals(2_450L, snapshot.engineSearchMs)
        assertFalse(snapshot.retryUsed)
        assertEquals("success", snapshot.outcome)

        assertEquals(
            "total 3000 ms (frame 120, ONNX 410, engine 2470)",
            snapshot.formatDebugToast()
        )
        assertEquals(
            "total=3000ms frame=120ms onnx=410ms (mutex=15ms) retry=false engine=2470ms (init=20ms, search=2450ms) outcome=success",
            snapshot.formatLogMessage()
        )
    }

    @Test
    fun `accumulates frame and onnx timings across single retry and marks retryUsed`() {
        var now = 5_000L
        val tracker = OverlayTimingTracker { now }

        now += 90L
        tracker.addFrameWaitMs(90L)
        now += 300L
        tracker.addOnnxMs(durationMs = 300L, mutexWaitDurationMs = 5L)

        // Retry delay
        now += 300L
        tracker.markRetryUsed()

        now += 85L
        tracker.addFrameWaitMs(85L)
        now += 280L
        tracker.addOnnxMs(durationMs = 280L, mutexWaitDurationMs = 10L)

        now += 1_500L
        tracker.addEngineSearchMs(1_500L)

        val snapshot = tracker.finish("success")

        assertTrue(snapshot.retryUsed)
        assertEquals(175L, snapshot.frameWaitMs)
        assertEquals(580L, snapshot.onnxMs)
        assertEquals(15L, snapshot.mutexWaitMs)
        assertEquals(1_500L, snapshot.engineMs)
        assertEquals(2_555L, snapshot.totalMs)
        assertEquals(
            "total 2555 ms (frame 175, ONNX 580, engine 1500)",
            snapshot.formatDebugToast()
        )
        assertTrue(snapshot.formatLogMessage().contains("retry=true"))
    }

    @Test
    fun `clamps negative durations to zero`() {
        var now = 2_000L
        val tracker = OverlayTimingTracker { now }
        tracker.addFrameWaitMs(-10L)
        tracker.addOnnxMs(-20L, -5L)
        tracker.addEngineInitMs(-1L)
        tracker.addEngineSearchMs(-2L)
        now = 1_500L

        val snapshot = tracker.finish("error")
        assertEquals(0L, snapshot.totalMs)
        assertEquals(0L, snapshot.frameWaitMs)
        assertEquals(0L, snapshot.onnxMs)
        assertEquals(0L, snapshot.mutexWaitMs)
        assertEquals(0L, snapshot.engineMs)
        assertEquals(0L, snapshot.refineMs)
    }

    @Test
    fun `records box refinement duration and includes it in log and debug toast when positive`() {
        var now = 3_000L
        val tracker = OverlayTimingTracker { now }

        now += 100L
        tracker.addFrameWaitMs(100L)
        now += 520L
        tracker.addOnnxMs(durationMs = 520L, mutexWaitDurationMs = 10L)
        tracker.addRefineMs(340L)
        now += 1_200L
        tracker.addEngineSearchMs(1_200L)

        val snapshot = tracker.finish("success")
        assertEquals(340L, snapshot.refineMs)
        assertTrue(snapshot.formatLogMessage().contains("refine=340ms"))
        assertEquals(
            "total 1820 ms (frame 100, ONNX 520, refine 340, engine 1200)",
            snapshot.formatDebugToast()
        )
    }
}
