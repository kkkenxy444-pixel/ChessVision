package com.chessvision.app.engine

import android.content.Context
import com.chessvision.app.core.FenPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit

/**
 * Operational state of the local Stockfish chess engine.
 */
enum class EngineStatus {
    OFFLINE,
    INITIALIZING,
    READY,
    ERROR
}

/**
 * Manages the local Stockfish process and UCI protocol communication.
 */
class ChessEngine(
    private val binaryFile: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val _status = MutableStateFlow(EngineStatus.OFFLINE)
    val status: StateFlow<EngineStatus> = _status.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val commandMutex = Mutex()
    private val writeLock = Any()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var writer: BufferedWriter? = null

    @Volatile
    private var reader: BufferedReader? = null

    /**
     * Starts the Stockfish process and completes the UCI handshake (`uci` -> `uciok`, `isready` -> `readyok`).
     */
    suspend fun initialize(timeoutMs: Long = DEFAULT_INIT_TIMEOUT_MS): Result<Unit> =
        withContext(ioDispatcher) {
            commandMutex.withLock {
                if (_status.value == EngineStatus.READY && isProcessAlive()) {
                    return@withLock Result.success(Unit)
                }

                cleanupProcessLocked()
                _status.value = EngineStatus.INITIALIZING
                _lastError.value = null

                runCatching {
                    require(binaryFile.exists()) {
                        "Stockfish binary not found at ${binaryFile.absolutePath}"
                    }
                    if (!binaryFile.canExecute()) {
                        binaryFile.setExecutable(true)
                    }

                    val started = ProcessBuilder(binaryFile.absolutePath)
                        .redirectErrorStream(true)
                        .start()

                    process = started
                    writer = BufferedWriter(OutputStreamWriter(started.outputStream))
                    reader = BufferedReader(InputStreamReader(started.inputStream))

                    withTimeout(timeoutMs) {
                        sendLine("uci")
                        readUntilPrefix("uciok")

                        sendLine("isready")
                        readUntilPrefix("readyok")
                    }

                    _status.value = EngineStatus.READY
                }.onFailure { throwable ->
                    if (throwable is CancellationException) {
                        cleanupProcessLocked()
                        _status.value = EngineStatus.OFFLINE
                        throw throwable
                    }
                    cleanupProcessLocked()
                    _lastError.value = throwable.message ?: "Engine initialization failed."
                    _status.value = EngineStatus.ERROR
                }
            }
        }

    /**
     * Verifies whether the engine process is alive and responds with `readyok`.
     */
    suspend fun isReady(timeoutMs: Long = DEFAULT_READY_TIMEOUT_MS): Boolean =
        withContext(ioDispatcher) {
            if (!isProcessAlive() || _status.value != EngineStatus.READY) {
                return@withContext false
            }
            commandMutex.withLock {
                if (!isProcessAlive()) return@withLock false
                runCatching {
                    withTimeout(timeoutMs) {
                        sendLine("isready")
                        readUntilPrefix("readyok")
                    }
                    true
                }.getOrElse { false }
            }
        }

    /**
     * Runs a UCI position analysis for a validated playable [fen] up to [depth].
     */
    suspend fun analyze(
        fen: String,
        depth: Int = DEFAULT_ANALYSIS_DEPTH,
        timeoutMs: Long = DEFAULT_ANALYSIS_TIMEOUT_MS
    ): Result<EngineAnalysis> = withContext(ioDispatcher) {
        val position = try {
            FenPosition.parsePlayable(fen)
        } catch (e: IllegalArgumentException) {
            return@withContext Result.failure(e)
        }

        if (depth !in 1..MAX_ANALYSIS_DEPTH) {
            return@withContext Result.failure(
                IllegalArgumentException("Depth must be between 1 and $MAX_ANALYSIS_DEPTH, got $depth.")
            )
        }

        commandMutex.withLock {
            if (!isProcessAlive() || _status.value != EngineStatus.READY) {
                return@withContext Result.failure(
                    IllegalStateException("Engine is not ready (status=${_status.value}).")
                )
            }

            try {
                val result = withTimeout(timeoutMs) {
                    sendLine("position fen ${position.value}")
                    sendLine("go depth $depth")

                    var latestDepth = 0
                    var latestScore: EvaluationScore? = null
                    var latestPv: List<String> = emptyList()

                    val currentReader = reader ?: throw IOException("Engine reader is closed.")
                    while (true) {
                        val line = currentReader.readLine()
                            ?: throw IOException("Stockfish process terminated unexpectedly.")

                        UciOutputParser.parseInfo(line)?.let { info ->
                            if (info.depth >= latestDepth) {
                                latestDepth = info.depth
                                if (info.score != null) latestScore = info.score
                                if (info.pv.isNotEmpty()) latestPv = info.pv
                            }
                        }

                        val bestMove = UciOutputParser.parseBestMove(line)
                        if (bestMove != null) {
                            return@withTimeout EngineAnalysis(
                                bestMove = bestMove.first,
                                ponderMove = bestMove.second,
                                depth = latestDepth,
                                score = latestScore,
                                pv = latestPv,
                                sideToMove = position.sideToMove
                            )
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    error("Unreachable")
                }
                Result.success(result)
            } catch (ce: CancellationException) {
                runCatching { sendLine("stop") }
                throw ce
            } catch (t: Throwable) {
                if (!isProcessAlive()) {
                    cleanupProcessLocked()
                    _lastError.value = t.message ?: "Stockfish process crashed."
                    _status.value = EngineStatus.ERROR
                }
                Result.failure(t)
            }
        }
    }

    /**
     * Signals an in-progress search to stop immediately.
     */
    suspend fun stop() = withContext(ioDispatcher) {
        if (isProcessAlive()) {
            runCatching { sendLine("stop") }
        }
    }

    /**
     * Shuts down the Stockfish process and releases all associated OS resources.
     */
    suspend fun close() = withContext(ioDispatcher) {
        cleanupProcessLocked()
        _lastError.value = null
        _status.value = EngineStatus.OFFLINE
    }

    private fun isProcessAlive(): Boolean = process?.isAlive == true

    private fun sendLine(command: String) {
        synchronized(writeLock) {
            val out = writer ?: throw IOException("Engine writer is not available.")
            out.write(command)
            out.newLine()
            out.flush()
        }
    }

    private fun readUntilPrefix(prefix: String): List<String> {
        val currentReader = reader ?: throw IOException("Engine reader is not available.")
        val collected = mutableListOf<String>()
        while (true) {
            val line = currentReader.readLine()
                ?: throw IOException("Engine closed stream while waiting for '$prefix'.")
            collected.add(line)
            if (line.startsWith(prefix)) {
                return collected
            }
        }
    }

    private fun cleanupProcessLocked() {
        val proc = process
        if (proc != null && proc.isAlive) {
            runCatching { sendLine("quit") }
            val exited = runCatching { proc.waitFor(500, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) {
                proc.destroyForcibly()
            }
        }
        runCatching { writer?.close() }
        runCatching { reader?.close() }
        writer = null
        reader = null
        process = null
    }

    companion object {
        const val STOCKFISH_LIB_NAME = "libstockfish.so"
        const val DEFAULT_ANALYSIS_DEPTH = 10
        const val MAX_ANALYSIS_DEPTH = 30
        const val DEFAULT_INIT_TIMEOUT_MS = 10_000L
        const val DEFAULT_READY_TIMEOUT_MS = 5_000L
        const val DEFAULT_ANALYSIS_TIMEOUT_MS = 30_000L

        fun forContext(context: Context): ChessEngine {
            val binary = File(context.applicationInfo.nativeLibraryDir, STOCKFISH_LIB_NAME)
            return ChessEngine(binaryFile = binary)
        }
    }
}
