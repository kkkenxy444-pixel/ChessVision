package com.chessvision.app.recognition

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Converts Android [Bitmap] instances (e.g., from MediaProjection frames) directly in memory
 * into [GrayImage] buffers without writing temporary files to disk.
 */
object BitmapConverter {

    const val MAX_DETECT_DIM = 1280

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

    /**
     * Fast-path crop and filtered downscale of ONLY the cached chessboard region directly into
     * a `256x256` [GrayImage] (65,536 pixels instead of full-screen conversion).
     */
    fun extractBoardGray256(bitmap: Bitmap, cached: CachedBoardGeometry): GrayImage? {
        if (bitmap.isRecycled) return null
        val bw = bitmap.width
        val bh = bitmap.height
        if (!cached.isCompatibleWithFrame(bw, bh)) return null
        val mapped = cached.scaleToFrame(bw, bh) ?: return null

        val boardBitmap = Bitmap.createBitmap(
            TileExtractor.BOARD_PX,
            TileExtractor.BOARD_PX,
            Bitmap.Config.ARGB_8888
        )
        return try {
            val canvas = Canvas(boardBitmap)
            val srcRect = Rect(mapped.x0, mapped.y0, mapped.x1, mapped.y1)
            val dstRect = Rect(0, 0, TileExtractor.BOARD_PX, TileExtractor.BOARD_PX)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(bitmap, srcRect, dstRect, paint)

            val pixels = IntArray(TileExtractor.BOARD_PX * TileExtractor.BOARD_PX)
            boardBitmap.getPixels(
                pixels,
                0,
                TileExtractor.BOARD_PX,
                0,
                0,
                TileExtractor.BOARD_PX,
                TileExtractor.BOARD_PX
            )
            TileExtractor.argbIntsToGray(pixels, TileExtractor.BOARD_PX, TileExtractor.BOARD_PX)
        } finally {
            if (!boardBitmap.isRecycled) {
                boardBitmap.recycle()
            }
        }
    }
}
