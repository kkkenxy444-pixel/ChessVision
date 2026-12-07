package com.chessvision.app

import com.chessvision.app.overlay.ConfigSnapshot
import com.chessvision.app.overlay.DisplaySnapshot
import com.chessvision.app.overlay.OverlayDismissPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayDismissPolicyTest {

    @Test
    fun `debug toast triggers only when saveDebugFrames is on and dismissal is not Save or Cancel`() {
        assertFalse(
            OverlayDismissPolicy.shouldShowCalibrationDismissDebugToast(
                reason = OverlayDismissPolicy.REASON_SAVE,
                saveDebugFrames = true
            )
        )
        assertFalse(
            OverlayDismissPolicy.shouldShowCalibrationDismissDebugToast(
                reason = OverlayDismissPolicy.REASON_CANCEL_BUTTON,
                saveDebugFrames = true
            )
        )
        assertFalse(
            OverlayDismissPolicy.shouldShowCalibrationDismissDebugToast(
                reason = OverlayDismissPolicy.displayChangedReason(2),
                saveDebugFrames = false
            )
        )

        val reason = OverlayDismissPolicy.displayChangedReason(2)
        assertTrue(
            OverlayDismissPolicy.shouldShowCalibrationDismissDebugToast(
                reason = reason,
                saveDebugFrames = true
            )
        )
        assertTrue(
            OverlayDismissPolicy.shouldShowCalibrationDismissDebugToast(
                reason = OverlayDismissPolicy.REASON_BACK_KEY,
                saveDebugFrames = true
            )
        )
        assertTrue(
            OverlayDismissPolicy.shouldShowCalibrationDismissDebugToast(
                reason = OverlayDismissPolicy.REASON_CONFIG_CHANGED,
                saveDebugFrames = true
            )
        )
        assertEquals(
            "Kalibrasi ditutup: display_changed(id=2)",
            OverlayDismissPolicy.formatCalibrationDismissDebugToast(reason)
        )
    }

    @Test
    fun `display change filter ignores non-default displays and refresh-rate-only updates`() {
        val portrait = DisplaySnapshot(width = 720, height = 1600, rotation = 0)
        val rotated = DisplaySnapshot(width = 1600, height = 720, rotation = 1)
        val resized = DisplaySnapshot(width = 720, height = 1480, rotation = 0)

        // Non-default display (e.g., MediaProjection VirtualDisplay) -> always ignored
        assertFalse(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = 2,
                previous = portrait,
                current = rotated
            )
        )
        // Default display with identical size and rotation (refresh rate / brightness change) -> ignored
        assertFalse(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = OverlayDismissPolicy.DEFAULT_DISPLAY_ID,
                previous = portrait,
                current = portrait.copy()
            )
        )
        // Default display rotation changed -> handle
        assertTrue(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = OverlayDismissPolicy.DEFAULT_DISPLAY_ID,
                previous = portrait,
                current = rotated
            )
        )
        // Default display size changed -> handle
        assertTrue(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = OverlayDismissPolicy.DEFAULT_DISPLAY_ID,
                previous = portrait,
                current = resized
            )
        )
    }

    @Test
    fun `config change filter ignores identical layout config and triggers on orientation, size, or density change`() {
        val base = ConfigSnapshot(
            orientation = 1,
            screenWidthDp = 360,
            screenHeightDp = 780,
            densityDpi = 320
        )

        assertFalse(OverlayDismissPolicy.shouldDismissOnConfigChanged(base, base.copy()))
        assertTrue(OverlayDismissPolicy.shouldDismissOnConfigChanged(base, base.copy(orientation = 2)))
        assertTrue(OverlayDismissPolicy.shouldDismissOnConfigChanged(base, base.copy(screenWidthDp = 780)))
        assertTrue(OverlayDismissPolicy.shouldDismissOnConfigChanged(base, base.copy(screenHeightDp = 360)))
        assertTrue(OverlayDismissPolicy.shouldDismissOnConfigChanged(base, base.copy(densityDpi = 400)))
    }

    @Test
    fun `back key guard ignores events within 500ms grace window and requires prior ACTION_DOWN`() {
        val attachedAt = 10_000L

        // Within first 500 ms -> ignore both DOWN and UP
        assertFalse(OverlayDismissPolicy.shouldRecordBackKeyDown(attachedAt, attachedAt + 100L))
        assertFalse(OverlayDismissPolicy.shouldRecordBackKeyDown(attachedAt, attachedAt + 499L))
        assertFalse(
            OverlayDismissPolicy.shouldDismissOnBackKeyUp(
                attachedAtMs = attachedAt,
                nowMs = attachedAt + 499L,
                sawBackDownOnWindow = true
            )
        )

        // Stray ACTION_UP after 500 ms without prior ACTION_DOWN on this window -> ignore
        assertFalse(
            OverlayDismissPolicy.shouldDismissOnBackKeyUp(
                attachedAtMs = attachedAt,
                nowMs = attachedAt + 800L,
                sawBackDownOnWindow = false
            )
        )

        // Canceled ACTION_UP -> ignore
        assertFalse(
            OverlayDismissPolicy.shouldDismissOnBackKeyUp(
                attachedAtMs = attachedAt,
                nowMs = attachedAt + 800L,
                sawBackDownOnWindow = true,
                isCanceled = true
            )
        )

        // Valid DOWN + UP after 500 ms -> dismiss
        assertTrue(OverlayDismissPolicy.shouldRecordBackKeyDown(attachedAt, attachedAt + 500L))
        assertTrue(
            OverlayDismissPolicy.shouldDismissOnBackKeyUp(
                attachedAtMs = attachedAt,
                nowMs = attachedAt + 550L,
                sawBackDownOnWindow = true
            )
        )
    }
}
