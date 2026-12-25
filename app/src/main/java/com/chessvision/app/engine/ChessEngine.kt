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
import java.util.concurrent.atomic.AtomicBoolean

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
    private val processLock = Any()
    private val writeLock = Any()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var writer: BufferedWriter? = null

    @Volatile
    private var reader: BufferedReader? = null

    @Volatile
    private var configuredThreads: Int = DEFAULT_THREADS

    @Volatile
    private var appliedThreads: Int = STOCKFISH_DEFAULT_THREADS

    @Volatile
    private var configuredMultiPv: Int = DEFAULT_MULTI_PV

    @Volatile
    private var appliedMultiPv: Int = DEFAULT_MULTI_PV

    @Volatile
    private var configuredHashMb: Int = DEFAULT_HASH_MB

    @Volatile
    private var appliedHashMb: Int = STOCKFISH_DEFAULT_HASH_MB

    /**
     * Starts the Stockfish process and completes the UCI handshake (`uci` -> `uciok`, `isready` -> `readyok`).
     */
    suspend fun initialize(
        threads: Int = configuredThreads,
        timeoutMs: Long = DEFAULT_INIT_TIMEOUT_MS,
        multiPv: Int = configuredMultiPv,
        hashMb: Int = configuredHashMb
    ): Result<Unit> =
        withContext(ioDispatcher) {
            val safeThreads = threads.coerceIn(1, MAX_THREADS)
            val safeMultiPv = multiPv.coerceIn(1, MAX_MULTI_PV)
            val safeHashMb = hashMb.coerceIn(MIN_HASH_MB, MAX_HASH_MB)
            commandMutex.withLock {
                if (_status.value == EngineStatus.READY && isProcessAlive()) {
                    configuredHashMb = safeHashMb
                    if (appliedHashMb != safeHashMb) {
                        runCatching {
                            withTimeout(DEFAULT_READY_TIMEOUT_MS) {
                                applyHashOptionLocked(safeHashMb)
                            }
                        }
                    }
                    configuredThreads = safeThreads
                    if (appliedThreads != safeThreads) {
                        runCatching {
                            withTimeout(DEFAULT_READY_TIMEOUT_MS) {
                                applyThreadsOptionLocked(safeThreads)
                            }
                        }
                    }
                    configuredMultiPv = safeMultiPv
                    if (appliedMultiPv != safeMultiPv) {
                        runCatching {
                            withTimeout(DEFAULT_READY_TIMEOUT_MS) {
                                applyMultiPvOptionLocked(safeMultiPv)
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

                        sendLine("setoption name Hash value $safeHashMb")
                        appliedHashMb = safeHashMb
                        configuredHashMb = safeHashMb

                        if (safeThreads != STOCKFISH_DEFAULT_THREADS) {
                            sendLine("setoption name Threads value $safeThreads")
                            appliedThreads = safeThreads
                        } else {
                            appliedThreads = STOCKFISH_DEFAULT_THREADS
                        }
                        configuredThreads = safeThreads

                        if (safeMultiPv != DEFAULT_MULTI_PV) {
                            sendLine("setoption name MultiPV value $safeMultiPv")
                            appliedMultiPv = safeMultiPv
                        } else {
                            appliedMultiPv = DEFAULT_MULTI_PV
                        }
                        configuredMultiPv = safeMultiPv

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
            configuredThreads = safeThreads
            if (!isProcessAlive() || _status.value != EngineStatus.READY) {
                return@withLock Result.success(Unit)
            }
            if (appliedThreads == safeThreads) {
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
     * Updates Stockfish `MultiPV` UCI option if the engine is active.
     */
    suspend fun configureMultiPv(multiPv: Int): Result<Unit> = withContext(ioDispatcher) {
        val safeMultiPv = multiPv.coerceIn(1, MAX_MULTI_PV)
        commandMutex.withLock {
            configuredMultiPv = safeMultiPv
            if (!isProcessAlive() || _status.value != EngineStatus.READY) {
                return@withLock Result.success(Unit)
            }
            if (appliedMultiPv == safeMultiPv) {
                return@withLock Result.success(Unit)
            }
            runCatching {
                withTimeout(DEFAULT_READY_TIMEOUT_MS) {
                    applyMultiPvOptionLocked(safeMultiPv)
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
     * Runs a UCI position analysis for a pre-validated [position] up to [depth] or [moveTimeMs].
     */
    suspend fun analyze(
        position: FenPosition,
        depth: Int = DEFAULT_ANALYSIS_DEPTH,
        timeoutMs: Long = DEFAULT_ANALYSIS_TIMEOUT_MS,
        multiPv: Int = configuredMultiPv,
        moveTimeMs: Long? = DEFAULT_ANALYSIS_MOVETIME_MS,
        onProgress: ((candidates: List<MoveCandidate>, depth: Int) -> Unit)? = null
    ): Result<EngineAnalysis> = analyze(position.value, depth, timeoutMs, multiPv, moveTimeMs, onProgress)

    /**
     * Runs a UCI position analysis for a [RecognitionResult] after verifying plausibility and
     * review gating. Low-confidence results are blocked unless [allowUnreliable] is true.
     */
    suspend fun analyze(
        recognition: RecognitionResult,
        depth: Int = DEFAULT_ANALYSIS_DEPTH,
        timeoutMs: Long = DEFAULT_ANALYSIS_TIMEOUT_MS,
        allowUnreliable: Boolean = false,
        multiPv: Int = configuredMultiPv,
        moveTimeMs: Long? = DEFAULT_ANALYSIS_MOVETIME_MS,
        onProgress: ((candidates: List<MoveCandidate>, depth: Int) -> Unit)? = null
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
        return analyze(recognition.fen.value, depth, timeoutMs, multiPv, moveTimeMs, onProgress)
    }

    /**
     * Continuously analyzes [recognition] specifically for `recognition.fen.sideToMove`, always
     * returning only that side's best moves and never exposing opponent move suggestions.
     */
    suspend fun analyzeForPlayerSide(
        recognition: RecognitionResult,
        depth: Int = DEFAULT_ANALYSIS_DEPTH,
        timeoutMs: Long = DEFAULT_ANALYSIS_TIMEOUT_MS,
        allowUnreliable: Boolean = false,
        multiPv: Int = configuredMultiPv,
        moveTimeMs: Long? = DEFAULT_ANALYSIS_MOVETIME_MS,
        onProgress: ((candidates: List<MoveCandidate>, depth: Int) -> Unit)? = null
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
        return analyzeForPlayerSide(
            position = recognition.fen,
            playerSide = recognition.fen.sideToMove,
            depth = depth,
            timeoutMs = timeoutMs,
            multiPv = multiPv,
            moveTimeMs = moveTimeMs,
            onProgress = onProgress
        )
    }

    /**
     * Continuously analyzes [position] specifically for [playerSide], always returning only
     * [playerSide]'s best move candidates and never exposing opponent best-move suggestions.
     *
     * When the opponent's king is not in check, Stockfish evaluates [position] directly with
     * [playerSide] to move (so arrows remain available even right after [playerSide] moved).
     * When [playerSide] has just delivered check (making [playerSide]-to-move illegal in UCI),
     * Stockfish evaluates internally from the opponent's forced reply and projects only
     * [playerSide]'s follow-up move(s) (`pv[1]`) with perspective-adjusted scores.
     */
    suspend fun analyzeForPlayerSide(
        position: FenPosition,
        playerSide: FenPosition.Side,
        depth: Int = DEFAULT_ANALYSIS_DEPTH,
        timeoutMs: Long = DEFAULT_ANALYSIS_TIMEOUT_MS,
        multiPv: Int = configuredMultiPv,
        moveTimeMs: Long? = DEFAULT_ANALYSIS_MOVETIME_MS,
        onProgress: ((candidates: List<MoveCandidate>, depth: Int) -> Unit)? = null
    ): Result<EngineAnalysis> {
        val opponentSide = ChessAttackDetector.opponent(playerSide)
        val opponentInCheck = ChessAttackDetector.isKingInCheck(position.squares, opponentSide)
        if (!opponentInCheck) {
            val playerFen = if (position.sideToMove == playerSide) {
                position
            } else {
                FenComposer.composeFen(position.placement, playerSide)
            }
            return analyze(
                fen = playerFen.value,
                depth = depth,
                timeoutMs = timeoutMs,
                multiPv = multiPv,
                moveTimeMs = moveTimeMs,
                onProgress = onProgress
            )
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
            multiPv = multiPv,
            moveTimeMs = moveTimeMs,
            onProgress = onProgress?.let { callback ->
                { rawCandidates, progressDepth ->
                    val projected = projectOpponentCheckCandidates(rawCandidates)
                    if (projected.isNotEmpty()) {
                        callback(projected, progressDepth)
                    }
                }
            }
        ).map { raw -> projectOpponentCheckAnalysis(raw, playerSide) }
    }

    /**
     * Runs a UCI position analysis for a validated playable [fen] up to [depth] or [moveTimeMs].
     * When [onProgress] is provided, it is invoked each time depth strictly increases and all
     * `1..multiPv` exact PV lines for that depth are complete.
     */
    suspend fun analyze(
        fen: String,
        depth: Int = DEFAULT_ANALYSIS_DEPTH,
        timeoutMs: Long = DEFAULT_ANALYSIS_TIMEOUT_MS,
        multiPv: Int = configuredMultiPv,
        moveTimeMs: Long? = DEFAULT_ANALYSIS_MOVETIME_MS,
        onProgress: ((candidates: List<MoveCandidate>, depth: Int) -> Unit)? = null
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

        if (multiPv !in 1..MAX_MULTI_PV) {
            return@withContext Result.failure(
                IllegalArgumentException("MultiPV must be between 1 and $MAX_MULTI_PV, got $multiPv.")
            )
        }

        if (moveTimeMs != null && moveTimeMs <= 0L) {
            return@withContext Result.failure(
                IllegalArgumentException("Move time must be positive, got $moveTimeMs.")
            )
        }

        commandMutex.withLock {
            if (!isProcessAlive() || _status.value != EngineStatus.READY) {
                return@withContext Result.failure(
                    IllegalStateException("Engine is not ready (status=${_status.value}).")
                )
            }

            val stopSent = AtomicBoolean(false)
            try {
                if (appliedMultiPv != multiPv) {
                    withTimeout(DEFAULT_READY_TIMEOUT_MS) {
                        applyMultiPvOptionLocked(multiPv)
                    }
                }

                val result = coroutineScope {
                    ensureActive()
                    var timedOut = false
                    val searchFinished = AtomicBoolean(false)
                    val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            if (!searchFinished.get() && isProcessAlive()) {
                                runCatching { sendStopOnce(stopSent) }
                            }
                        }
                    }
                    val timeoutWatchdog = launch {
                        delay(timeoutMs)
                        timedOut = true
                        if (isProcessAlive()) {
                            runCatching { sendStopOnce(stopSent) }
                            delay(STOP_GRACE_MS)
                            if (isProcessAlive()) {
                                // Force-unblock stalled stdout read if engine ignores stop.
                                cleanupProcessLocked()
                            }
                        }
                    }

                    try {
                        ensureActive()
                        sendLine("position fen ${position.value}")
                        val goCommand = if (moveTimeMs != null) {
                            "go depth $depth movetime $moveTimeMs"
                        } else {
                            "go depth $depth"
                        }
                        sendLine(goCommand)

                        var latestDepth = 0
                        var latestScore: EvaluationScore? = null
                        var latestPv: List<String> = emptyList()
                        val infosByDepth = sortedMapOf<Int, MutableMap<Int, UciInfo>>()
                        val exactInfosByDepth = mutableMapOf<Int, MutableMap<Int, UciInfo>>()
                        var maxMultiPvSeen = 0
                        var lastProgressDepth = 0

                        val currentReader = reader ?: throw IOException("Engine reader is closed.")
                        while (true) {
                            val line = try {
                                currentReader.readLine()
                            } catch (ioe: IOException) {
                                if (timedOut) {
                                    throw IOException("Stockfish analysis timed out after ${timeoutMs}ms.", ioe)
                                }
                                throw ioe
                            } ?: throw IOException(
                                if (timedOut) {
                                    "Stockfish analysis timed out after ${timeoutMs}ms."
                                } else {
                                    "Stockfish process terminated unexpectedly."
                                }
                            )

                            ensureActive()

                            UciOutputParser.parseInfo(line)?.let { info ->
                                if (info.depth >= latestDepth && info.multipv == 1) {
                                    latestDepth = info.depth
                                    if (info.score != null) latestScore = info.score
                                    if (info.pv.isNotEmpty()) latestPv = info.pv
                                }
                                if (info.pv.isNotEmpty() && info.multipv in 1..multiPv) {
                                    val depthMap = infosByDepth.getOrPut(info.depth) { sortedMapOf() }
                                    depthMap[info.multipv] = info
                                    if (info.multipv > maxMultiPvSeen) {
                                        maxMultiPvSeen = info.multipv
                                    }

                                    if (!info.isBound) {
                                        val exactMap = exactInfosByDepth.getOrPut(info.depth) { sortedMapOf() }
                                        exactMap[info.multipv] = info
                                        if (onProgress != null && info.depth > lastProgressDepth) {
                                            val completeCandidates = buildCompleteDepthCandidates(exactMap, multiPv)
                                            if (completeCandidates != null) {
                                                lastProgressDepth = info.depth
                                                onProgress.invoke(completeCandidates, info.depth)
                                            }
                                        }
                                    }
                                }
                            }

                            val bestMove = UciOutputParser.parseBestMove(line)
                            if (bestMove != null) {
                                searchFinished.set(true)
                                if (timedOut) {
                                    throw IOException("Stockfish analysis timed out after ${timeoutMs}ms.")
                                }
                                val candidates = buildCandidates(
                                    bestMove = bestMove.first,
                                    latestDepth = latestDepth,
                                    latestScore = latestScore,
                                    latestPv = latestPv,
                                    infosByDepth = infosByDepth,
                                    maxMultiPvSeen = maxMultiPvSeen,
                                    requestedMultiPv = multiPv
                                )
                                val topCandidate = candidates.firstOrNull()
                                return@coroutineScope EngineAnalysis(
                                    bestMove = bestMove.first,
                                    ponderMove = bestMove.second,
                                    depth = topCandidate?.depth ?: latestDepth,
                                    score = topCandidate?.score ?: latestScore,
                                    pv = topCandidate?.pv ?: latestPv,
                                    sideToMove = position.sideToMove,
                                    candidates = candidates
                                )
                            }
                        }
                        @Suppress("UNREACHABLE_CODE")
                        error("Unreachable")
                    } finally {
                        searchFinished.set(true)
                        cancelWatcher.cancel()
                        timeoutWatchdog.cancel()
                    }
                }
                Result.success(result)
            } catch (ce: CancellationException) {
                withContext(NonCancellable) {
                    if (isProcessAlive()) {
                        val drained = AtomicBoolean(false)
                        val drainWatchdog = launch {
                            delay(STOP_GRACE_MS)
                            if (!drained.get() && isProcessAlive()) {
                                cleanupProcessLocked()
                            }
                        }
                        try {
                            runCatching {
                                sendStopOnce(stopSent)
                                sendLine("isready")
                                readUntilPrefix("readyok")
                                drained.set(true)
                            }
                        } finally {
                            drainWatchdog.cancel()
                        }
                        if (!drained.get()) {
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

    private fun applyHashOptionLocked(hashMb: Int) {
        sendLine("setoption name Hash value $hashMb")
        sendLine("isready")
        readUntilPrefix("readyok")
        appliedHashMb = hashMb
        configuredHashMb = hashMb
    }

    private fun applyThreadsOptionLocked(threads: Int) {
        sendLine("setoption name Threads value $threads")
        sendLine("isready")
        readUntilPrefix("readyok")
        appliedThreads = threads
        configuredThreads = threads
    }

    private fun applyMultiPvOptionLocked(multiPv: Int) {
        sendLine("setoption name MultiPV value $multiPv")
        sendLine("isready")
        readUntilPrefix("readyok")
        appliedMultiPv = multiPv
    }

    private fun buildCompleteDepthCandidates(
        depthMap: Map<Int, UciInfo>,
        requestedMultiPv: Int
    ): List<MoveCandidate>? {
        if (depthMap.size < requestedMultiPv) return null
        val selectedInfos = LinkedHashMap<String, UciInfo>(requestedMultiPv)
        for (pvIdx in 1..requestedMultiPv) {
            val info = depthMap[pvIdx] ?: return null
            val firstMove = info.pv.firstOrNull() ?: return null
            selectedInfos.putIfAbsent(firstMove, info)
        }
        val parsedEntries = selectedInfos.values.mapNotNull { info ->
            val uci = info.pv.firstOrNull() ?: return@mapNotNull null
            val parsedMove = UciMove.parse(uci) ?: return@mapNotNull null
            parsedMove to info
        }
        if (parsedEntries.size < requestedMultiPv) return null

        val percentages = CandidateProbabilityCalculator.computePercentages(
            parsedEntries.map { it.second.score }
        )
        return parsedEntries.mapIndexed { index, (move, info) ->
            MoveCandidate(
                move = move,
                score = info.score,
                depth = info.depth,
                pv = info.pv,
                percentage = percentages[index],
                multipv = info.multipv
            )
        }
    }

    private fun buildCandidates(
        bestMove: String,
        latestDepth: Int,
        latestScore: EvaluationScore?,
        latestPv: List<String>,
        infosByDepth: Map<Int, Map<Int, UciInfo>>,
        maxMultiPvSeen: Int,
        requestedMultiPv: Int
    ): List<MoveCandidate> {
        val highestDepth = infosByDepth.keys.maxOrNull()
        val completeDepth = if (maxMultiPvSeen > 0) {
            infosByDepth.keys.sortedDescending().firstOrNull { d ->
                (infosByDepth[d]?.size ?: 0) >= maxMultiPvSeen
            }
        } else {
            null
        }

        val selectedInfos = LinkedHashMap<String, UciInfo>()
        if (highestDepth != null) {
            val topMap = infosByDepth[highestDepth].orEmpty()
            for (info in topMap.values.sortedBy { it.multipv }) {
                val firstMove = info.pv.firstOrNull() ?: continue
                selectedInfos.putIfAbsent(firstMove, info)
            }
            if (completeDepth != null && completeDepth != highestDepth && selectedInfos.size < maxMultiPvSeen) {
                val fallbackMap = infosByDepth[completeDepth].orEmpty()
                for (info in fallbackMap.values.sortedBy { it.multipv }) {
                    if (selectedInfos.size >= maxMultiPvSeen) break
                    val firstMove = info.pv.firstOrNull() ?: continue
                    selectedInfos.putIfAbsent(firstMove, info)
                }
            }
        }

        val parsedEntries = selectedInfos.values
            .take(requestedMultiPv)
            .mapNotNull { info ->
                val uci = info.pv.firstOrNull() ?: return@mapNotNull null
                val parsedMove = UciMove.parse(uci) ?: return@mapNotNull null
                parsedMove to info
            }

        if (parsedEntries.isEmpty()) {
            val fallbackMove = UciMove.parse(bestMove) ?: return emptyList()
            val fallbackPv = if (latestPv.isNotEmpty()) latestPv else listOf(bestMove)
            return listOf(
                MoveCandidate(
                    move = fallbackMove,
                    score = latestScore,
                    depth = latestDepth,
                    pv = fallbackPv,
                    percentage = 100,
                    multipv = 1
                )
            )
        }

        val percentages = CandidateProbabilityCalculator.computePercentages(
            parsedEntries.map { it.second.score }
        )

        return parsedEntries.mapIndexed { index, (move, info) ->
            MoveCandidate(
                move = move,
                score = info.score,
                depth = info.depth,
                pv = info.pv,
                percentage = percentages[index],
                multipv = info.multipv
            )
        }
    }

    private fun isProcessAlive(): Boolean = process?.isAlive == true

    private fun sendStopOnce(stopSent: AtomicBoolean) {
        synchronized(writeLock) {
            if (stopSent.compareAndSet(false, true) && isProcessAlive()) {
                val out = writer ?: return
                out.write("stop")
                out.newLine()
                out.flush()
            }
        }
    }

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
        synchronized(processLock) {
            val proc = process
            if (proc != null && proc.isAlive) {
                runCatching { sendLine("quit") }
                val exited = runCatching { proc.waitFor(500, TimeUnit.MILLISECONDS) }.getOrDefault(false)
                if (!exited) {
                    proc.destroyForcibly()
                }
            }
            synchronized(writeLock) {
                runCatching { writer?.close() }
                writer = null
            }
            runCatching { reader?.close() }
            reader = null
            process = null
            appliedThreads = STOCKFISH_DEFAULT_THREADS
            appliedMultiPv = DEFAULT_MULTI_PV
            appliedHashMb = STOCKFISH_DEFAULT_HASH_MB
        }
    }

    private fun projectOpponentCheckCandidates(
        opponentCandidates: List<MoveCandidate>
    ): List<MoveCandidate> {
        val uniqueByMove = LinkedHashMap<String, MoveCandidate>()
        for (candidate in opponentCandidates) {
            val followUpUci = candidate.pv.getOrNull(1) ?: continue
            val followUpMove = UciMove.parse(followUpUci) ?: continue
            uniqueByMove.putIfAbsent(
                followUpMove.uci,
                MoveCandidate(
                    move = followUpMove,
                    score = candidate.score?.negate(),
                    depth = candidate.depth,
                    pv = candidate.pv.drop(1),
                    percentage = 0,
                    multipv = 1
                )
            )
        }
        val list = uniqueByMove.values.toList()
        if (list.isEmpty()) return emptyList()
        val percentages = CandidateProbabilityCalculator.computePercentages(list.map { it.score })
        return list.mapIndexed { index, item ->
            item.copy(
                percentage = percentages[index],
                multipv = index + 1
            )
        }
    }

    private fun projectOpponentCheckAnalysis(
        opponentAnalysis: EngineAnalysis,
        playerSide: FenPosition.Side
    ): EngineAnalysis {
        var projectedCandidates = projectOpponentCheckCandidates(opponentAnalysis.candidates)
        if (projectedCandidates.isEmpty()) {
            val fallbackUci = opponentAnalysis.pv.getOrNull(1) ?: opponentAnalysis.ponderMove
            val parsedFallback = fallbackUci?.let(UciMove::parse)
            if (parsedFallback != null) {
                val followUpPv = if (opponentAnalysis.pv.size > 1) {
                    opponentAnalysis.pv.drop(1)
                } else {
                    listOf(parsedFallback.uci)
                }
                projectedCandidates = listOf(
                    MoveCandidate(
                        move = parsedFallback,
                        score = opponentAnalysis.score?.negate(),
                        depth = opponentAnalysis.depth,
                        pv = followUpPv,
                        percentage = 100,
                        multipv = 1
                    )
                )
            }
        }
        val top = projectedCandidates.firstOrNull()
        return EngineAnalysis(
            bestMove = top?.move?.uci ?: NO_MOVE,
            ponderMove = top?.pv?.getOrNull(1),
            depth = top?.depth ?: opponentAnalysis.depth,
            score = top?.score ?: opponentAnalysis.score?.negate(),
            pv = top?.pv ?: emptyList(),
            sideToMove = playerSide,
            candidates = projectedCandidates
        )
    }

    companion object {
        const val STOCKFISH_LIB_NAME = "libstockfish.so"
        const val DEFAULT_ANALYSIS_DEPTH = 14
        const val MAX_ANALYSIS_DEPTH = 30
        const val DEFAULT_ANALYSIS_MOVETIME_MS = 3_000L
        const val DEFAULT_THREADS = 2
        const val MAX_THREADS = 4
        const val DEFAULT_HASH_MB = 64
        const val MIN_HASH_MB = 1
        const val MAX_HASH_MB = 512
        const val DEFAULT_MULTI_PV = 1
        const val OVERLAY_MULTI_PV = 3
        const val MAX_MULTI_PV = 5
        const val DEFAULT_INIT_TIMEOUT_MS = 10_000L
        const val DEFAULT_READY_TIMEOUT_MS = 5_000L
        const val DEFAULT_ANALYSIS_TIMEOUT_MS = 30_000L
        const val NO_MOVE = "(none)"
        private const val STOCKFISH_DEFAULT_THREADS = 1
        private const val STOCKFISH_DEFAULT_HASH_MB = 16
        private const val STOP_GRACE_MS = 1_000L

        fun forContext(context: Context): ChessEngine {
            val binary = File(context.applicationInfo.nativeLibraryDir, STOCKFISH_LIB_NAME)
            return ChessEngine(binaryFile = binary)
        }
    }
}
