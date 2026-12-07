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
 * Normalized rectangular region (`0..1` relative to the board width/height) identifying an
 * external overlay (such as a spectator eye badge) to be painted with square background luma
 * prior to tile extraction.
 */
data class BoardIgnoreRegion(
    val leftFrac: Float,
    val topFrac: Float,
    val rightFrac: Float,
    val bottomFrac: Float
) {
    val widthFrac: Float
        get() = rightFrac - leftFrac

    val heightFrac: Float
        get() = bottomFrac - topFrac

    fun isValid(): Boolean {
        return leftFrac.isFinite() &&
            topFrac.isFinite() &&
            rightFrac.isFinite() &&
            bottomFrac.isFinite() &&
            leftFrac in 0f..1f &&
            topFrac in 0f..1f &&
            rightFrac in 0f..1f &&
            bottomFrac in 0f..1f &&
            rightFrac > leftFrac &&
            bottomFrac > topFrac
    }

    fun serialize(): String = "$leftFrac,$topFrac,$rightFrac,$bottomFrac"

    companion object {
        const val MAX_IGNORE_REGIONS = 3

        fun deserialize(raw: String?): BoardIgnoreRegion? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(',')
            if (parts.size != 4) return null
            val left = parts[0].toFloatOrNull() ?: return null
            val top = parts[1].toFloatOrNull() ?: return null
            val right = parts[2].toFloatOrNull() ?: return null
            val bottom = parts[3].toFloatOrNull() ?: return null
            return BoardIgnoreRegion(left, top, right, bottom).takeIf { it.isValid() }
        }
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
    val colorFingerprint: BoardColorFingerprint? = null,
    val ignoreRegions: List<BoardIgnoreRegion> = emptyList()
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
        if (ignoreRegions.size > BoardIgnoreRegion.MAX_IGNORE_REGIONS) return false
        if (ignoreRegions.any { !it.isValid() }) return false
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
        val validRegions = ignoreRegions
            .filter { it.isValid() }
            .take(BoardIgnoreRegion.MAX_IGNORE_REGIONS)
        val base = listOf(
            if (validRegions.isEmpty()) SERIALIZATION_VERSION_V1 else SERIALIZATION_VERSION_V2,
            leftFrac.toString(),
            topFrac.toString(),
            rightFrac.toString(),
            bottomFrac.toString(),
            frameWidth.toString(),
            frameHeight.toString(),
            isManual.toString(),
            lightStr,
            darkStr
        )
        return if (validRegions.isEmpty()) {
            base.joinToString(FIELD_DELIMITER)
        } else {
            val regionsField = validRegions.joinToString(REGION_DELIMITER) { it.serialize() }
            (base + regionsField).joinToString(FIELD_DELIMITER)
        }
    }

    companion object {
        private const val SERIALIZATION_VERSION_V1 = "v1"
        private const val SERIALIZATION_VERSION_V2 = "v2"
        private const val FIELD_DELIMITER = "|"
        private const val REGION_DELIMITER = ";"
        private const val FIELD_COUNT_V1 = 10
        private const val FIELD_COUNT_V2 = 11

        /**
         * Creates a [BoardLock] from pixel [corners] in a frame of size [frameWidth] x [frameHeight].
         */
        fun fromPixelCorners(
            corners: BoardCorners,
            frameWidth: Int,
            frameHeight: Int,
            isManual: Boolean,
            colorFingerprint: BoardColorFingerprint? = null,
            ignoreRegions: List<BoardIgnoreRegion> = emptyList()
        ): BoardLock? {
            if (frameWidth <= 0 || frameHeight <= 0) return null
            if (corners.width <= 0 || corners.height <= 0) return null

            val left = (corners.x0.toFloat() / frameWidth.toFloat()).coerceIn(0f, 1f)
            val top = (corners.y0.toFloat() / frameHeight.toFloat()).coerceIn(0f, 1f)
            val right = (corners.x1.toFloat() / frameWidth.toFloat()).coerceIn(0f, 1f)
            val bottom = (corners.y1.toFloat() / frameHeight.toFloat()).coerceIn(0f, 1f)
            if (right <= left || bottom <= top) return null

            val validFingerprint = colorFingerprint?.takeIf { it.isValid() }
            val validRegions = ignoreRegions
                .filter { it.isValid() }
                .take(BoardIgnoreRegion.MAX_IGNORE_REGIONS)
            val lock = BoardLock(
                leftFrac = left,
                topFrac = top,
                rightFrac = right,
                bottomFrac = bottom,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                isManual = isManual,
                colorFingerprint = validFingerprint,
                ignoreRegions = validRegions
            )
            return lock.takeIf { it.isValid() }
        }

        /**
         * Decodes a persisted string produced by [serialize]. Supports both `v1` (without ignore
         * regions) and `v2` (with ignore regions). Returns `null` on blank, corrupt, unsupported,
         * or out-of-range data.
         */
        fun deserialize(raw: String?): BoardLock? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(FIELD_DELIMITER)
            val version = parts.firstOrNull() ?: return null
            val hasRegionsField = when {
                version == SERIALIZATION_VERSION_V1 && parts.size == FIELD_COUNT_V1 -> false
                version == SERIALIZATION_VERSION_V2 && parts.size == FIELD_COUNT_V2 -> true
                else -> return null
            }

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

            val regions = if (hasRegionsField && parts[10].isNotEmpty()) {
                val regionTokens = parts[10].split(REGION_DELIMITER)
                if (regionTokens.size > BoardIgnoreRegion.MAX_IGNORE_REGIONS) return null
                val parsed = ArrayList<BoardIgnoreRegion>(regionTokens.size)
                for (token in regionTokens) {
                    val region = BoardIgnoreRegion.deserialize(token) ?: return null
                    parsed.add(region)
                }
                parsed
            } else {
                emptyList()
            }

            val lock = BoardLock(
                leftFrac = left,
                topFrac = top,
                rightFrac = right,
                bottomFrac = bottom,
                frameWidth = width,
                frameHeight = height,
                isManual = isManual,
                colorFingerprint = fingerprint,
                ignoreRegions = regions
            )
            return lock.takeIf { it.isValid() }
        }
    }
}

fun BoardLock?.lockMode(): BoardLockMode = this?.mode ?: BoardLockMode.NONE
