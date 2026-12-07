package com.chessvision.app.overlay

/**
 * Pure dismissal reasons, logging tags, and debug-toast rules for overlay menus and
 * the manual board calibration window.
 */
object OverlayDismissPolicy {

    const val LOG_TAG = "ChessVisionOverlay"

    const val REASON_SAVE = "save"
    const val REASON_CANCEL_BUTTON = "cancel_button"
    const val REASON_BACK_KEY = "back_key"
    const val REASON_BUBBLE_TAP = "bubble_tap"
    const val REASON_ANALYSIS_START = "analysis_start"
    const val REASON_CONFIG_CHANGED = "config_changed"
    const val REASON_STOP = "stop"
    const val REASON_DESTROY = "destroy"
    const val REASON_DRAG_START = "drag_start"
    const val REASON_MENU_TOGGLE = "menu_toggle"
    const val REASON_MENU_BACKDROP = "menu_backdrop"
    const val REASON_FLIP_ORIENTATION = "flip_orientation"
    const val REASON_SELECT_TURN = "select_turn"
    const val REASON_CALIBRATE_OPEN = "calibrate_open"
    const val REASON_CLEAR_LOCK = "clear_lock"
    const val REASON_CLEAR_ARROWS = "clear_arrows"
    const val REASON_CLOSE_OVERLAY = "close_overlay"

    fun displayChangedReason(displayId: Int): String = "display_changed(id=$displayId)"

    /**
     * When debug frame saving is enabled, show a diagnostic toast whenever calibration closes
     * for any reason other than the explicit Simpan or Batal buttons.
     */
    fun shouldShowCalibrationDismissDebugToast(
        reason: String,
        saveDebugFrames: Boolean
    ): Boolean {
        if (!saveDebugFrames) return false
        return reason != REASON_SAVE && reason != REASON_CANCEL_BUTTON
    }

    fun formatCalibrationDismissDebugToast(reason: String): String =
        "Kalibrasi ditutup: $reason"
}
