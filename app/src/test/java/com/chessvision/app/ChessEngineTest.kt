package com.chessvision.app

import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.SquareContent
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.engine.EvaluationScore
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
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
                go*) echo "info depth 4 score cp 10 pv e2e4" ;;
                stop) echo "bestmove e2e4" ;;
                quit) exit 0 ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        slowScript.setExecutable(true)

        val engine = ChessEngine(slowScript)
        assertTrue(engine.initialize().isSuccess)

        val searchStarted = CompletableDeferred<Unit>()
        val job = async {
            engine.analyze(
                fen = FenPosition.STARTING_POSITION.value,
                depth = 10,
                onProgress = { searchStarted.complete(Unit) }
            )
        }
        searchStarted.await()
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
                      echo "info depth 4 score cp 10 pv e2e4"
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

        val searchStarted = CompletableDeferred<Unit>()
        val job = async {
            engine.analyze(
                fen = FenPosition.SAMPLE_ANALYSIS_POSITION.value,
                depth = 8,
                onProgress = { searchStarted.complete(Unit) }
            )
        }
        // Wait until analyze() is definitely blocked inside readLine() waiting for bestmove.
        searchStarted.await()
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
    fun `analyze streams progressive live updates via onProgress callback`() = runTest {
        val script = tempFolder.newFile("streaming_stockfish.sh")
        script.writeText(
            """
            #!/bin/sh
            while IFS= read -r line; do
              case "${'$'}line" in
                uci) echo "uciok" ;;
                isready) echo "readyok" ;;
                go*)
                  echo "info depth 2 score cp 10 pv d2d4 d7d5"
                  echo "info depth 4 score cp 25 pv e2e4 e7e5"
                  echo "info depth 6 score cp 38 pv e2e4 c7c5 g1f3"
                  echo "bestmove e2e4 ponder c7c5"
                  ;;
                quit) exit 0 ;;
              esac
            done
            """.trimIndent() + "\n"
        )
        script.setExecutable(true)

        val engine = ChessEngine(script)
        assertTrue(engine.initialize().isSuccess)

        val progressEvents = mutableListOf<Pair<Int, String>>()
        val result = engine.analyze(
            fen = FenPosition.STARTING_POSITION.value,
            depth = 6,
            onProgress = { partial -> progressEvents.add(partial.depth to partial.bestMove) }
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf(4 to "e2e4", 6 to "e2e4"), progressEvents)
        assertEquals("e2e4", result.getOrThrow().bestMove)

        engine.close()
    }

    @Test
    fun `analyzeForPlayerSide evaluates player side directly after player moves when opponent is not in check`() = runTest {
        val script = tempFolder.newFile("player_side_stockfish.sh")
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
                      echo "info depth 6 score cp 120 pv g1f3"
                      echo "bestmove g1f3"
                      ;;
                    *" b "*)
                      echo "info depth 6 score cp -120 pv e7e5 g1f3"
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
        assertTrue(engine.initialize().isSuccess)

        // Even though the FEN currently says 'b' (right after White moved e4), analyzeForPlayerSide(WHITE)
        // must evaluate with White to move so only White's move is shown while waiting for Black.
        val afterWhiteE4 = FenPosition("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1")
        val res = engine.analyzeForPlayerSide(
            position = afterWhiteE4,
            playerSide = FenPosition.Side.WHITE,
            depth = 6
        )

        assertTrue(res.isSuccess)
        val analysis = res.getOrThrow()
        assertEquals("g1f3", analysis.bestMove)
        assertEquals(FenPosition.Side.WHITE, analysis.sideToMove)
        assertEquals(EvaluationScore.Centipawns(120), analysis.score)

        engine.close()
    }

    @Test
    fun `analyzeForPlayerSide safely extracts only player follow-up when player just delivered check`() = runTest {
        val script = tempFolder.newFile("check_fallback_stockfish.sh")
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
                      echo "info depth 6 score cp -240 pv g7g6 h5e5"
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
        assertTrue(engine.initialize().isSuccess)

        // White queen on h5 just gave check to Black king on e8 (f7 pawn missing).
        val whiteGaveCheck = FenPosition("rnbqkbnr/ppppp1pp/8/7Q/4P3/8/PPPP1PPP/RNB1KBNR w KQkq - 0 1")
        val res = engine.analyzeForPlayerSide(
            position = whiteGaveCheck,
            playerSide = FenPosition.Side.WHITE,
            depth = 6
        )

        assertTrue(res.isSuccess)
        val analysis = res.getOrThrow()
        // Must NEVER expose opponent's g7g6; returns only White's follow-up h5e5 with White-perspective eval (+2.40).
        assertEquals("h5e5", analysis.bestMove)
        assertEquals(FenPosition.Side.WHITE, analysis.sideToMove)
        assertEquals(EvaluationScore.Centipawns(240), analysis.score)
        assertEquals(listOf("h5e5"), analysis.pv)

        engine.close()
    }
}
