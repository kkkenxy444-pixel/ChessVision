package com.chessvision.app.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.chessvision.app.core.BoardRectF
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Mathematically removes our semi-transparent floating arrow overlay from MediaProjection
 * captured bitmaps before running board detection and ONNX tile classification.
 *
 * Under standard Android Porter-Duff `SRC_OVER` compositing:
 * `C_screen = alpha * C_overlay + (1 - alpha) * C_bg`
 * so the clean underlying board color is recovered via:
 * `C_bg = (C_screen - alpha * C_overlay) / (1 - alpha)`.
 *
 * This completely eliminates overlay-to-recognition feedback loops without ever hiding or
 * flickering the visible arrow on screen.
 */
object OverlayArrowUnblender {

    private const val MIN_MASK_ALPHA = 8
    private const val SOLID_VERIFY_ALPHA = 110
    private const val OUT_OF_RANGE_TOLERANCE = 16
    private const val MIN_VALID_RATIO = 0.72f
    private const val DRAW_SETTLE_MS = 35L

    /**
     * Pure-Kotlin pixel unblender operating on packed ARGB arrays for the arrow's local bounding box.
     *
     * Verifies first that the overlay arrow is genuinely present in [screenPixels] (so frames
     * captured before the overlay drew remain untouched), then in-place recovers the underlying
     * RGB channels wherever [maskPixels] has non-zero alpha.
     *
     * Returns true if unblending was applied, false if the arrow did not appear to be present.
     */
    fun unblendRegionPixels(
        screenPixels: IntArray,
        maskPixels: IntArray,
        overlayRed: Int = OverlayVisualStyle.ARROW_RED,
        overlayGreen: Int = OverlayVisualStyle.ARROW_GREEN,
        overlayBlue: Int = OverlayVisualStyle.ARROW_BLUE
    ): Boolean {
        val count = min(screenPixels.size, maskPixels.size)
        if (count == 0) return false

        // Step 1: Verify solid interior pixels actually match SRC_OVER compositing with our arrow color.
        var solidSamples = 0
        var validSamples = 0
        for (i in 0 until count) {
            val maskA = (maskPixels[i] ushr 24) and 0xFF
            if (maskA < SOLID_VERIFY_ALPHA) continue
            solidSamples++

            val alpha = maskA / 255f
            val invAlpha = 1f - alpha
            if (invAlpha <= 0.05f) continue

            val px = screenPixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF

            val recR = (r - alpha * overlayRed) / invAlpha
            val recG = (g - alpha * overlayGreen) / invAlpha
            val recB = (b - alpha * overlayBlue) / invAlpha

            if (recR >= -OUT_OF_RANGE_TOLERANCE && recR <= 255 + OUT_OF_RANGE_TOLERANCE &&
                recG >= -OUT_OF_RANGE_TOLERANCE && recG <= 255 + OUT_OF_RANGE_TOLERANCE &&
                recB >= -OUT_OF_RANGE_TOLERANCE && recB <= 255 + OUT_OF_RANGE_TOLERANCE
            ) {
                validSamples++
            }
        }

        if (solidSamples == 0 || (validSamples.toFloat() / solidSamples.toFloat()) < MIN_VALID_RATIO) {
            return false
        }

        // Step 2: Recover clean underlying RGB for every pixel touched by the arrow mask.
        for (i in 0 until count) {
            val maskA = (maskPixels[i] ushr 24) and 0xFF
            if (maskA < MIN_MASK_ALPHA) continue

            val alpha = maskA / 255f
            val invAlpha = 1f - alpha
            if (invAlpha <= 0.05f) continue

            val px = screenPixels[i]
            val a = (px ushr 24) and 0xFF
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF

            val bgR = ((r - alpha * overlayRed) / invAlpha).roundToInt().coerceIn(0, 255)
            val bgG = ((g - alpha * overlayGreen) / invAlpha).roundToInt().coerceIn(0, 255)
            val bgB = ((b - alpha * overlayBlue) / invAlpha).roundToInt().coerceIn(0, 255)

            screenPixels[i] = (a shl 24) or (bgR shl 16) or (bgG shl 8) or bgB
        }
        return true
    }

    /**
     * In-place removes the active floating overlay arrow from [capturedBitmap] (which must be
     * mutable ARGB_8888) if [drawnArrow] was visible on screen when [frameTimestampMs] was captured.
     */
    fun removeOverlayArrowInPlace(
        capturedBitmap: Bitmap,
        drawnArrow: DrawnArrowSnapshot?,
        frameTimestampMs: Long
    ): Boolean {
        if (drawnArrow == null || !capturedBitmap.isMutable) return false
        if (frameTimestampMs < drawnArrow.drawnAtElapsedMs + DRAW_SETTLE_MS) return false

        val spec = drawnArrow.spec
        val imgW = capturedBitmap.width
        val imgH = capturedBitmap.height
        if (imgW <= 0 || imgH <= 0 || spec.frameWidth <= 0 || spec.frameHeight <= 0) return false

        val scaleX = imgW.toFloat() / spec.frameWidth.toFloat()
        val scaleY = imgH.toFloat() / spec.frameHeight.toFloat()
        val boardRect = BoardRectF(
            left = spec.corners.x0 * scaleX,
            top = spec.corners.y0 * scaleY,
            right = spec.corners.x1 * scaleX,
            bottom = spec.corners.y1 * scaleY
        )

        val vertices = OverlayArrowPolygonBuilder.buildForMove(
            move = spec.move,
            orientation = spec.orientation,
            boardRect = boardRect
        )
        if (vertices.isEmpty()) return false

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (v in vertices) {
            if (v.x < minX) minX = v.x
            if (v.y < minY) minY = v.y
            if (v.x > maxX) maxX = v.x
            if (v.y > maxY) maxY = v.y
        }

        val pad = 3
        val rx0 = max(0, floor(minX).toInt() - pad)
        val ry0 = max(0, floor(minY).toInt() - pad)
        val rx1 = min(imgW, ceil(maxX).toInt() + pad)
        val ry1 = min(imgH, ceil(maxY).toInt() + pad)
        val rw = rx1 - rx0
        val rh = ry1 - ry0
        if (rw <= 0 || rh <= 0) return false

        val maskBitmap = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(maskBitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = OverlayVisualStyle.ARROW_ARGB
            }
            val localPath = OverlayArrowPolygonBuilder.toAndroidPath(
                vertices = vertices,
                offsetX = rx0.toFloat(),
                offsetY = ry0.toFloat()
            )
            canvas.drawPath(localPath, paint)

            val regionSize = rw * rh
            val maskPixels = IntArray(regionSize)
            val screenPixels = IntArray(regionSize)
            maskBitmap.getPixels(maskPixels, 0, rw, 0, 0, rw, rh)
            capturedBitmap.getPixels(screenPixels, 0, rw, rx0, ry0, rw, rh)

            val applied = unblendRegionPixels(screenPixels, maskPixels)
            if (applied) {
                capturedBitmap.setPixels(screenPixels, 0, rw, rx0, ry0, rw, rh)
            }
            return applied
        } finally {
            maskBitmap.recycle()
        }
    }
}
