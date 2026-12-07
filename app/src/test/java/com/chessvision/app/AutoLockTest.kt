package com.chessvision.app

import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.BoardColorFingerprint
import com.chessvision.app.core.BoardLock
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.overlay.BoardLockTracker
import com.chessvision.app.overlay.OverlayAnalysisValidator
import com.chessvision.app.overlay.OverlayValidationOutcome
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.RecognitionDiagnostics
import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionPath
import com.chessvision.app.recognition.RecognitionResult
import com.chessvision.app.recognition.UncertainSquare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoLockTest {

    private fun validRecognition(
        corners: BoardCorners,
        frameWidth: Int = 720,
        frameHeight: Int = 1600,
        fingerprint: BoardColorFingerprint? = BoardColorFingerprint(228f, 108f),
        plausible: Boolean = true
    ): RecognitionResult {
        val fen = FenPosition.SAMPLE_ANALYSIS_POSITION
        return RecognitionResult(
            fen = fen,
            placement = fen.placement,
            squares = fen.squares,
            squareConfidences = FloatArray(64) { 0.96f },
            meanConfidence = 0.96f,
            minConfidence = 0.92f,
            reliable = true,
            plausible = plausible,
            orientation = BoardOrientation.WHITE_BOTTOM,
            needsReview = false,
            validationIssues = emptyList(),
            corners = corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            recognitionPath = RecognitionPath.FULL_PIPELINE,
            boardnessScore = 0.95f,
            colorFingerprint = fingerprint
        )
    }

    private fun fullDiagnostics(frameWidth: Int = 720, frameHeight: Int = 1600): RecognitionDiagnostics {
        return RecognitionDiagnostics(
            path = RecognitionPath.FULL_PIPELINE,
            boardness = 0.95f,
            lockValidationFailed = false,
            frameWidth = frameWidth,
            frameHeight = frameHeight
        )
    }

    @Test
    fun `app settings enables autoLockBoard by default and allows disabling`() {
        val defaults = AppSettings()
        assertTrue(defaults.autoLockBoard)
        assertFalse(defaults.copy(autoLockBoard = false).autoLockBoard)
    }

    @Test
    fun `auto locks after two consecutive valid plausible analyses within 2 percent tolerance`() {
        val tracker = BoardLockTracker()
        val firstCorners = BoardCorners(40, 320, 680, 960) // 640x640 -> 2% = 12.8px
        val secondCorners = BoardCorners(48, 312, 688, 952) // shifted 8px <= 12.8px
        val fp = BoardColorFingerprint(lightLuma = 230f, darkLuma = 110f)

        val t1 = tracker.onTapCompleted(
            currentLock = null,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = OverlayValidationOutcome.Valid(validRecognition(firstCorners, fingerprint = fp)),
            autoLockEnabled = true
        )
        assertFalse(t1.lockChanged)
        assertFalse(t1.autoLockCreated)
        assertNull(t1.nextLock)

        val t2 = tracker.onTapCompleted(
            currentLock = t1.nextLock,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = OverlayValidationOutcome.Valid(validRecognition(secondCorners, fingerprint = fp)),
            autoLockEnabled = true
        )
        assertTrue(t2.lockChanged)
        assertTrue(t2.autoLockCreated)
        assertNotNull(t2.nextLock)
        assertFalse(t2.nextLock!!.isManual)
        assertEquals(fp, t2.nextLock!!.colorFingerprint)
        assertEquals(secondCorners, t2.nextLock!!.toPixelCorners(720, 1600))
    }

    @Test
    fun `does not auto lock when corners drift beyond 2 percent tolerance`() {
        val tracker = BoardLockTracker()
        val firstCorners = BoardCorners(40, 320, 680, 960) // 2% = 12.8px
        val driftedCorners = BoardCorners(40, 342, 680, 982) // shifted 22px > 12.8px
        val stableCorners = BoardCorners(42, 344, 682, 984) // shifted 2px from driftedCorners

        val t1 = tracker.onTapCompleted(
            currentLock = null,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = OverlayValidationOutcome.Valid(validRecognition(firstCorners)),
            autoLockEnabled = true
        )
        assertFalse(t1.lockChanged)

        val t2 = tracker.onTapCompleted(
            currentLock = null,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = OverlayValidationOutcome.Valid(validRecognition(driftedCorners)),
            autoLockEnabled = true
        )
        assertFalse(t2.lockChanged)
        assertNull(t2.nextLock)

        // Third tap matches the second tap within 2% -> now creates auto-lock
        val t3 = tracker.onTapCompleted(
            currentLock = null,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = OverlayValidationOutcome.Valid(validRecognition(stableCorners)),
            autoLockEnabled = true
        )
        assertTrue(t3.lockChanged)
        assertTrue(t3.autoLockCreated)
        assertEquals(stableCorners, t3.nextLock!!.toPixelCorners(720, 1600))
    }

    @Test
    fun `resets auto lock streak when a rejected analysis occurs between two valid ones`() {
        val tracker = BoardLockTracker()
        val corners = BoardCorners(40, 320, 680, 960)

        tracker.onTapCompleted(
            currentLock = null,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = OverlayValidationOutcome.Valid(validRecognition(corners)),
            autoLockEnabled = true
        )

        val rejected = tracker.onTapCompleted(
            currentLock = null,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = OverlayValidationOutcome.Rejected("Akurasi deteksi rendah"),
            autoLockEnabled = true
        )
        assertFalse(rejected.lockChanged)

        val afterReject = tracker.onTapCompleted(
            currentLock = null,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = OverlayValidationOutcome.Valid(validRecognition(corners)),
            autoLockEnabled = true
        )
        assertFalse(afterReject.lockChanged)
        assertNull(afterReject.nextLock)

        val secondConsecutive = tracker.onTapCompleted(
            currentLock = null,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = OverlayValidationOutcome.Valid(validRecognition(corners)),
            autoLockEnabled = true
        )
        assertTrue(secondConsecutive.lockChanged)
        assertTrue(secondConsecutive.autoLockCreated)
    }

    @Test
    fun `does not auto lock when autoLockBoard setting is disabled`() {
        val tracker = BoardLockTracker()
        val corners = BoardCorners(40, 320, 680, 960)

        repeat(3) {
            val transition = tracker.onTapCompleted(
                currentLock = null,
                frameWidth = 720,
                frameHeight = 1600,
                diagnostics = fullDiagnostics(),
                outcome = OverlayValidationOutcome.Valid(validRecognition(corners)),
                autoLockEnabled = false
            )
            assertFalse(transition.lockChanged)
            assertFalse(transition.autoLockCreated)
            assertNull(transition.nextLock)
        }
    }

    @Test
    fun `preserves existing manual lock without overwriting when screen is rotated`() {
        val tracker = BoardLockTracker()
        val portraitManualLock = BoardLock.fromPixelCorners(
            corners = BoardCorners(40, 320, 680, 960),
            frameWidth = 720,
            frameHeight = 1600,
            isManual = true
        )!!
        val landscapeCorners = BoardCorners(440, 40, 1080, 680)

        repeat(2) {
            val transition = tracker.onTapCompleted(
                currentLock = portraitManualLock,
                frameWidth = 1600,
                frameHeight = 720,
                diagnostics = fullDiagnostics(frameWidth = 1600, frameHeight = 720),
                outcome = OverlayValidationOutcome.Valid(
                    validRecognition(landscapeCorners, frameWidth = 1600, frameHeight = 720)
                ),
                autoLockEnabled = true
            )
            assertFalse(transition.lockChanged)
            assertEquals(portraitManualLock, transition.nextLock)
        }
    }

    @Test
    fun `replaces stale rotated auto lock after two consecutive valid analyses in new orientation`() {
        val tracker = BoardLockTracker()
        val portraitAutoLock = BoardLock.fromPixelCorners(
            corners = BoardCorners(40, 320, 680, 960),
            frameWidth = 720,
            frameHeight = 1600,
            isManual = false
        )!!
        val landscapeCorners = BoardCorners(440, 40, 1080, 680)

        val t1 = tracker.onTapCompleted(
            currentLock = portraitAutoLock,
            frameWidth = 1600,
            frameHeight = 720,
            diagnostics = fullDiagnostics(frameWidth = 1600, frameHeight = 720),
            outcome = OverlayValidationOutcome.Valid(
                validRecognition(landscapeCorners, frameWidth = 1600, frameHeight = 720)
            ),
            autoLockEnabled = true
        )
        assertFalse(t1.lockChanged)

        val t2 = tracker.onTapCompleted(
            currentLock = portraitAutoLock,
            frameWidth = 1600,
            frameHeight = 720,
            diagnostics = fullDiagnostics(frameWidth = 1600, frameHeight = 720),
            outcome = OverlayValidationOutcome.Valid(
                validRecognition(landscapeCorners, frameWidth = 1600, frameHeight = 720)
            ),
            autoLockEnabled = true
        )
        assertTrue(t2.lockChanged)
        assertTrue(t2.autoLockCreated)
        assertNotNull(t2.nextLock)
        assertFalse(t2.nextLock!!.isManual)
        assertTrue(t2.nextLock!!.matchesFrameSize(1600, 720))
        assertEquals(landscapeCorners, t2.nextLock!!.toPixelCorners(1600, 720))
    }

    @Test
    fun `auto lock counts tolerant-gate accepted analyses as successes and reports willCreateAutoLock`() {
        val tracker = BoardLockTracker()
        val corners = BoardCorners(40, 320, 680, 960)
        val confs = FloatArray(64) { i -> if (i == 63) 0.52f else 0.96f }
        val tolerantRec = validRecognition(corners).copy(
            squareConfidences = confs,
            meanConfidence = confs.average().toFloat(),
            minConfidence = 0.52f,
            reliable = false,
            needsReview = true,
            validationIssues = listOf(RecognitionIssue.LOW_CONFIDENCE),
            uncertainSquares = listOf(UncertainSquare("h8", 0.52f))
        )
        val outcome1 = OverlayAnalysisValidator.validate(tolerantRec)
        assertTrue(outcome1 is OverlayValidationOutcome.Valid)
        assertTrue((outcome1 as OverlayValidationOutcome.Valid).acceptedWithUncertainSquares)

        assertFalse(tracker.willCreateAutoLock(null, outcome1.recognition, autoLockEnabled = true))
        val t1 = tracker.onTapCompleted(
            currentLock = null,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = outcome1,
            autoLockEnabled = true
        )
        assertFalse(t1.lockChanged)

        // Second consecutive tolerant-accepted analysis triggers willCreateAutoLock and creates auto-lock
        val outcome2 = OverlayAnalysisValidator.validate(tolerantRec) as OverlayValidationOutcome.Valid
        assertTrue(tracker.willCreateAutoLock(null, outcome2.recognition, autoLockEnabled = true))
        val t2 = tracker.onTapCompleted(
            currentLock = null,
            frameWidth = 720,
            frameHeight = 1600,
            diagnostics = fullDiagnostics(),
            outcome = outcome2,
            autoLockEnabled = true
        )
        assertTrue(t2.lockChanged)
        assertTrue(t2.autoLockCreated)
        assertNotNull(t2.nextLock)
        assertFalse(t2.nextLock!!.isManual)
    }
}
