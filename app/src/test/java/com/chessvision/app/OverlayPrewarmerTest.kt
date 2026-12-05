package com.chessvision.app

import com.chessvision.app.overlay.OverlayPrewarmer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class OverlayPrewarmerTest {

    @Test
    fun `warms up ONNX through recognitionMutex and initializes engine in parallel off caller thread`() = runTest {
        val mutex = Mutex()
        val callerThreadId = Thread.currentThread().id
        val ready = AtomicBoolean(false)
        val onnxStarted = CompletableDeferred<Unit>()
        val engineStarted = CompletableDeferred<Unit>()
        val releaseBoth = CompletableDeferred<Unit>()
        var onnxThreadId = -1L
        var engineThreadId = -1L
        var mutexHeldDuringWarmUp = false
        var reportedModelError: String? = "stale"

        val report = withContext(Dispatchers.Default) {
            val job = async {
                OverlayPrewarmer.prewarm(
                    recognitionMutex = mutex,
                    isRecognizerReady = { ready.get() },
                    warmUpRecognizer = {
                        onnxThreadId = Thread.currentThread().id
                        mutexHeldDuringWarmUp = mutex.isLocked
                        onnxStarted.complete(Unit)
                        releaseBoth.await()
                        ready.set(true)
                    },
                    initializeEngine = {
                        engineThreadId = Thread.currentThread().id
                        engineStarted.complete(Unit)
                        releaseBoth.await()
                        Result.success(Unit)
                    },
                    onModelError = { reportedModelError = it }
                )
            }

            // Both ONNX warm-up and Stockfish init must start concurrently before either finishes.
            withTimeout(5_000L) {
                onnxStarted.await()
                engineStarted.await()
            }
            releaseBoth.complete(Unit)
            job.await()
        }

        assertTrue(report.onnxWarmedUp)
        assertNull(report.onnxError)
        assertTrue(report.engineReady)
        assertNull(report.engineError)
        assertTrue(mutexHeldDuringWarmUp)
        assertFalse(mutex.isLocked)
        assertNull(reportedModelError)
        assertTrue(onnxThreadId != callerThreadId)
        assertTrue(engineThreadId != callerThreadId)
    }

    @Test
    fun `skips ONNX warm-up when recognizer is already ready and serializes via recognitionMutex`() = runTest {
        val mutex = Mutex()
        val ready = AtomicBoolean(false)
        val warmUpCalls = AtomicInteger(0)
        val engineInitCalls = AtomicInteger(0)

        // Hold mutex to simulate an in-flight warm-up/recognition that marks recognizer ready.
        val mutexHolderEntered = CompletableDeferred<Unit>()
        val releaseMutex = CompletableDeferred<Unit>()

        val report = withContext(Dispatchers.Default) {
            val holder = async {
                mutex.withLock {
                    mutexHolderEntered.complete(Unit)
                    releaseMutex.await()
                    ready.set(true)
                }
            }
            withTimeout(5_000L) { mutexHolderEntered.await() }

            val prewarmDeferred = async {
                OverlayPrewarmer.prewarm(
                    recognitionMutex = mutex,
                    isRecognizerReady = { ready.get() },
                    warmUpRecognizer = { warmUpCalls.incrementAndGet() },
                    initializeEngine = {
                        engineInitCalls.incrementAndGet()
                        Result.success(Unit)
                    }
                )
            }

            releaseMutex.complete(Unit)
            holder.await()
            prewarmDeferred.await()
        }

        assertFalse(report.onnxWarmedUp)
        assertEquals(0, warmUpCalls.get())
        assertTrue(report.engineReady)
        assertEquals(1, engineInitCalls.get())
    }

    @Test
    fun `isolates ONNX warm-up failure from engine initialization and reports model error`() = runTest {
        val mutex = Mutex()
        var reportedError: String? = null

        val report = OverlayPrewarmer.prewarm(
            recognitionMutex = mutex,
            isRecognizerReady = { false },
            warmUpRecognizer = { throw IllegalStateException("ONNX load failed") },
            initializeEngine = { Result.success(Unit) },
            onModelError = { reportedError = it }
        )

        assertFalse(report.onnxWarmedUp)
        assertEquals("ONNX load failed", report.onnxError)
        assertEquals("ONNX load failed", reportedError)
        assertTrue(report.engineReady)
        assertNull(report.engineError)
    }

    @Test
    fun `propagates cancellation cleanly without swallowing CancellationException`() = runTest {
        val mutex = Mutex()
        var caughtCancellation = false

        try {
            OverlayPrewarmer.prewarm(
                recognitionMutex = mutex,
                isRecognizerReady = { false },
                warmUpRecognizer = { throw CancellationException("cancelled") },
                initializeEngine = { Result.success(Unit) }
            )
        } catch (_: CancellationException) {
            caughtCancellation = true
        }

        assertTrue(caughtCancellation)
        assertFalse(mutex.isLocked)
    }
}
