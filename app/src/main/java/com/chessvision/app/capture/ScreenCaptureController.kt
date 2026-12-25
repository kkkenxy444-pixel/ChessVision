package com.chessvision.app.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * State of screen capture via Android MediaProjection.
 * Keep [IDLE] first to preserve initial-state invariants.
 */
enum class CaptureState {
    IDLE,
    REQUESTING_PERMISSION,
    STARTING,
    ACTIVE,
    STOPPED_BY_SYSTEM,
    ERROR
}

/**
 * Permission status for Android MediaProjection capture.
 */
enum class CapturePermissionState {
    NOT_REQUESTED,
    GRANTED,
    DENIED,
    REVOKED_BY_SYSTEM
}

/**
 * Timestamped in-memory captured frame. Callers must use [consume] or recycle [bitmap]
 * once pixel conversion finishes.
 */
data class CapturedFrame(
    val bitmap: Bitmap,
    val timestampMs: Long,
    val sequenceId: Long
) {
    inline fun <R> consume(block: (Bitmap) -> R): R {
        return try {
            block(bitmap)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}

/**
 * Contract for screen capture management connecting Android MediaProjection to the app.
 */
interface ScreenCaptureController {
    fun state(): CaptureState

    val captureState: StateFlow<CaptureState>
    val permissionState: StateFlow<CapturePermissionState>
    val lastError: StateFlow<String?>
    val frameNotifications: SharedFlow<Long>

    fun createPermissionIntent(): Intent
    fun onPermissionRequestStarted()
    fun onPermissionResult(resultCode: Int, data: Intent?)
    fun updateMinCaptureIntervalMs(intervalMs: Long)
    fun prepareFreshFrame(discardCached: Boolean = true)
    fun acquireLatestFrame(maxAgeMs: Long = DEFAULT_MAX_FRAME_AGE_MS): CapturedFrame?
    fun stopCapture()
    fun release()

    companion object {
        const val DEFAULT_MAX_FRAME_AGE_MS = 1500L
    }
}

/**
 * Process-scoped MediaProjection session coordinator using VirtualDisplay + ImageReader.
 * Holds only `applicationContext` to prevent Activity memory leaks.
 */
internal object ScreenCaptureSessionManager {

    private val lock = Any()

    private val _captureState = MutableStateFlow(CaptureState.IDLE)
    val captureState: StateFlow<CaptureState> = _captureState.asStateFlow()

    private val _permissionState = MutableStateFlow(CapturePermissionState.NOT_REQUESTED)
    val permissionState: StateFlow<CapturePermissionState> = _permissionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _frameNotifications = MutableSharedFlow<Long>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val frameNotifications: SharedFlow<Long> = _frameNotifications.asSharedFlow()

    private val latestFrame = AtomicReference<CapturedFrame?>(null)
    private val frameSequence = AtomicLong(0L)

    @Volatile
    private var minCaptureIntervalMs: Long = 350L

    @Volatile
    private var lastFrameConvertMs: Long = 0L

    @Volatile
    private var bypassThrottleUntilMs: Long = 0L

    private var appContext: Context? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var currentMetrics: CaptureMetrics? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var stoppingProgrammatically: Boolean = false

    fun updateMinCaptureIntervalMs(intervalMs: Long) {
        minCaptureIntervalMs = intervalMs.coerceAtLeast(150L)
    }

    fun prepareFreshFrame(discardCached: Boolean) {
        val now = SystemClock.elapsedRealtime()
        lastFrameConvertMs = 0L
        bypassThrottleUntilMs = now + FRESH_FRAME_BYPASS_WINDOW_MS
        if (discardCached) {
            clearPendingFrame()
        }
    }

    fun markPermissionRequestStarted() {
        _lastError.value = null
        _captureState.value = CaptureState.REQUESTING_PERMISSION
    }

    fun markPermissionDenied() {
        _permissionState.value = CapturePermissionState.DENIED
        _lastError.value = "Screen capture permission was denied."
        _captureState.value = CaptureState.IDLE
    }

    fun markStarting() {
        _permissionState.value = CapturePermissionState.GRANTED
        _lastError.value = null
        _captureState.value = CaptureState.STARTING
    }

    fun failStart(message: String) {
        releaseSessionInternal(
            nextState = CaptureState.ERROR,
            nextPermission = _permissionState.value,
            error = message,
            stopService = false
        )
    }

    fun startSession(appContext: Context, resultCode: Int, resultData: Intent): Boolean {
        synchronized(lock) {
            releaseSessionResourcesLocked(stopService = false)
            this.appContext = appContext.applicationContext
            stoppingProgrammatically = false

            return try {
                val projectionManager = appContext.getSystemService(
                    Context.MEDIA_PROJECTION_SERVICE
                ) as MediaProjectionManager

                val projection = projectionManager.getMediaProjection(resultCode, resultData)
                    ?: throw IllegalStateException("MediaProjection returned null.")

                val thread = HandlerThread("ChessVisionCapture").apply { start() }
                val handler = Handler(thread.looper)

                val callback = object : MediaProjection.Callback() {
                    override fun onStop() {
                        handleSystemOrExternalStop()
                    }
                }
                // Android 14+ requires registering the callback before createVirtualDisplay.
                projection.registerCallback(callback, handler)

                val metrics = DisplayMetricsCompat.currentCaptureMetrics(appContext)
                val reader = createImageReader(metrics, handler)
                val display = projection.createVirtualDisplay(
                    "ChessVisionVirtualDisplay",
                    metrics.width,
                    metrics.height,
                    metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    handler
                )

                val listener = createDisplayListener(appContext)
                val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                dm.registerDisplayListener(listener, handler)

                mediaProjection = projection
                handlerThread = thread
                captureHandler = handler
                projectionCallback = callback
                currentMetrics = metrics
                imageReader = reader
                virtualDisplay = display
                displayListener = listener
                lastFrameConvertMs = 0L

                _permissionState.value = CapturePermissionState.GRANTED
                _lastError.value = null
                _captureState.value = CaptureState.ACTIVE
                true
            } catch (t: Throwable) {
                releaseSessionResourcesLocked(stopService = false)
                _lastError.value = t.message ?: "Unable to start screen capture."
                _captureState.value = CaptureState.ERROR
                false
            }
        }
    }

    fun acquireLatestFrame(maxAgeMs: Long): CapturedFrame? {
        if (_captureState.value != CaptureState.ACTIVE) {
            clearPendingFrame()
            return null
        }
        val frame = latestFrame.getAndSet(null) ?: return null
        val ageMs = SystemClock.elapsedRealtime() - frame.timestampMs
        if (ageMs > maxAgeMs) {
            if (!frame.bitmap.isRecycled) {
                frame.bitmap.recycle()
            }
            return null
        }
        return frame
    }

    fun stopCapture(context: Context) {
        synchronized(lock) {
            stoppingProgrammatically = true
            releaseSessionInternal(
                nextState = CaptureState.IDLE,
                nextPermission = _permissionState.value,
                error = null,
                stopService = true,
                serviceContext = context.applicationContext
            )
        }
    }

    fun stopFromSystemNotification(context: Context) {
        synchronized(lock) {
            stoppingProgrammatically = true
            releaseSessionInternal(
                nextState = CaptureState.STOPPED_BY_SYSTEM,
                nextPermission = CapturePermissionState.REVOKED_BY_SYSTEM,
                error = "Screen capture was stopped from the notification.",
                stopService = true,
                serviceContext = context.applicationContext
            )
        }
    }

    fun releaseSessionOnly() {
        synchronized(lock) {
            val wasActive = _captureState.value == CaptureState.ACTIVE ||
                _captureState.value == CaptureState.STARTING
            releaseSessionResourcesLocked(stopService = false)
            if (wasActive && !stoppingProgrammatically) {
                _permissionState.value = CapturePermissionState.REVOKED_BY_SYSTEM
                _lastError.value = "Screen capture service was stopped."
                _captureState.value = CaptureState.STOPPED_BY_SYSTEM
            }
        }
    }

    private fun handleSystemOrExternalStop() {
        synchronized(lock) {
            if (stoppingProgrammatically) return
            stoppingProgrammatically = true
            val ctx = appContext
            releaseSessionResourcesLocked(
                stopService = ctx != null,
                serviceContext = ctx,
                stopProjection = false
            )
            _permissionState.value = CapturePermissionState.REVOKED_BY_SYSTEM
            _lastError.value = "Screen capture was stopped by Android."
            _captureState.value = CaptureState.STOPPED_BY_SYSTEM
        }
    }

    private fun createImageReader(metrics: CaptureMetrics, handler: Handler): ImageReader {
        val reader = ImageReader.newInstance(
            metrics.width,
            metrics.height,
            PixelFormat.RGBA_8888,
            IMAGE_READER_MAX_IMAGES
        )
        reader.setOnImageAvailableListener({ availableReader ->
            if (_captureState.value != CaptureState.ACTIVE) {
                runCatching { availableReader.acquireLatestImage()?.close() }
                return@setOnImageAvailableListener
            }

            val image: Image? = runCatching { availableReader.acquireLatestImage() }.getOrNull()
            if (image == null) return@setOnImageAvailableListener

            try {
                val now = SystemClock.elapsedRealtime()
                if (now >= bypassThrottleUntilMs && now - lastFrameConvertMs < minCaptureIntervalMs) {
                    return@setOnImageAvailableListener
                }
                val bitmap = imageToBitmap(image) ?: return@setOnImageAvailableListener
                lastFrameConvertMs = now
                val seq = frameSequence.incrementAndGet()
                val previous = latestFrame.getAndSet(CapturedFrame(bitmap, now, seq))
                if (previous != null && !previous.bitmap.isRecycled) {
                    previous.bitmap.recycle()
                }
                _frameNotifications.tryEmit(seq)
            } finally {
                runCatching { image.close() }
            }
        }, handler)
        return reader
    }

    private fun imageToBitmap(image: Image): Bitmap? {
        val imgWidth = image.width
        val imgHeight = image.height
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer ?: return null
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || imgWidth <= 0 || imgHeight <= 0) return null

        val rowBytes = imgWidth * pixelStride
        val rowPadding = rowStride - rowBytes
        if (rowPadding == 0 && buffer.remaining() >= imgWidth * imgHeight * pixelStride) {
            val bitmap = Bitmap.createBitmap(imgWidth, imgHeight, Bitmap.Config.ARGB_8888)
            buffer.rewind()
            bitmap.copyPixelsFromBuffer(buffer)
            return bitmap
        }

        // Copy row-by-row so GPUs that omit trailing padding after the last row never
        // trigger "Buffer not large enough for pixels" in copyPixelsFromBuffer.
        buffer.rewind()
        val requiredLastRowEnd = (imgHeight - 1) * rowStride + rowBytes
        if (buffer.remaining() < requiredLastRowEnd) return null

        val tightBytes = ByteArray(imgWidth * imgHeight * 4)
        val rowScratch = ByteArray(rowBytes)
        for (y in 0 until imgHeight) {
            buffer.position(y * rowStride)
            buffer.get(rowScratch, 0, rowBytes)
            if (pixelStride == 4) {
                System.arraycopy(rowScratch, 0, tightBytes, y * imgWidth * 4, imgWidth * 4)
            } else {
                var dst = y * imgWidth * 4
                var src = 0
                for (x in 0 until imgWidth) {
                    tightBytes[dst++] = rowScratch[src]
                    tightBytes[dst++] = rowScratch[src + 1]
                    tightBytes[dst++] = rowScratch[src + 2]
                    tightBytes[dst++] = if (pixelStride > 3) rowScratch[src + 3] else 0xFF.toByte()
                    src += pixelStride
                }
            }
        }
        val bitmap = Bitmap.createBitmap(imgWidth, imgHeight, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(tightBytes))
        return bitmap
    }

    private fun createDisplayListener(context: Context): DisplayManager.DisplayListener {
        return object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                synchronized(lock) {
                    if (_captureState.value != CaptureState.ACTIVE) return
                    val projection = mediaProjection ?: return
                    val display = virtualDisplay ?: return
                    val handler = captureHandler ?: return
                    val updated = DisplayMetricsCompat.currentCaptureMetrics(context)
                    val previous = currentMetrics
                    if (previous != null &&
                        previous.width == updated.width &&
                        previous.height == updated.height &&
                        previous.densityDpi == updated.densityDpi
                    ) {
                        return
                    }

                    val oldReader = imageReader
                    val newReader = createImageReader(updated, handler)
                    display.resize(updated.width, updated.height, updated.densityDpi)
                    display.surface = newReader.surface
                    imageReader = newReader
                    currentMetrics = updated
                    clearPendingFrame()
                    runCatching { oldReader?.close() }

                    // Ensure projection reference stays active during reconfiguration
                    if (projection.hashCode() == 0) Unit
                }
            }
        }
    }

    private fun releaseSessionInternal(
        nextState: CaptureState,
        nextPermission: CapturePermissionState,
        error: String?,
        stopService: Boolean,
        serviceContext: Context? = appContext
    ) {
        releaseSessionResourcesLocked(stopService = stopService, serviceContext = serviceContext)
        _permissionState.value = nextPermission
        _lastError.value = error
        _captureState.value = nextState
    }

    private fun releaseSessionResourcesLocked(
        stopService: Boolean,
        serviceContext: Context? = appContext,
        stopProjection: Boolean = true
    ) {
        clearPendingFrame()

        val ctx = serviceContext ?: appContext
        displayListener?.let { listener ->
            if (ctx != null) {
                val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                runCatching { dm.unregisterDisplayListener(listener) }
            }
        }
        displayListener = null

        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { imageReader?.close() }
        imageReader = null

        val proj = mediaProjection
        val cb = projectionCallback
        if (proj != null) {
            if (cb != null) {
                runCatching { proj.unregisterCallback(cb) }
            }
            if (stopProjection) {
                runCatching { proj.stop() }
            }
        }
        projectionCallback = null
        mediaProjection = null

        runCatching { handlerThread?.quitSafely() }
        handlerThread = null
        captureHandler = null
        currentMetrics = null

        if (stopService && ctx != null) {
            runCatching { ctx.stopService(ScreenCaptureService.createStopIntent(ctx)) }
        }
        appContext = null
    }

    private fun clearPendingFrame() {
        val leftover = latestFrame.getAndSet(null)
        if (leftover != null && !leftover.bitmap.isRecycled) {
            leftover.bitmap.recycle()
        }
    }

    private const val IMAGE_READER_MAX_IMAGES = 2
    private const val FRESH_FRAME_BYPASS_WINDOW_MS = 300L
}

