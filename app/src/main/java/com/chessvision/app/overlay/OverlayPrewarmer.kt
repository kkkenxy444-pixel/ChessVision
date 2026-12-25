package com.chessvision.app.overlay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Outcome summary of background pre-warming executed when [OverlayService] starts.
 */
data class PrewarmReport(
    val onnxWarmedUp: Boolean,
    val onnxDurationMs: Long,
    val onnxError: String?,
    val engineReady: Boolean,
    val engineDurationMs: Long,
    val engineError: String?
) {
    fun formatLogMessage(): String =
        "prewarm onnx=${onnxDurationMs}ms (warmed=$onnxWarmedUp, err=${onnxError != null}) " +
            "engine=${engineDurationMs}ms (ready=$engineReady, err=${engineError != null})"
}

/**
 * Runs ONNX recognizer warm-up (serialized through [recognitionMutex]) and Stockfish engine
 * initialization concurrently on background dispatchers so the first overlay tap avoids cold start.
 */
object OverlayPrewarmer {

    suspend fun prewarm(
        recognitionMutex: Mutex,
        isRecognizerReady: () -> Boolean,
        warmUpRecognizer: suspend () -> Unit,
        initializeEngine: suspend () -> Result<Unit>,
        onModelError: (String?) -> Unit = {},
        onnxDispatcher: CoroutineDispatcher = Dispatchers.Default,
        engineDispatcher: CoroutineDispatcher = Dispatchers.IO,
        clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
    ): PrewarmReport = coroutineScope {
        val onnxTask = async(onnxDispatcher) {
            val startMs = clockMs()
            var warmed = false
            var error: String? = null
            try {
                recognitionMutex.withLock {
                    if (!isRecognizerReady()) {
                        warmUpRecognizer()
                        warmed = true
                    }
                }
                onModelError(null)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                error = t.message ?: "Failed to initialize offline recognition model."
                onModelError(error)
            }
            Triple(warmed, (clockMs() - startMs).coerceAtLeast(0L), error)
        }

        val engineTask = async(engineDispatcher) {
            val startMs = clockMs()
            val result = try {
                initializeEngine()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
            Triple(
                result.isSuccess,
                (clockMs() - startMs).coerceAtLeast(0L),
                result.exceptionOrNull()?.message
            )
        }

        val (onnxWarmed, onnxMs, onnxErr) = onnxTask.await()
        val (engineOk, engineMs, engineErr) = engineTask.await()
        PrewarmReport(
            onnxWarmedUp = onnxWarmed,
            onnxDurationMs = onnxMs,
            onnxError = onnxErr,
            engineReady = engineOk,
            engineDurationMs = engineMs,
            engineError = engineErr
        )
    }
}
