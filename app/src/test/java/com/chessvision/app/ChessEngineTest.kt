package com.chessvision.app

import com.chessvision.app.core.FenPosition
import com.chessvision.app.engine.ChessEngine
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.engine.EvaluationScore
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
}
