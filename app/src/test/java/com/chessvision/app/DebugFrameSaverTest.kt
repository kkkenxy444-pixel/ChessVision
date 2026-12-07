package com.chessvision.app

import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.BoardLock
import com.chessvision.app.core.BoardLockMode
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.TurnMode
import com.chessvision.app.overlay.DebugFrameSaver
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.RecognitionDiagnostics
import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionPath
import com.chessvision.app.recognition.RecognitionResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DebugFrameSaverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `app settings disables saveDebugFrames by default and allows enabling`() {
        val defaults = AppSettings()
        assertFalse(defaults.saveDebugFrames)
        assertTrue(defaults.copy(saveDebugFrames = true).saveDebugFrames)
    }

    @Test
    fun `formatDebugReport includes FEN, orientation, sideToMove, and all 64 square confidences`() {
        val fen = FenPosition.SAMPLE_ANALYSIS_POSITION
        val confidences = FloatArray(64) { i -> 0.5f + (i / 200f) }
        val rec = RecognitionResult(
            fen = fen,
            placement = fen.placement,
            squares = fen.squares,
            squareConfidences = confidences,
            meanConfidence = 0.66f,
            minConfidence = 0.50f,
            reliable = false,
            plausible = true,
            orientation = BoardOrientation.BLACK_BOTTOM,
            needsReview = true,
            validationIssues = listOf(RecognitionIssue.LOW_CONFIDENCE),
            corners = BoardCorners(10, 200, 650, 840),
            frameWidth = 720,
            frameHeight = 1600
        )

        val report = DebugFrameSaver.formatDebugReport(
            recognition = rec,
            rejectionMessage = "Akurasi deteksi rendah (50%).",
            settings = AppSettings(turnMode = TurnMode.AUTO, saveDebugFrames = true),
            bitmapWidth = 720,
            bitmapHeight = 1600,
            timestamp = "20261205_235900_000"
        )

        assertTrue(report.contains("FEN: ${fen.value}"))
        assertTrue(report.contains("Orientation: BLACK_BOTTOM"))
        assertTrue(report.contains("SideToMove: WHITE"))
        assertTrue(report.contains("a1="))
        assertTrue(report.contains("e4="))
        assertTrue(report.contains("h8="))
        assertTrue(report.contains("0.500"))
    }

    @Test
    fun `formatDebugReport handles null recognition cleanly`() {
        val report = DebugFrameSaver.formatDebugReport(
            recognition = null,
            rejectionMessage = "Papan catur tidak terdeteksi di layar.",
            settings = AppSettings(saveDebugFrames = true),
            bitmapWidth = 1080,
            bitmapHeight = 2400
        )
        assertTrue(report.contains("FEN: <none>"))
        assertTrue(report.contains("Papan catur tidak terdeteksi"))
        assertTrue(report.contains("LockStatus: none"))
        assertTrue(report.contains("RecognitionPath: full (fastPath=false, fallback=false)"))
        assertTrue(report.contains("Boardness: <none>"))
    }

    @Test
    fun `formatDebugReport includes auto lock fast path and boardness metadata`() {
        val fen = FenPosition.SAMPLE_ANALYSIS_POSITION
        val autoLock = BoardLock.fromPixelCorners(
            corners = BoardCorners(10, 200, 650, 840),
            frameWidth = 720,
            frameHeight = 1600,
            isManual = false
        )!!
        val rec = RecognitionResult(
            fen = fen,
            placement = fen.placement,
            squares = fen.squares,
            squareConfidences = FloatArray(64) { 0.60f },
            meanConfidence = 0.60f,
            minConfidence = 0.60f,
            reliable = false,
            plausible = true,
            orientation = BoardOrientation.WHITE_BOTTOM,
            needsReview = true,
            validationIssues = listOf(RecognitionIssue.LOW_CONFIDENCE),
            corners = BoardCorners(10, 200, 650, 840),
            frameWidth = 720,
            frameHeight = 1600,
            recognitionPath = RecognitionPath.LOCKED_FAST_PATH,
            boardnessScore = 0.9412f
        )
        val diag = RecognitionDiagnostics(
            path = RecognitionPath.LOCKED_FAST_PATH,
            boardness = 0.9412f,
            lockValidationFailed = false,
            lockedAreaBoardness = 0.9412f,
            lockMode = BoardLockMode.AUTO,
            frameWidth = 720,
            frameHeight = 1600
        )

        val report = DebugFrameSaver.formatDebugReport(
            recognition = rec,
            rejectionMessage = "Akurasi deteksi rendah (60%).",
            settings = AppSettings(saveDebugFrames = true, boardLock = autoLock),
            bitmapWidth = 720,
            bitmapHeight = 1600,
            diagnostics = diag
        )

        assertTrue(report.contains("LockStatus: auto"))
        assertTrue(report.contains("RecognitionPath: fast (fastPath=true, fallback=false)"))
        assertTrue(report.contains("Boardness: 0.9412"))
    }

    @Test
    fun `formatDebugReport includes manual lock fallback path and boardness even when recognition is null`() {
        val manualLock = BoardLock.fromPixelCorners(
            corners = BoardCorners(10, 200, 650, 840),
            frameWidth = 720,
            frameHeight = 1600,
            isManual = true
        )!!
        val diag = RecognitionDiagnostics(
            path = RecognitionPath.LOCKED_FALLBACK,
            boardness = 0.1850f,
            lockValidationFailed = true,
            manualLockFallbackTriggered = true,
            lockedAreaBoardness = 0.1850f,
            lockMode = BoardLockMode.MANUAL,
            frameWidth = 720,
            frameHeight = 1600
        )

        val report = DebugFrameSaver.formatDebugReport(
            recognition = null,
            rejectionMessage = "Papan catur tidak terdeteksi di layar.",
            settings = AppSettings(saveDebugFrames = true, boardLock = manualLock),
            bitmapWidth = 720,
            bitmapHeight = 1600,
            diagnostics = diag
        )

        assertTrue(report.contains("LockStatus: manual"))
        assertTrue(report.contains("RecognitionPath: fallback (fastPath=false, fallback=true)"))
        assertTrue(report.contains("Boardness: 0.1850"))
        assertTrue(report.contains("LockedAreaBoardness: 0.1850"))
    }

    @Test
    fun `pruneOldDebugFiles keeps at most maxFiles newest files`() {
        val dir = tempFolder.newFolder("debug")
        for (i in 1..14) {
            val file = dir.resolve("20261205_0000${"%02d".format(i)}_000_frame.png")
            file.writeText("f$i")
            file.setLastModified(1_000_000L + i * 1_000L)
        }

        DebugFrameSaver.pruneOldDebugFiles(dir, maxFiles = 10)

        val remaining = dir.listFiles()?.map { it.name }?.sorted().orEmpty()
        assertEquals(10, remaining.size)
        for (i in 1..4) {
            assertFalse(remaining.contains("20261205_0000${"%02d".format(i)}_000_frame.png"))
        }
        for (i in 5..14) {
            assertTrue(remaining.contains("20261205_0000${"%02d".format(i)}_000_frame.png"))
        }
    }
}
