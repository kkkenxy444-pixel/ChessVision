package com.chessvision.app.overlay

/**
 * Snapshot of physical display geometry and rotation for filtering spurious `onDisplayChanged` callbacks.
 */
data class DisplaySnapshot(
    val width: Int,
    val height: Int,
    val rotation: Int
)

/**
 * Snapshot of layout-affecting configuration properties for filtering spurious `onConfigurationChanged` callbacks.
 */
data class ConfigSnapshot(
    val orientation: Int,
    val screenWidthDp: Int,
    val screenHeightDp: Int,
    val densityDpi: Int
)

/**
 * Pure dismissal policy, reasons, logging tags, and debug-toast rules for overlay menus and
 * the manual board calibration window.
 */
object OverlayDismissPolicy {

    const val LOG_TAG = "ChessVisionOverlay"
    const val DEFAULT_DISPLAY_ID = 0 // Matches android.view.Display.DEFAULT_DISPLAY
    const val BACK_KEY_GRACE_WINDOW_MS = 500L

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

    /**
     * Returns true only when [displayId] is the default physical display AND either its pixel
     * dimensions or rotation actually changed compared to [previous]. Virtual displays (such as
     * MediaProjection) and refresh-rate / brightness updates return false.
     */
    fun shouldHandleDisplayChanged(
        displayId: Int,
        previous: DisplaySnapshot?,
        current: DisplaySnapshot
    ): Boolean {
        if (displayId != DEFAULT_DISPLAY_ID) return false
        if (previous == null) return false
        return previous.width != current.width ||
            previous.height != current.height ||
            previous.rotation != current.rotation
    }

    /**
     * Returns true only when layout-affecting configuration properties (orientation, screen dp size,
     * or densityDpi) actually changed compared to [previous].
     */
    fun shouldDismissOnConfigChanged(
        previous: ConfigSnapshot?,
        current: ConfigSnapshot
    ): Boolean {
        if (previous == null) return false
        return previous.orientation != current.orientation ||
            previous.screenWidthDp != current.screenWidthDp ||
            previous.screenHeightDp != current.screenHeightDp ||
            previous.densityDpi != current.densityDpi
    }

    /**
     * Ignores Back key presses arriving during the first [graceWindowMs] (500 ms) after the
     * calibration window is attached so lingering input cannot immediately dismiss it.
     */
    fun shouldRecordBackKeyDown(
        attachedAtMs: Long,
        nowMs: Long,
        graceWindowMs: Long = BACK_KEY_GRACE_WINDOW_MS
    ): Boolean {
        return nowMs - attachedAtMs >= graceWindowMs
    }

    /**
     * Processes a Back `ACTION_UP` only when preceded by an `ACTION_DOWN` received on this window
     * after the initial [graceWindowMs] (500 ms) grace window and not canceled.
     */
    fun shouldDismissOnBackKeyUp(
        attachedAtMs: Long,
        nowMs: Long,
        sawBackDownOnWindow: Boolean,
        isCanceled: Boolean = false,
        graceWindowMs: Long = BACK_KEY_GRACE_WINDOW_MS
    ): Boolean {
        if (isCanceled || !sawBackDownOnWindow) return false
        return nowMs - attachedAtMs >= graceWindowMs
    }
}

/**
 * Pure stateful Back-key guard for [BoardCalibrationOverlayView]: ignores all Back events within
 * the initial [graceWindowMs] after attach and only accepts `ACTION_UP` paired with a valid
 * `ACTION_DOWN` received on the same window.
 */
class BackKeyDismissGuard(
    private val graceWindowMs: Long = OverlayDismissPolicy.BACK_KEY_GRACE_WINDOW_MS
) {
    private var attachedAtMs: Long = 0L
    private var sawBackDownOnWindow: Boolean = false

    fun onAttached(nowMs: Long) {
        attachedAtMs = nowMs
        sawBackDownOnWindow = false
    }

    fun onBackDown(nowMs: Long, repeatCount: Int = 0) {
        if (repeatCount == 0 &&
            OverlayDismissPolicy.shouldRecordBackKeyDown(attachedAtMs, nowMs, graceWindowMs)
        ) {
            sawBackDownOnWindow = true
        }
    }

    fun onBackUp(nowMs: Long, isCanceled: Boolean = false): Boolean {
        val shouldDismiss = OverlayDismissPolicy.shouldDismissOnBackKeyUp(
            attachedAtMs = attachedAtMs,
            nowMs = nowMs,
            sawBackDownOnWindow = sawBackDownOnWindow,
            isCanceled = isCanceled,
            graceWindowMs = graceWindowMs
        )
        sawBackDownOnWindow = false
        return shouldDismiss
    }
}
