package com.chessvision.app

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
}
