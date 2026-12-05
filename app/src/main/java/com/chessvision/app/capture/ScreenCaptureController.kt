package com.chessvision.app.capture

/**
 * State of screen capture via Android MediaProjection.
 */
enum class CaptureState {
    IDLE,
    ACTIVE
}

/**
 * Contract for screen capture management to be implemented in a later milestone.
 */
interface ScreenCaptureController {
    fun state(): CaptureState
}
