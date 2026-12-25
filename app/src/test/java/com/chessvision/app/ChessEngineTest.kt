package com.chessvision.app

import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.engine.EvaluationScore
import com.chessvision.app.engine.MoveCandidate
import com.chessvision.app.engine.UciMove
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChessEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createFakeUciEngineScript(): File {
        val script = tempFolder.newFile("fake_stockfish.sh")
        script.writeText(
            """
            #!/bin/sh
            while IFS= read -r line; do
              case "${'$'}line" in
                uci)
                  echo "id name Stockfish Test"
                  echo "uciok"
                  ;;
                isready)
                  echo "readyok"
                  ;;
                position*)
                  ;;
                go*)
                  echo "info depth 8 score cp 35 pv f1c4 f8c5 c2c3"
                  echo "bestmove f1c4 ponder f8c5"
                  ;;
                stop)
                  echo "bestmove f1c4"
                  ;;
                quit)
                  exit 0
                  ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        script.setExecutable(true)
        return script
    }

    @Test
    fun `initialize, isReady, analyze, and close follow UCI lifecycle`() = runTest {
        val engine = ChessEngine(createFakeUciEngineScript())

        assertEquals(EngineStatus.OFFLINE, engine.status.value)
        assertTrue(engine.initialize().isSuccess)
        assertEquals(EngineStatus.READY, engine.status.value)
        assertTrue(engine.isReady())

        val result = engine.analyze(FenPosition.SAMPLE_ANALYSIS_POSITION.value, depth = 8)
        assertTrue(result.isSuccess)
        val analysis = result.getOrThrow()
        assertEquals("f1c4", analysis.bestMove)
        assertEquals("f8c5", analysis.ponderMove)
        assertEquals(8, analysis.depth)
        assertEquals(EvaluationScore.Centipawns(35), analysis.score)
        assertEquals(listOf("f1c4", "f8c5", "c2c3"), analysis.pv)

        engine.close()
        assertEquals(EngineStatus.OFFLINE, engine.status.value)
        assertFalse(engine.isReady())
    }

    @Test
    fun `analyze rejects invalid FEN without starting search`() = runTest {
        val engine = ChessEngine(createFakeUciEngineScript())
        assertTrue(engine.initialize().isSuccess)

        val result = engine.analyze("not-a-valid-fen", depth = 8)
        assertTrue(result.isFailure)

        engine.close()
    }

    @Test
    fun `stop interrupts an ongoing search cleanly`() = runTest {
        val slowScript = tempFolder.newFile("slow_stockfish.sh")
        slowScript.writeText(
            """
            #!/bin/sh
            while IFS= read -r line; do
              case "${'$'}line" in
                uci) echo "uciok" ;;
                isready) echo "readyok" ;;
                go*) echo "info depth 1 score cp 10 pv e2e4" ;;
                stop) echo "bestmove e2e4" ;;
                quit) exit 0 ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        slowScript.setExecutable(true)

        val engine = ChessEngine(slowScript)
        assertTrue(engine.initialize().isSuccess)

        val job = async {
            engine.analyze(FenPosition.STARTING_POSITION.value, depth = 10)
        }
        delay(100)
        engine.stop()

        val result = job.await()
        assertTrue(result.isSuccess)
        assertEquals("e2e4", result.getOrThrow().bestMove)

        engine.close()
    }

    @Test
    fun `analyze RecognitionResult enforces plausibility and review gate before calling Stockfish`() = runTest {
        val engine = ChessEngine(createFakeUciEngineScript())
        assertTrue(engine.initialize().isSuccess)

        val sampleFen = FenPosition.SAMPLE_ANALYSIS_POSITION
        val baseRecognition = RecognitionResult(
            fen = sampleFen,
            placement = sampleFen.placement,
            squares = sampleFen.squares,
            squareConfidences = FloatArray(64) { 0.95f },
            meanConfidence = 0.95f,
            minConfidence = 0.95f,
            reliable = true,
            plausible = true,
            orientation = BoardOrientation.WHITE_BOTTOM,
            needsReview = false,
            validationIssues = emptyList(),
            corners = BoardCorners(0, 0, 400, 400),
            frameWidth = 400,
            frameHeight = 400
        )

        val okResult = engine.analyze(baseRecognition, depth = 8)
        assertTrue(okResult.isSuccess)
        assertEquals("f1c4", okResult.getOrThrow().bestMove)

        val unreliable = baseRecognition.copy(
            reliable = false,
            needsReview = true,
            minConfidence = 0.55f,
            validationIssues = listOf(RecognitionIssue.LOW_CONFIDENCE)
        )
        assertTrue(engine.analyze(unreliable, depth = 8).isFailure)
        assertTrue(engine.analyze(unreliable, depth = 8, allowUnreliable = true).isSuccess)

        val implausible = baseRecognition.copy(
            plausible = false,
            reliable = false,
            needsReview = true,
            squares = List(64) { SquareContent.EMPTY },
            validationIssues = listOf(RecognitionIssue.MISSING_OR_EXTRA_KING)
        )
        assertTrue(engine.analyze(implausible, depth = 8, allowUnreliable = true).isFailure)

        engine.close()
    }

    @Test
    fun `cancelling search drains stdout cleanly so subsequent analyze returns accurate move`() = runTest {
        val script = tempFolder.newFile("cancellable_stockfish.sh")
        script.writeText(
            """
            #!/bin/sh
            last_pos="start"
            while IFS= read -r line; do
              case "${'$'}line" in
                uci) echo "uciok" ;;
                isready) echo "readyok" ;;
                position*) last_pos="${'$'}line" ;;
                go*)
                  case "${'$'}last_pos" in
                    *r1bqkbnr*)
                      echo "info depth 1 score cp 10 pv e2e4"
                      ;;
                    *)
                      echo "info depth 8 score cp 42 pv d2d4 d7d5"
                      echo "bestmove d2d4 ponder d7d5"
                      ;;
                  esac
                  ;;
                stop) echo "bestmove e2e4" ;;
                quit) exit 0 ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        script.setExecutable(true)

        val engine = ChessEngine(script)
        assertTrue(engine.initialize().isSuccess)

        val job = async {
            engine.analyze(FenPosition.SAMPLE_ANALYSIS_POSITION.value, depth = 8)
        }
        delay(100)
        job.cancel()
        try {
            job.await()
        } catch (_: CancellationException) {
        }

        // Next analysis must NOT consume stale "bestmove e2e4" from the cancelled search
        val next = engine.analyze(FenPosition.STARTING_POSITION.value, depth = 8)
        assertTrue(next.isSuccess)
        assertEquals("d2d4", next.getOrThrow().bestMove)

        engine.close()
    }

    @Test
    fun `analyze with multiPv sends setoption and parses ranked candidates with softmax percentages`() = runTest {
        val logFile = tempFolder.newFile("uci_commands.log")
        val script = tempFolder.newFile("multipv_stockfish.sh")
        script.writeText(
            """
            #!/bin/sh
            multipv=1
            while IFS= read -r line; do
              echo "${'$'}line" >> "${logFile.absolutePath}"
              case "${'$'}line" in
                uci)
                  echo "uciok"
                  ;;
                isready)
                  echo "readyok"
                  ;;
                "setoption name MultiPV value "*)
                  multipv=${'$'}{line##*value }
                  ;;
                go*)
                  if [ "${'$'}multipv" = "3" ]; then
                    echo "info depth 7 multipv 1 score cp 40 pv e2e4 e7e5"
                    echo "info depth 7 multipv 2 score cp 20 pv d2d4 d7d5"
                    echo "info depth 7 multipv 3 score cp -10 pv g1f3 d7d5"
                    echo "info depth 8 currmove e2e4 currmovenumber 1"
                    echo "info depth 8 seldepth 12 multipv 1 score cp 90 pv e7e8q g8f6"
                    echo "info depth 8 seldepth 11 multipv 2 score cp 35 pv d2d4 d7d5 c2c4"
                    echo "info depth 8 seldepth 10 multipv 3 score cp -20 pv c2c4 e7e5"
                    echo "bestmove e7e8q ponder g8f6"
                  else
                    echo "info depth 8 score cp 90 pv e7e8q g8f6"
                    echo "bestmove e7e8q ponder g8f6"
                  fi
                  ;;
                quit)
                  exit 0
                  ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        script.setExecutable(true)

        val engine = ChessEngine(script)
        assertTrue(engine.initialize().isSuccess)

        val result = engine.analyze(
            fen = FenPosition.SAMPLE_ANALYSIS_POSITION.value,
            depth = 8,
            multiPv = 3
        )
        assertTrue(result.isSuccess)
        val analysis = result.getOrThrow()

        assertEquals("e7e8q", analysis.bestMove)
        assertEquals(8, analysis.depth)
        assertEquals(3, analysis.candidates.size)
        assertEquals(100, analysis.candidates.sumOf { it.percentage })

        val c1 = analysis.candidates[0]
        val c2 = analysis.candidates[1]
        val c3 = analysis.candidates[2]
        assertEquals(UciMove("e7", "e8", 'q'), c1.move)
        assertEquals(EvaluationScore.Centipawns(90), c1.score)
        assertEquals(listOf("e7e8q", "g8f6"), c1.pv)
        assertEquals(1, c1.multipv)

        assertEquals(UciMove("d2", "d4", null), c2.move)
        assertEquals(EvaluationScore.Centipawns(35), c2.score)
        assertEquals(2, c2.multipv)

        assertEquals(UciMove("c2", "c4", null), c3.move)
        assertEquals(EvaluationScore.Centipawns(-20), c3.score)
        assertEquals(3, c3.multipv)

        assertTrue(c1.percentage > c2.percentage && c2.percentage > c3.percentage)

        // Switching back to single PV sends MultiPV 1
        val singleResult = engine.analyze(FenPosition.SAMPLE_ANALYSIS_POSITION.value, depth = 8, multiPv = 1)
        assertTrue(singleResult.isSuccess)
        assertEquals(1, singleResult.getOrThrow().candidates.size)
        assertEquals(100, singleResult.getOrThrow().candidates.first().percentage)

        val sentCommands = logFile.readLines()
        assertTrue(sentCommands.contains("setoption name MultiPV value 3"))
        assertTrue(sentCommands.contains("setoption name MultiPV value 1"))

        engine.close()
    }

    @Test
    fun `analyze rejects out-of-range multiPv`() = runTest {
        val engine = ChessEngine(createFakeUciEngineScript())
        assertTrue(engine.initialize().isSuccess)

        assertTrue(engine.analyze(FenPosition.SAMPLE_ANALYSIS_POSITION.value, depth = 8, multiPv = 0).isFailure)
        assertTrue(engine.analyze(FenPosition.SAMPLE_ANALYSIS_POSITION.value, depth = 8, multiPv = 99).isFailure)

        engine.close()
    }

    @Test
    fun `engine and settings expose updated depth and thread defaults and timeout stalls`() = runTest {
        assertEquals(14, AppSettings.DEFAULT_ENGINE_DEPTH)
        assertEquals(20, AppSettings.MAX_ENGINE_DEPTH)
        assertEquals(3_000L, AppSettings.DEFAULT_ENGINE_MOVETIME_MS)
        assertEquals(2, AppSettings.DEFAULT_ENGINE_THREADS)
        assertEquals(14, ChessEngine.DEFAULT_ANALYSIS_DEPTH)
        assertEquals(3_000L, ChessEngine.DEFAULT_ANALYSIS_MOVETIME_MS)
        assertEquals(64, ChessEngine.DEFAULT_HASH_MB)

        val defaults = AppSettings()
        assertEquals(14, defaults.engineDepth)
        assertEquals(3_000L, defaults.engineMoveTimeMs)
        assertEquals(2, defaults.engineThreads)

        // Verify analysis timeout prevents hanging if an engine never emits bestmove
        val stalledScript = tempFolder.newFile("stalled_stockfish.sh")
        stalledScript.writeText(
            """
            #!/bin/sh
            while IFS= read -r line; do
              case "${'$'}line" in
                uci) echo "uciok" ;;
                isready) echo "readyok" ;;
                go*) echo "info depth 1 score cp 5 pv e2e4" ;;
                stop) ;;
                quit) exit 0 ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        stalledScript.setExecutable(true)

        val engine = ChessEngine(stalledScript)
        assertTrue(engine.initialize().isSuccess)
        val result = engine.analyze(
            fen = FenPosition.SAMPLE_ANALYSIS_POSITION.value,
            depth = 14,
            timeoutMs = 300L
        )
        assertTrue(result.isFailure)

        engine.close()
    }

    @Test
    fun `analyze emits progressive onProgress updates only on ascending complete MultiPV depths`() = runTest {
        val script = tempFolder.newFile("progressive_stockfish.sh")
        script.writeText(
            """
            #!/bin/sh
            while IFS= read -r line; do
              case "${'$'}line" in
                uci) echo "uciok" ;;
                isready) echo "readyok" ;;
                go*)
                  echo "info depth 7 multipv 1 score cp 30 pv e2e4 e7e5"
                  echo "info depth 7 multipv 2 score cp 15 pv d2d4 d7d5"
                  echo "info depth 7 multipv 3 score cp 5 pv g1f3 d7d5"
                  echo "info depth 8 multipv 1 score cp 60 lowerbound pv e2e4"
                  echo "info depth 8 multipv 1 score cp 55 pv e2e4 e7e5"
                  echo "info depth 8 multipv 2 score cp 25 pv d2d4 d7d5"
                  echo "info depth 8 currmove c2c4 currmovenumber 3"
                  echo "info depth 8 multipv 3 score cp 0 pv c2c4 e7e5"
                  echo "info depth 8 multipv 3 score cp 2 pv c2c4 e7e5"
                  echo "info depth 9 multipv 1 score cp 58 pv e2e4 e7e5"
                  echo "info depth 9 multipv 2 score cp 28 pv d2d4 d7d5"
                  echo "info depth 10 multipv 1 score cp 70 pv d2d4 d7d5"
                  echo "info depth 10 multipv 2 score cp 40 pv e2e4 e7e5"
                  echo "info depth 10 multipv 3 score cp 10 pv g1f3 g8f6"
                  echo "info depth 11 multipv 1 score cp 75 pv d2d4 d7d5"
                  echo "bestmove d2d4 ponder d7d5"
                  ;;
                quit) exit 0 ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        script.setExecutable(true)

        val engine = ChessEngine(script)
        assertTrue(engine.initialize(threads = 2, multiPv = 3).isSuccess)

        val progressEvents = mutableListOf<Pair<Int, List<MoveCandidate>>>()
        val result = engine.analyze(
            fen = FenPosition.SAMPLE_ANALYSIS_POSITION.value,
            depth = 14,
            multiPv = 3,
            moveTimeMs = 3_000L,
            onProgress = { candidates, depth ->
                progressEvents.add(depth to candidates)
            }
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf(7, 8, 10), progressEvents.map { it.first })

        val depth8Candidates = progressEvents[1].second
        assertEquals(3, depth8Candidates.size)
        assertEquals(100, depth8Candidates.sumOf { it.percentage })
        assertEquals("e2e4", depth8Candidates[0].move.uci)
        assertEquals(EvaluationScore.Centipawns(55), depth8Candidates[0].score)

        val depth10Candidates = progressEvents[2].second
        assertEquals(3, depth10Candidates.size)
        assertEquals(100, depth10Candidates.sumOf { it.percentage })
        assertEquals("d2d4", depth10Candidates[0].move.uci)

        val finalAnalysis = result.getOrThrow()
        assertEquals("d2d4", finalAnalysis.bestMove)
        assertEquals(3, finalAnalysis.candidates.size)

        engine.close()
    }

    @Test
    fun `initialize sends Hash 64 and movetime while skipping unchanged Threads and MultiPV setoptions`() = runTest {
        val logFile = tempFolder.newFile("uci_options.log")
        val script = tempFolder.newFile("options_stockfish.sh")
        script.writeText(
            """
            #!/bin/sh
            while IFS= read -r line; do
              echo "${'$'}line" >> "${logFile.absolutePath}"
              case "${'$'}line" in
                uci) echo "uciok" ;;
                isready) echo "readyok" ;;
                go*)
                  echo "info depth 10 multipv 1 score cp 40 pv e2e4 e7e5"
                  echo "info depth 10 multipv 2 score cp 20 pv d2d4 d7d5"
                  echo "info depth 10 multipv 3 score cp 5 pv g1f3 d7d5"
                  echo "bestmove e2e4 ponder e7e5"
                  ;;
                quit) exit 0 ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        script.setExecutable(true)

        val engine = ChessEngine(script)
        assertTrue(engine.initialize(threads = 2, multiPv = 3).isSuccess)
        // Re-applying identical values must NOT emit redundant setoption commands.
        assertTrue(engine.configureThreads(2).isSuccess)
        assertTrue(engine.configureMultiPv(3).isSuccess)

        assertTrue(
            engine.analyze(
                fen = FenPosition.SAMPLE_ANALYSIS_POSITION.value,
                depth = 12,
                multiPv = 3,
                moveTimeMs = 2_500L
            ).isSuccess
        )
        assertTrue(
            engine.analyze(
                fen = FenPosition.SAMPLE_ANALYSIS_POSITION.value,
                depth = 12,
                multiPv = 3,
                moveTimeMs = 2_500L
            ).isSuccess
        )

        // Changing Threads must emit setoption once.
        assertTrue(engine.configureThreads(3).isSuccess)
        assertTrue(engine.configureThreads(3).isSuccess)

        val sent = logFile.readLines()
        assertEquals(1, sent.count { it == "setoption name Hash value 64" })
        assertEquals(1, sent.count { it == "setoption name Threads value 2" })
        assertEquals(1, sent.count { it == "setoption name Threads value 3" })
        assertEquals(1, sent.count { it == "setoption name MultiPV value 3" })
        assertEquals(2, sent.count { it == "go depth 12 movetime 2500" })

        engine.close()
    }

    @Test
    fun `cancelling progressive search sends stop and allows immediate new search without deadlock`() = runTest {
        val logFile = tempFolder.newFile("uci_cancel_progressive.log")
        val script = tempFolder.newFile("progressive_cancellable_stockfish.sh")
        script.writeText(
            """
            #!/bin/sh
            last_pos=""
            while IFS= read -r line; do
              echo "${'$'}line" >> "${logFile.absolutePath}"
              case "${'$'}line" in
                uci) echo "uciok" ;;
                isready) echo "readyok" ;;
                position*) last_pos="${'$'}line" ;;
                go*)
                  case "${'$'}last_pos" in
                    *r1bqkbnr*)
                      echo "info depth 8 multipv 1 score cp 40 pv f1c4 f8c5"
                      echo "info depth 8 multipv 2 score cp 20 pv d2d4 e5d4"
                      echo "info depth 8 multipv 3 score cp 10 pv f1b5 a7a6"
                      ;;
                    *)
                      echo "info depth 9 multipv 1 score cp 35 pv d2d4 d7d5"
                      echo "info depth 9 multipv 2 score cp 25 pv e2e4 e7e5"
                      echo "info depth 9 multipv 3 score cp 15 pv g1f3 g8f6"
                      echo "bestmove d2d4 ponder d7d5"
                      ;;
                  esac
                  ;;
                stop) echo "bestmove f1c4" ;;
                quit) exit 0 ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        script.setExecutable(true)

        val engine = ChessEngine(script)
        assertTrue(engine.initialize(threads = 2, multiPv = 3).isSuccess)

        val firstDepth8 = CompletableDeferred<Unit>()
        val firstJob = async {
            engine.analyze(
                fen = FenPosition.SAMPLE_ANALYSIS_POSITION.value,
                depth = 14,
                multiPv = 3,
                moveTimeMs = 5_000L,
                onProgress = { _, depth ->
                    if (depth >= 8) firstDepth8.complete(Unit)
                }
            )
        }

        withContext(Dispatchers.Default) {
            withTimeout(5_000L) { firstDepth8.await() }
        }

        firstJob.cancelAndJoin()

        val secondResult = engine.analyze(
            fen = FenPosition.STARTING_POSITION.value,
            depth = 10,
            multiPv = 3,
            moveTimeMs = 3_000L
        )
        assertTrue(secondResult.isSuccess)
        val analysis = secondResult.getOrThrow()
        assertEquals("d2d4", analysis.bestMove)
        assertEquals(3, analysis.candidates.size)

        val commands = logFile.readLines()
        assertTrue(commands.contains("stop"))

        engine.close()
    }

    @Test
    fun `analyzeForPlayerSide evaluates player side directly after player moves when opponent is not in check`() = runTest {
        val script = tempFolder.newFile("player_side_v3_stockfish.sh")
        script.writeText(
            """
            #!/bin/sh
            last_pos=""
            while IFS= read -r line; do
              case "${'$'}line" in
                uci) echo "uciok" ;;
                isready) echo "readyok" ;;
                position*) last_pos="${'$'}line" ;;
                go*)
                  case "${'$'}last_pos" in
                    *" w "*)
                      echo "info depth 8 multipv 1 score cp 120 pv g1f3 d7d5"
                      echo "info depth 8 multipv 2 score cp 95 pv d2d4 d7d5"
                      echo "bestmove g1f3 ponder d7d5"
                      ;;
                    *" b "*)
                      echo "info depth 8 multipv 1 score cp -120 pv e7e5 g1f3"
                      echo "bestmove e7e5 ponder g1f3"
                      ;;
                  esac
                  ;;
                quit) exit 0 ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        script.setExecutable(true)

        val engine = ChessEngine(script)
        assertTrue(engine.initialize(threads = 2, multiPv = 2).isSuccess)

        val afterWhiteE4 = FenPosition("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1")
        val res = engine.analyzeForPlayerSide(
            position = afterWhiteE4,
            playerSide = FenPosition.Side.WHITE,
            depth = 8,
            multiPv = 2
        )

        assertTrue(res.isSuccess)
        val analysis = res.getOrThrow()
        assertEquals("g1f3", analysis.bestMove)
        assertEquals(FenPosition.Side.WHITE, analysis.sideToMove)
        assertEquals(2, analysis.candidates.size)
        assertEquals("g1f3", analysis.candidates[0].move.uci)
        assertEquals("d2d4", analysis.candidates[1].move.uci)

        engine.close()
    }

    @Test
    fun `analyzeForPlayerSide projects only player follow-up candidates when player just delivered check`() = runTest {
        val script = tempFolder.newFile("check_fallback_v3_stockfish.sh")
        script.writeText(
            """
            #!/bin/sh
            last_pos=""
            while IFS= read -r line; do
              case "${'$'}line" in
                uci) echo "uciok" ;;
                isready) echo "readyok" ;;
                position*) last_pos="${'$'}line" ;;
                go*)
                  case "${'$'}last_pos" in
                    *" b "*)
                      echo "info depth 8 multipv 1 score cp -240 pv g7g6 h5e5 d8e7"
                      echo "info depth 8 multipv 2 score cp -310 pv e8e7 h5e5 e7f7"
                      echo "info depth 8 multipv 3 score cp -450 pv e8d8 h5h4 g8f6"
                      echo "bestmove g7g6 ponder h5e5"
                      ;;
                    *)
                      echo "bestmove (none)"
                      ;;
                  esac
                  ;;
                quit) exit 0 ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        script.setExecutable(true)

        val engine = ChessEngine(script)
        assertTrue(engine.initialize(threads = 2, multiPv = 3).isSuccess)

        val whiteGaveCheck = FenPosition("rnbqkbnr/ppppp1pp/8/7Q/4P3/8/PPPP1PPP/RNB1KBNR w KQkq - 0 1")
        val progressMoves = mutableListOf<List<String>>()
        val res = engine.analyzeForPlayerSide(
            position = whiteGaveCheck,
            playerSide = FenPosition.Side.WHITE,
            depth = 8,
            multiPv = 3,
            onProgress = { cands, _ -> progressMoves.add(cands.map { it.move.uci }) }
        )

        assertTrue(res.isSuccess)
        val analysis = res.getOrThrow()
        assertEquals("h5e5", analysis.bestMove)
        assertEquals(FenPosition.Side.WHITE, analysis.sideToMove)
        assertEquals(EvaluationScore.Centipawns(240), analysis.score)
        // Must NEVER include opponent moves g7g6 or e8e7; deduplicates shared follow-up h5e5
        assertEquals(listOf("h5e5", "h5h4"), analysis.candidates.map { it.move.uci })
        assertEquals(100, analysis.candidates.sumOf { it.percentage })
        assertEquals(listOf(listOf("h5e5", "h5h4")), progressMoves)

        engine.close()
    }
}
