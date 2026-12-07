package com.chessvision.app

import com.chessvision.app.overlay.BackKeyDismissGuard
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
        val rotated90 = DisplaySnapshot(width = 1600, height = 720, rotation = 1)
        val rotated180 = DisplaySnapshot(width = 720, height = 1600, rotation = 2)
        val resizedHeight = DisplaySnapshot(width = 720, height = 1480, rotation = 0)
        val resizedWidth = DisplaySnapshot(width = 680, height = 1600, rotation = 0)

        // Non-default displays (e.g. MediaProjection VirtualDisplay) -> always ignored
        assertFalse(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = 1,
                previous = portrait,
                current = rotated90
            )
        )
        assertFalse(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = 7,
                previous = portrait,
                current = resizedHeight
            )
        )

        // Null previous snapshot -> ignored
        assertFalse(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = OverlayDismissPolicy.DEFAULT_DISPLAY_ID,
                previous = null,
                current = portrait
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

        // Rotation changed (90° and 180° same-dimensions flip) -> dismiss / reclamp
        assertTrue(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = OverlayDismissPolicy.DEFAULT_DISPLAY_ID,
                previous = portrait,
                current = rotated90
            )
        )
        assertTrue(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = OverlayDismissPolicy.DEFAULT_DISPLAY_ID,
                previous = portrait,
                current = rotated180
            )
        )

        // Size changed (width or height) -> dismiss / reclamp
        assertTrue(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = OverlayDismissPolicy.DEFAULT_DISPLAY_ID,
                previous = portrait,
                current = resizedHeight
            )
        )
        assertTrue(
            OverlayDismissPolicy.shouldHandleDisplayChanged(
                displayId = OverlayDismissPolicy.DEFAULT_DISPLAY_ID,
                previous = portrait,
                current = resizedWidth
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

        assertFalse(OverlayDismissPolicy.shouldDismissOnConfigChanged(null, base))
        assertFalse(OverlayDismissPolicy.shouldDismissOnConfigChanged(base, base.copy()))
        assertTrue(OverlayDismissPolicy.shouldDismissOnConfigChanged(base, base.copy(orientation = 2)))
        assertTrue(OverlayDismissPolicy.shouldDismissOnConfigChanged(base, base.copy(screenWidthDp = 780)))
        assertTrue(OverlayDismissPolicy.shouldDismissOnConfigChanged(base, base.copy(screenHeightDp = 360)))
        assertTrue(OverlayDismissPolicy.shouldDismissOnConfigChanged(base, base.copy(densityDpi = 400)))
    }

    @Test
    fun `back key guard ignores events within 500ms grace window and requires paired ACTION_DOWN`() {
        val guard = BackKeyDismissGuard(graceWindowMs = 500L)
        val t0 = 10_000L
        guard.onAttached(t0)

        // DOWN + UP completely inside 500 ms grace window -> ignored
        guard.onBackDown(t0 + 50L)
        assertFalse(guard.onBackUp(t0 + 120L))

        // DOWN inside 500 ms window, UP after 500 ms -> still ignored (DOWN was rejected)
        guard.onBackDown(t0 + 420L)
        assertFalse(guard.onBackUp(t0 + 620L))

        // Stray UP after 500 ms with no prior DOWN -> ignored
        assertFalse(guard.onBackUp(t0 + 700L))

        // Repeat DOWN (repeatCount > 0) after 500 ms without initial DOWN -> ignored
        guard.onBackDown(t0 + 750L, repeatCount = 1)
        assertFalse(guard.onBackUp(t0 + 800L))

        // Canceled UP after valid DOWN -> ignored and clears state
        guard.onBackDown(t0 + 900L, repeatCount = 0)
        assertFalse(guard.onBackUp(t0 + 950L, isCanceled = true))
        assertFalse(guard.onBackUp(t0 + 960L, isCanceled = false))

        // Valid DOWN + UP after 500 ms -> dismisses once, then resets flag
        guard.onBackDown(t0 + 1_000L, repeatCount = 0)
        assertTrue(guard.onBackUp(t0 + 1_080L, isCanceled = false))
        assertFalse(guard.onBackUp(t0 + 1_100L, isCanceled = false))

        // Re-attach restarts 500 ms grace window and clears stale DOWN
        guard.onBackDown(t0 + 1_200L)
        guard.onAttached(t0 + 1_250L)
        assertFalse(guard.onBackUp(t0 + 1_800L))
        guard.onBackDown(t0 + 1_749L)
        assertFalse(guard.onBackUp(t0 + 1_800L))
        guard.onBackDown(t0 + 1_750L)
        assertTrue(guard.onBackUp(t0 + 1_760L))
    }
}
