package com.chessvision.app.engine

import android.content.Context
import com.chessvision.app.core.ChessAttackDetector
import com.chessvision.app.core.FenComposer
import com.chessvision.app.core.FenPosition
import com.chessvision.app.recognition.RecognitionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

    @Volatile
    private var configuredThreads: Int = 1

    /**
     * Starts the Stockfish process and completes the UCI handshake (`uci` -> `uciok`, `isready` -> `readyok`).
     */
    suspend fun initialize(
        threads: Int = configuredThreads,
        timeoutMs: Long = DEFAULT_INIT_TIMEOUT_MS
    ): Result<Unit> =
        withContext(ioDispatcher) {
            val safeThreads = threads.coerceIn(1, MAX_THREADS)
            commandMutex.withLock {
                if (_status.value == EngineStatus.READY && isProcessAlive()) {
                    if (configuredThreads != safeThreads) {
                        runCatching {
                            withTimeout(DEFAULT_READY_TIMEOUT_MS) {
                                applyThreadsOptionLocked(safeThreads)
                            }
                        }
                    }
                    return@withLock Result.success(Unit)
                }

                cleanupProcessLocked()
                _status.value = EngineStatus.INITIALIZING
                _lastError.value = null

                runCatching {
                    require(binaryFile.exists()) {
                        "Local Stockfish engine library is unavailable for this device ABI (${binaryFile.name})."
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

                        if (safeThreads > 1) {
                            applyThreadsOptionLocked(safeThreads)
                        } else {
                            configuredThreads = 1
                            sendLine("isready")
                            readUntilPrefix("readyok")
                        }
                    }

                    _status.value = EngineStatus.READY
                }.onFailure { throwable ->
                    if (throwable is CancellationException) {
                        cleanupProcessLocked()
                        _status.value = EngineStatus.OFFLINE
                        throw throwable
                    }
                    cleanupProcessLocked()
                    _lastError.value = throwable.message ?: "Failed to start local Stockfish engine."
                    _status.value = EngineStatus.ERROR
                }
            }
        }

    /**
     * Updates Stockfish `Threads` UCI option if the engine is active.
     */
    suspend fun configureThreads(threads: Int): Result<Unit> = withContext(ioDispatcher) {
        val safeThreads = threads.coerceIn(1, MAX_THREADS)
        commandMutex.withLock {
            if (!isProcessAlive() || _status.value != EngineStatus.READY) {
                configuredThreads = safeThreads
                return@withLock Result.success(Unit)
            }
            if (configuredThreads == safeThreads) {
                return@withLock Result.success(Unit)
            }
            runCatching {
                withTimeout(DEFAULT_READY_TIMEOUT_MS) {
                    applyThreadsOptionLocked(safeThreads)
                }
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
     * Runs a UCI position analysis for a pre-validated [position] up to [depth].
     */
    suspend fun analyze(
        position: FenPosition,
        depth: Int = DEFAULT_ANALYSIS_DEPTH,
        timeoutMs: Long = DEFAULT_ANALYSIS_TIMEOUT_MS,
        onProgress: ((EngineAnalysis) -> Unit)? = null
    ): Result<EngineAnalysis> = analyze(position.value, depth, timeoutMs, onProgress)

    /**
     * Runs a UCI position analysis for a [RecognitionResult] after verifying plausibility and
     * review gating. Low-confidence results are blocked unless [allowUnreliable] is true.
     */
    suspend fun analyze(
        recognition: RecognitionResult,
        depth: Int = DEFAULT_ANALYSIS_DEPTH,
        timeoutMs: Long = DEFAULT_ANALYSIS_TIMEOUT_MS,
        allowUnreliable: Boolean = false,
        onProgress: ((EngineAnalysis) -> Unit)? = null
    ): Result<EngineAnalysis> {
        if (!recognition.plausible) {
            return Result.failure(
                IllegalArgumentException(
                    "Recognized position is not plausible for engine analysis: ${recognition.validationIssues}"
                )
            )
        }
        if (!recognition.reliable && !allowUnreliable) {
            return Result.failure(
                IllegalStateException(
                    "Recognized position requires review before analysis: ${recognition.validationIssues}"
                )
            )
        }
        return analyze(recognition.fen.value, depth, timeoutMs, onProgress)
    }

    /**
     * Continuously analyzes [position] specifically for [playerSide], always returning only
     * [playerSide]'s best move and never exposing opponent best-move suggestions.
     *
     * When the opponent's king is not currently in check, Stockfish evaluates [position] directly
     * with [playerSide] to move (so an arrow stays available even right after [playerSide] moved).
     * When [playerSide] has just delivered check (making [playerSide]-to-move illegal in UCI),
     * Stockfish evaluates internally from the opponent's forced reply and extracts only
     * [playerSide]'s follow-up move (`pv[1]`) with perspective-adjusted score.
     */
    suspend fun analyzeForPlayerSide(
        position: FenPosition,
        playerSide: FenPosition.Side,
        depth: Int = DEFAULT_ANALYSIS_DEPTH,
        timeoutMs: Long = DEFAULT_ANALYSIS_TIMEOUT_MS,
        onProgress: ((EngineAnalysis) -> Unit)? = null
    ): Result<EngineAnalysis> {
        val opponentSide = ChessAttackDetector.opponent(playerSide)
        val opponentInCheck = ChessAttackDetector.isKingInCheck(position.squares, opponentSide)
        if (!opponentInCheck) {
            val playerFen = if (position.sideToMove == playerSide) {
                position
            } else {
                FenComposer.composeFen(position.placement, playerSide)
            }
            return analyze(playerFen.value, depth, timeoutMs, onProgress)
        }

        // Opponent king is in check: UCI requires opponent to move first; extract only playerSide's follow-up.
        val opponentFen = if (position.sideToMove == opponentSide) {
            position
        } else {
            FenComposer.composeFen(position.placement, opponentSide)
        }
        return analyze(
            fen = opponentFen.value,
            depth = depth,
            timeoutMs = timeoutMs,
            onProgress = onProgress?.let { callback ->
                { raw ->
                    val projected = projectPlayerFollowUp(raw, playerSide)
                    if (projected.bestMove != NO_MOVE) {
                        callback(projected)
                    }
                }
            }
        ).map { raw -> projectPlayerFollowUp(raw, playerSide) }
    }

    /**
     * Runs a UCI position analysis for a validated playable [fen] up to [depth].
     */
    suspend fun analyze(
        fen: String,
        depth: Int = DEFAULT_ANALYSIS_DEPTH,
        timeoutMs: Long = DEFAULT_ANALYSIS_TIMEOUT_MS,
        onProgress: ((EngineAnalysis) -> Unit)? = null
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
                val result = coroutineScope {
                    var timedOut = false
                    var finishedNormally = false

                    // Fires immediately when the coroutine enters the CANCELLING state so a
                    // blocking readLine() is unblocked right away by sending UCI "stop".
                    val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            if (!finishedNormally && isProcessAlive()) {
                                runCatching { sendLine("stop") }
                            }
                        }
                    }

                    val timeoutWatchdog = launch {
                        delay(timeoutMs)
                        timedOut = true
                        if (isProcessAlive()) {
                            runCatching { sendLine("stop") }
                            delay(STOP_GRACE_MS)
                            if (isProcessAlive()) {
                                // Force-unblock stalled stdout read if engine ignores stop.
                                cleanupProcessLocked()
                            }
                        }
                    }

                    try {
                        currentCoroutineContext().ensureActive()
                        sendLine("position fen ${position.value}")
                        sendLine("go depth $depth")

                        var latestDepth = 0
                        var latestScore: EvaluationScore? = null
                        var latestPv: List<String> = emptyList()
                        var lastEmittedDepth = 0
                        var lastEmittedMove: String? = null
                        val minProgressDepth = minOf(depth, MIN_PROGRESS_DEPTH)

                        val currentReader = reader ?: throw IOException("Engine reader is closed.")
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val line = try {
                                currentReader.readLine()
                            } catch (ioe: IOException) {
                                currentCoroutineContext().ensureActive()
                                if (timedOut) {
                                    throw IOException("Stockfish analysis timed out after ${timeoutMs}ms.", ioe)
                                }
                                throw ioe
                            } ?: run {
                                currentCoroutineContext().ensureActive()
                                throw IOException(
                                    if (timedOut) {
                                        "Stockfish analysis timed out after ${timeoutMs}ms."
                                    } else {
                                        "Stockfish process terminated unexpectedly."
                                    }
                                )
                            }

                            currentCoroutineContext().ensureActive()

                            UciOutputParser.parseInfo(line)?.let { info ->
                                if (info.depth >= latestDepth) {
                                    latestDepth = info.depth
                                    if (info.score != null) latestScore = info.score
                                    if (info.pv.isNotEmpty()) latestPv = info.pv

                                    val liveMove = latestPv.firstOrNull()
                                    if (onProgress != null &&
                                        liveMove != null &&
                                        latestDepth >= minProgressDepth &&
                                        (latestDepth > lastEmittedDepth || liveMove != lastEmittedMove)
                                    ) {
                                        lastEmittedDepth = latestDepth
                                        lastEmittedMove = liveMove
                                        onProgress(
                                            EngineAnalysis(
                                                bestMove = liveMove,
                                                ponderMove = latestPv.getOrNull(1),
                                                depth = latestDepth,
                                                score = latestScore,
                                                pv = latestPv,
                                                sideToMove = position.sideToMove
                                            )
                                        )
                                    }
                                }
                            }

                            val bestMove = UciOutputParser.parseBestMove(line)
                            if (bestMove != null) {
                                if (timedOut) {
                                    throw IOException("Stockfish analysis timed out after ${timeoutMs}ms.")
                                }
                                finishedNormally = true
                                return@coroutineScope EngineAnalysis(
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
                    } finally {
                        finishedNormally = true
                        timeoutWatchdog.cancel()
                        cancelWatcher.cancel()
                    }
                }
                Result.success(result)
            } catch (ce: CancellationException) {
                withContext(NonCancellable) {
                    if (isProcessAlive()) {
                        runCatching { sendLine("stop") }
                        // Verify stdout is cleanly synchronized before releasing commandMutex,
                        // with a process-killing watchdog so a hung engine can never stall readLine().
                        val drained = runCatching {
                            coroutineScope {
                                val drainWatchdog = launch {
                                    delay(STOP_GRACE_MS)
                                    if (isProcessAlive()) {
                                        cleanupProcessLocked()
                                    }
                                }
                                try {
                                    sendLine("isready")
                                    readUntilPrefix("readyok")
                                } finally {
                                    drainWatchdog.cancel()
                                }
                            }
                        }.isSuccess
                        if (!drained) {
                            cleanupProcessLocked()
                            _status.value = EngineStatus.OFFLINE
                        }
                    }
                }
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

    private fun applyThreadsOptionLocked(threads: Int) {
        sendLine("setoption name Threads value $threads")
        sendLine("isready")
        readUntilPrefix("readyok")
        configuredThreads = threads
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

    private fun projectPlayerFollowUp(
        opponentAnalysis: EngineAnalysis,
        playerSide: FenPosition.Side
    ): EngineAnalysis {
        val playerFollowUp = opponentAnalysis.pv.getOrNull(1)
            ?: opponentAnalysis.ponderMove
            ?: NO_MOVE
        val playerPv = when {
            opponentAnalysis.pv.size > 1 -> opponentAnalysis.pv.drop(1)
            playerFollowUp != NO_MOVE -> listOf(playerFollowUp)
            else -> emptyList()
        }
        return EngineAnalysis(
            bestMove = playerFollowUp,
            ponderMove = playerPv.getOrNull(1),
            depth = opponentAnalysis.depth,
            score = opponentAnalysis.score?.negate(),
            pv = playerPv,
            sideToMove = playerSide
        )
    }

    companion object {
        const val STOCKFISH_LIB_NAME = "libstockfish.so"
        const val DEFAULT_ANALYSIS_DEPTH = 10
        const val MAX_ANALYSIS_DEPTH = 30
        const val MAX_THREADS = 4
        const val DEFAULT_INIT_TIMEOUT_MS = 10_000L
        const val DEFAULT_READY_TIMEOUT_MS = 5_000L
        const val DEFAULT_ANALYSIS_TIMEOUT_MS = 30_000L
        const val MIN_PROGRESS_DEPTH = 4
        const val NO_MOVE = "(none)"
        private const val STOP_GRACE_MS = 1_000L

        fun forContext(context: Context): ChessEngine {
            val binary = File(context.applicationInfo.nativeLibraryDir, STOCKFISH_LIB_NAME)
            return ChessEngine(binaryFile = binary)
        }
    }
}
