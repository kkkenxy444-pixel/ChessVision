package com.chessvision.app.core

import com.chessvision.app.recognition.BoardCorners
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Active board lock state for diagnostics and overlay UI indicators.
 */
enum class BoardLockMode(val label: String) {
    NONE("none"),
    AUTO("auto"),
    MANUAL("manual")
}

/**
 * Average grayscale luma (`0..255`) of light vs dark checkerboard squares inside the locked board.
 * Used as a lightweight visual fingerprint to verify the board is still present at the locked area.
 */
data class BoardColorFingerprint(
    val lightLuma: Float,
    val darkLuma: Float
) {
    val contrast: Float
        get() = lightLuma - darkLuma

    fun isValid(): Boolean {
        return lightLuma.isFinite() &&
            darkLuma.isFinite() &&
            lightLuma in 0f..255f &&
            darkLuma in 0f..255f
    }

    fun matches(
        other: BoardColorFingerprint,
        maxLumaDrift: Float = DEFAULT_MAX_LUMA_DRIFT
    ): Boolean {
        if (!isValid() || !other.isValid() || maxLumaDrift < 0f) return false
        return abs(lightLuma - other.lightLuma) <= maxLumaDrift &&
            abs(darkLuma - other.darkLuma) <= maxLumaDrift &&
            abs(contrast - other.contrast) <= maxLumaDrift
    }

    companion object {
        const val DEFAULT_MAX_LUMA_DRIFT = 35f
    }
}

/**
 * Persisted chessboard region lock stored as fractional coordinates (`0..1`) relative to the
 * captured frame dimensions, together with the reference frame size, manual/auto flag, and
 * optional light/dark square luma fingerprint.
 *
 * A lock only applies when the current frame dimensions match [frameWidth] x [frameHeight]
 * (so screen rotation or capture resize automatically invalidates it for that frame).
 */
