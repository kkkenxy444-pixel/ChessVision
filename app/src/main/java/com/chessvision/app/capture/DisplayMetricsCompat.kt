package com.chessvision.app.capture

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Scaled screen capture dimensions matching current display orientation.
 */
data class CaptureMetrics(
    val width: Int,
    val height: Int,
    val densityDpi: Int
)

/**
 * Resolves display metrics safely across Android API 26–35 and caps VirtualDisplay
 * dimensions to keep ImageReader memory and CPU overhead low.
 */
object DisplayMetricsCompat {

    private const val MAX_CAPTURE_DIM = 1600

    fun currentRawDisplaySize(context: Context): Pair<Int, Int> {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val rawWidth: Int
        val rawHeight: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            rawWidth = bounds.width()
            rawHeight = bounds.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            rawWidth = dm.widthPixels
            rawHeight = dm.heightPixels
        }
        return max(1, rawWidth) to max(1, rawHeight)
    }

    fun currentCaptureMetrics(context: Context): CaptureMetrics {
        val (safeW, safeH) = currentRawDisplaySize(context)
        val densityDpi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.resources.configuration.densityDpi
        } else {
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.densityDpi
        }

        val longest = max(safeW, safeH)
        val scale = if (longest > MAX_CAPTURE_DIM) MAX_CAPTURE_DIM.toFloat() / longest else 1f
        val scaledW = max(1, (safeW * scale).roundToInt())
        val scaledH = max(1, (safeH * scale).roundToInt())

        return CaptureMetrics(
            width = scaledW,
            height = scaledH,
            densityDpi = max(1, densityDpi)
        )
    }
}