/**
 * Default [ScreenCaptureController] backed by [ScreenCaptureService] and [ScreenCaptureSessionManager].
 */
class MediaProjectionScreenCaptureController(
    context: Context
) : ScreenCaptureController {

    private val appContext = context.applicationContext

    override fun state(): CaptureState = ScreenCaptureSessionManager.captureState.value

    override val captureState: StateFlow<CaptureState> = ScreenCaptureSessionManager.captureState
    override val permissionState: StateFlow<CapturePermissionState> = ScreenCaptureSessionManager.permissionState
    override val lastError: StateFlow<String?> = ScreenCaptureSessionManager.lastError
    override val frameNotifications: SharedFlow<Long> = ScreenCaptureSessionManager.frameNotifications

    override fun createPermissionIntent(): Intent {
        val manager = appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        return manager.createScreenCaptureIntent()
    }

    override fun onPermissionRequestStarted() {
        ScreenCaptureSessionManager.markPermissionRequestStarted()
    }

    override fun onPermissionResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK || data == null) {
            ScreenCaptureSessionManager.markPermissionDenied()
            return
        }
        ScreenCaptureSessionManager.markStarting()
        try {
            val startIntent = ScreenCaptureService.createStartIntent(appContext, resultCode, data)
            ContextCompat.startForegroundService(appContext, startIntent)
        } catch (t: Throwable) {
            ScreenCaptureSessionManager.failStart(
                t.message ?: "Failed to start screen capture foreground service."
            )
        }
    }

    override fun updateMinCaptureIntervalMs(intervalMs: Long) {
        ScreenCaptureSessionManager.updateMinCaptureIntervalMs(intervalMs)
    }

    override fun prepareFreshFrame(discardCached: Boolean) {
        ScreenCaptureSessionManager.prepareFreshFrame(discardCached)
    }

    override fun acquireLatestFrame(maxAgeMs: Long): CapturedFrame? =
        ScreenCaptureSessionManager.acquireLatestFrame(maxAgeMs)

    override fun stopCapture() {
        ScreenCaptureSessionManager.stopCapture(appContext)
    }

    override fun release() {
        stopCapture()
    }
}
