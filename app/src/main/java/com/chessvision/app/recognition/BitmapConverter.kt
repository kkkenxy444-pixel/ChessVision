package com.chessvision.app.recognition

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Converts Android [Bitmap] instances (e.g., from MediaProjection frames) directly in memory
 * into [GrayImage] buffers without writing temporary files to disk.
 */
object BitmapConverter {

    const val MAX_DETECT_DIM = 1600

    fun toGrayImage(bitmap: Bitmap, maxDim: Int = MAX_DETECT_DIM): GrayImage {
        val w = bitmap.width
        val h = bitmap.height
        require(w > 0 && h > 0) { "Bitmap dimensions must be positive: ${w}x$h" }

        val longest = max(w, h)
        val scale = if (longest > maxDim) maxDim.toFloat() / longest else 1f
        val cw = max(1, (w * scale).roundToInt())
        val ch = max(1, (h * scale).roundToInt())

        val sourceBitmap = if (cw != w || ch != h) {
            Bitmap.createScaledBitmap(bitmap, cw, ch, true)
        } else {
            bitmap
        }

        return try {
            val argbSource = if (sourceBitmap.config == Bitmap.Config.ARGB_8888) {
                sourceBitmap
            } else {
                sourceBitmap.copy(Bitmap.Config.ARGB_8888, false)
            }
            try {
                val pixels = IntArray(cw * ch)
                argbSource.getPixels(pixels, 0, cw, 0, 0, cw, ch)
                TileExtractor.argbIntsToGray(pixels, cw, ch)
            } finally {
                if (argbSource !== sourceBitmap) {
                    argbSource.recycle()
                }
            }
        } finally {
            if (sourceBitmap !== bitmap) {
                sourceBitmap.recycle()
            }
        }
    }
}