data class BoardLock(
    val leftFrac: Float,
    val topFrac: Float,
    val rightFrac: Float,
    val bottomFrac: Float,
    val frameWidth: Int,
    val frameHeight: Int,
    val isManual: Boolean,
    val colorFingerprint: BoardColorFingerprint? = null
) {
    val mode: BoardLockMode
        get() = if (isManual) BoardLockMode.MANUAL else BoardLockMode.AUTO

    val widthFrac: Float
        get() = rightFrac - leftFrac

    val heightFrac: Float
        get() = bottomFrac - topFrac

    fun isValid(): Boolean {
        if (frameWidth <= 0 || frameHeight <= 0) return false
        if (!leftFrac.isFinite() || !topFrac.isFinite() ||
            !rightFrac.isFinite() || !bottomFrac.isFinite()
        ) {
            return false
        }
        if (leftFrac !in 0f..1f || topFrac !in 0f..1f ||
            rightFrac !in 0f..1f || bottomFrac !in 0f..1f
        ) {
            return false
        }
        if (rightFrac <= leftFrac || bottomFrac <= topFrac) return false
        if (colorFingerprint != null && !colorFingerprint.isValid()) return false
        return true
    }

    /**
     * Returns true iff [width] x [height] exactly matches the frame dimensions recorded when
     * this lock was created (invalidates lock on screen rotation or resolution change).
     */
    fun matchesFrameSize(width: Int, height: Int): Boolean {
        return width > 0 && height > 0 && width == frameWidth && height == frameHeight
    }

    /**
     * Converts fractional bounds back into pixel [BoardCorners] for the given frame size.
     * Returns `null` if this lock is invalid or if the frame dimensions changed (e.g. rotation).
     */
    fun toPixelCorners(currentFrameWidth: Int, currentFrameHeight: Int): BoardCorners? {
        if (!isValid() || !matchesFrameSize(currentFrameWidth, currentFrameHeight)) {
            return null
        }
        val x0 = (leftFrac * currentFrameWidth).roundToInt().coerceIn(0, currentFrameWidth)
        val y0 = (topFrac * currentFrameHeight).roundToInt().coerceIn(0, currentFrameHeight)
        val x1 = (rightFrac * currentFrameWidth).roundToInt().coerceIn(0, currentFrameWidth)
        val y1 = (bottomFrac * currentFrameHeight).roundToInt().coerceIn(0, currentFrameHeight)
        if (x1 <= x0 || y1 <= y0) return null
        return BoardCorners(x0 = x0, y0 = y0, x1 = x1, y1 = y1)
    }

    /**
     * Encodes this lock into a locale-independent versioned string suitable for [android.content.SharedPreferences].
     */
    fun serialize(): String {
        val lightStr = colorFingerprint?.lightLuma?.toString().orEmpty()
        val darkStr = colorFingerprint?.darkLuma?.toString().orEmpty()
        return listOf(
            SERIALIZATION_VERSION,
            leftFrac.toString(),
            topFrac.toString(),
            rightFrac.toString(),
            bottomFrac.toString(),
            frameWidth.toString(),
            frameHeight.toString(),
            isManual.toString(),
            lightStr,
            darkStr
        ).joinToString(FIELD_DELIMITER)
    }

    companion object {
        private const val SERIALIZATION_VERSION = "v1"
        private const val FIELD_DELIMITER = "|"
        private const val FIELD_COUNT = 10

        /**
         * Creates a [BoardLock] from pixel [corners] in a frame of size [frameWidth] x [frameHeight].
         */
        fun fromPixelCorners(
            corners: BoardCorners,
            frameWidth: Int,
            frameHeight: Int,
            isManual: Boolean,
            colorFingerprint: BoardColorFingerprint? = null
        ): BoardLock? {
            if (frameWidth <= 0 || frameHeight <= 0) return null
            if (corners.width <= 0 || corners.height <= 0) return null

            val left = (corners.x0.toFloat() / frameWidth.toFloat()).coerceIn(0f, 1f)
            val top = (corners.y0.toFloat() / frameHeight.toFloat()).coerceIn(0f, 1f)
            val right = (corners.x1.toFloat() / frameWidth.toFloat()).coerceIn(0f, 1f)
            val bottom = (corners.y1.toFloat() / frameHeight.toFloat()).coerceIn(0f, 1f)
            if (right <= left || bottom <= top) return null

            val validFingerprint = colorFingerprint?.takeIf { it.isValid() }
            val lock = BoardLock(
                leftFrac = left,
                topFrac = top,
                rightFrac = right,
                bottomFrac = bottom,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                isManual = isManual,
                colorFingerprint = validFingerprint
            )
            return lock.takeIf { it.isValid() }
        }

        /**
         * Decodes a persisted string produced by [serialize]. Returns `null` on blank, corrupt,
         * unsupported, or out-of-range data.
         */
        fun deserialize(raw: String?): BoardLock? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(FIELD_DELIMITER)
            if (parts.size != FIELD_COUNT || parts[0] != SERIALIZATION_VERSION) return null

            val left = parts[1].toFloatOrNull() ?: return null
            val top = parts[2].toFloatOrNull() ?: return null
            val right = parts[3].toFloatOrNull() ?: return null
            val bottom = parts[4].toFloatOrNull() ?: return null
            val width = parts[5].toIntOrNull() ?: return null
            val height = parts[6].toIntOrNull() ?: return null
            val isManual = when (parts[7]) {
                "true" -> true
                "false" -> false
                else -> return null
            }

            val lightStr = parts[8]
            val darkStr = parts[9]
            val fingerprint = when {
                lightStr.isEmpty() && darkStr.isEmpty() -> null
                lightStr.isNotEmpty() && darkStr.isNotEmpty() -> {
                    val light = lightStr.toFloatOrNull() ?: return null
                    val dark = darkStr.toFloatOrNull() ?: return null
                    val fp = BoardColorFingerprint(lightLuma = light, darkLuma = dark)
                    if (!fp.isValid()) return null
                    fp
                }
                else -> return null
            }

            val lock = BoardLock(
                leftFrac = left,
                topFrac = top,
                rightFrac = right,
                bottomFrac = bottom,
                frameWidth = width,
                frameHeight = height,
                isManual = isManual,
                colorFingerprint = fingerprint
            )
            return lock.takeIf { it.isValid() }
        }
    }
}

fun BoardLock?.lockMode(): BoardLockMode = this?.mode ?: BoardLockMode.NONE
