package com.chessvision.app.overlay

/**
 * Abstraction over overlay window views that must become invisible (keeping layout bounds)
 * while capturing a clean frame and be restored unconditionally afterward.
 */
interface OverlayVisibilityTarget {
    var isBubbleVisible: Boolean
    var isQuickMenuVisible: Boolean
    var isMenuBackdropVisible: Boolean
    var isArrowsVisible: Boolean
}

/**
 * Coordinates hiding all overlay views prior to screen capture and guaranteeing restoration
 * in `finally` regardless of capture/recognition outcome.
 */
object OverlayCaptureVisibilityHelper {

    inline fun <T> withOverlaysHiddenForCapture(
        target: OverlayVisibilityTarget,
        restoreArrows: Boolean = false,
        block: () -> T
    ): T {
        target.isArrowsVisible = false
        target.isBubbleVisible = false
        target.isQuickMenuVisible = false
        target.isMenuBackdropVisible = false
        return try {
            block()
        } finally {
            target.isBubbleVisible = true
            target.isQuickMenuVisible = true
            target.isMenuBackdropVisible = true
            if (restoreArrows) {
                target.isArrowsVisible = true
            }
        }
    }
}
