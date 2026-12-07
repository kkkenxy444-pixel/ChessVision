package com.chessvision.app.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.BoardIgnoreRegion
import com.chessvision.app.core.BoardLockMode
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.SquareContent
import com.chessvision.app.core.lockMode
import com.chessvision.app.recognition.BoxRefinementReport
import com.chessvision.app.recognition.RecognitionDiagnostics
import com.chessvision.app.recognition.RecognitionPath
import com.chessvision.app.recognition.RecognitionResult
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves diagnostic frame PNGs, board-detection overlays, and detailed per-square metadata
 * when debug mode is enabled and board recognition is rejected.
 */
object DebugFrameSaver {

    const val DEBUG_DIR_NAME = "debug"
    const val MAX_DEBUG_FILES = 10

    fun saveRejectedCapture(
        context: Context,
        bitmap: Bitmap,
        recognition: RecognitionResult?,
        rejectionMessage: String,
        settings: AppSettings,
        diagnostics: RecognitionDiagnostics? = null,
        ignoreRegions: List<BoardIgnoreRegion> = settings.boardLock?.ignoreRegions.orEmpty()
    ): File? = saveDebugCapture(
        context = context,
        bitmap = bitmap,
        recognition = recognition,
        rejectionMessage = rejectionMessage,
        decisionReason = "REJECTED: $rejectionMessage",
        settings = settings,
        diagnostics = diagnostics,
        ignoreRegions = ignoreRegions
    )

    fun saveDebugCapture(
        context: Context,
        bitmap: Bitmap,
        recognition: RecognitionResult?,
        rejectionMessage: String = "",
        decisionReason: String = "",
        settings: AppSettings,
        diagnostics: RecognitionDiagnostics? = null,
        ignoreRegions: List<BoardIgnoreRegion> = settings.boardLock?.ignoreRegions.orEmpty()
    ): File? {
        if (bitmap.isRecycled) return null
        val debugDir = context.getExternalFilesDir(DEBUG_DIR_NAME) ?: return null
        if (!debugDir.exists() && !debugDir.mkdirs()) return null

        val now = Date()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(now)
        val frameFile = File(debugDir, "${stamp}_frame.png")
        val overlayFile = File(debugDir, "${stamp}_overlay.png")
        val reportFile = File(debugDir, "${stamp}_info.txt")

        return runCatching {
            FileOutputStream(frameFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }

            val annotated = renderDetectionOverlay(
                source = bitmap,
                recognition = recognition,
                confidenceThreshold = settings.confidenceThreshold,
                ignoreRegions = ignoreRegions
            )
            try {
                FileOutputStream(overlayFile).use { out ->
                    annotated.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            } finally {
                if (!annotated.isRecycled) {
                    annotated.recycle()
                }
            }

            reportFile.writeText(
                formatDebugReport(
                    recognition = recognition,
                    rejectionMessage = rejectionMessage,
                    settings = settings,
                    bitmapWidth = bitmap.width,
                    bitmapHeight = bitmap.height,
                    timestamp = stamp,
                    diagnostics = diagnostics,
                    decisionReason = decisionReason,
                    ignoreRegions = ignoreRegions
                )
            )

            pruneOldDebugFiles(debugDir, MAX_DEBUG_FILES)
            debugDir
        }.getOrNull()
    }

    internal fun renderDetectionOverlay(
        source: Bitmap,
        recognition: RecognitionResult?,
        confidenceThreshold: Float,
        ignoreRegions: List<BoardIgnoreRegion> = emptyList()
    ): Bitmap {
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(source, 0f, 0f, null)

        if (recognition == null || recognition.corners.width <= 0 || recognition.corners.height <= 0) {
            val bannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(200, 15, 23, 42)
                style = Paint.Style.FILL
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(248, 113, 113)
                textSize = 28f
                typeface = Typeface.DEFAULT_BOLD
            }
            canvas.drawRect(0f, 0f, source.width.toFloat(), 56f, bannerPaint)
            canvas.drawText("NO CHESSBOARD DETECTED", 20f, 38f, textPaint)
            return out
        }

        val scaleX = source.width.toFloat() / recognition.frameWidth.coerceAtLeast(1).toFloat()
        val scaleY = source.height.toFloat() / recognition.frameHeight.coerceAtLeast(1).toFloat()

        val x0 = recognition.corners.x0 * scaleX
        val y0 = recognition.corners.y0 * scaleY
        val x1 = recognition.corners.x1 * scaleX
        val y1 = recognition.corners.y1 * scaleY
        val boardW = x1 - x0
        val boardH = y1 - y0
        val sqW = boardW / 8f
        val sqH = boardH / 8f

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = if (recognition.plausible) Color.rgb(74, 222, 128) else Color.rgb(239, 68, 68)
        }
        canvas.drawRect(x0, y0, x1, y1, borderPaint)

        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            color = Color.argb(200, 56, 189, 248)
        }
        for (i in 1 until 8) {
            val gx = x0 + i * sqW
            val gy = y0 + i * sqH
            canvas.drawLine(gx, y0, gx, y1, gridPaint)
            canvas.drawLine(x0, gy, x1, gy, gridPaint)
        }

        if (ignoreRegions.isNotEmpty()) {
            val ignorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3f
                color = Color.rgb(248, 113, 113)
            }
            for (region in ignoreRegions) {
                if (!region.isValid()) continue
                canvas.drawRect(
                    x0 + region.leftFrac * boardW,
                    y0 + region.topFrac * boardH,
                    x0 + region.rightFrac * boardW,
                    y0 + region.bottomFrac * boardH,
                    ignorePaint
                )
            }
        }

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(175, 15, 23, 42)
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = (minOf(sqW, sqH) * 0.25f).coerceIn(10f, 20f)
            typeface = Typeface.DEFAULT_BOLD
        }

        for (visualRow in 0 until 8) {
            val rank = if (recognition.orientation == BoardOrientation.WHITE_BOTTOM) {
                7 - visualRow
            } else {
                visualRow
            }
            for (visualCol in 0 until 8) {
                val file = if (recognition.orientation == BoardOrientation.WHITE_BOTTOM) {
                    visualCol
                } else {
                    7 - visualCol
                }
                val idx = rank * 8 + file
                val piece = recognition.squares.getOrElse(idx) { SquareContent.EMPTY }
                val conf = recognition.squareConfidences.getOrElse(idx) { 0f }
                val confPct = (conf * 100f).toInt().coerceIn(0, 100)
                val pieceLabel = if (piece.isEmpty) "." else piece.fenChar.toString()

                val cx = x0 + (visualCol + 0.5f) * sqW
                val cy = y0 + (visualRow + 0.5f) * sqH
                val halfBoxW = sqW * 0.42f
                val halfBoxH = labelPaint.textSize * 0.72f
                canvas.drawRect(cx - halfBoxW, cy - halfBoxH, cx + halfBoxW, cy + halfBoxH, bgPaint)

                labelPaint.color = if (conf < confidenceThreshold) {
                    Color.rgb(248, 113, 113)
                } else {
                    Color.rgb(240, 246, 252)
                }
                val fm = labelPaint.fontMetrics
                val baseline = cy - (fm.ascent + fm.descent) * 0.5f
                canvas.drawText("$pieceLabel $confPct%", cx, baseline, labelPaint)
            }
        }
        return out
    }

    fun formatDebugReport(
        recognition: RecognitionResult?,
        rejectionMessage: String,
        settings: AppSettings,
        bitmapWidth: Int,
        bitmapHeight: Int,
        timestamp: String = "",
        diagnostics: RecognitionDiagnostics? = null,
        decisionReason: String = "",
        ignoreRegions: List<BoardIgnoreRegion> = settings.boardLock?.ignoreRegions.orEmpty()
    ): String {
        val sb = StringBuilder()
        if (timestamp.isNotBlank()) {
            sb.appendLine("Timestamp: $timestamp")
        }
        val effectiveDecision = when {
            decisionReason.isNotBlank() -> decisionReason
            rejectionMessage.isNotBlank() -> "REJECTED: $rejectionMessage"
            else -> "ACCEPTED"
        }
        sb.appendLine("DecisionReason: $effectiveDecision")
        sb.appendLine("RejectionReason: $rejectionMessage")
        sb.appendLine("BitmapSize: ${bitmapWidth}x$bitmapHeight")
        sb.appendLine("ConfidenceThreshold: ${String.format(Locale.US, "%.2f", settings.confidenceThreshold)}")
        sb.appendLine("OrientationMode: ${settings.orientationMode}")
        sb.appendLine("TurnMode: ${settings.turnMode}")

        val lockStatus = diagnostics?.lockMode?.takeIf { it != BoardLockMode.NONE }
            ?: settings.boardLock.lockMode()
        val recognitionPath = diagnostics?.path
            ?: recognition?.recognitionPath
            ?: RecognitionPath.FULL_PIPELINE
        val fastPathUsed = recognitionPath == RecognitionPath.LOCKED_FAST_PATH
        val fallbackUsed = recognitionPath == RecognitionPath.LOCKED_FALLBACK
        val boardness = diagnostics?.boardness ?: recognition?.boardnessScore
        val lockedAreaBoardness = diagnostics?.lockedAreaBoardness

        sb.appendLine("LockStatus: ${lockStatus.label}")
        sb.appendLine("RecognitionPath: ${recognitionPath.label} (fastPath=$fastPathUsed, fallback=$fallbackUsed)")
        sb.appendLine(
            "Boardness: ${boardness?.let { String.format(Locale.US, "%.4f", it) } ?: "<none>"}"
        )
        if (lockedAreaBoardness != null && recognitionPath == RecognitionPath.LOCKED_FALLBACK) {
            sb.appendLine("LockedAreaBoardness: ${String.format(Locale.US, "%.4f", lockedAreaBoardness)}")
        }

        val validIgnoreRegions = ignoreRegions.filter { it.isValid() }
        val ignoreSummary = if (validIgnoreRegions.isEmpty()) {
            "<none>"
        } else {
            val formatted = validIgnoreRegions.joinToString(", ") { r ->
                String.format(
                    Locale.US,
                    "(%.3f, %.3f, %.3f, %.3f)",
                    r.leftFrac,
                    r.topFrac,
                    r.rightFrac,
                    r.bottomFrac
                )
            }
            "${validIgnoreRegions.size} [$formatted]"
        }
        sb.appendLine("IgnoreRegions: $ignoreSummary")

        val uncertainSquares = recognition?.uncertainSquares.orEmpty()
        val uncertainSummary = if (uncertainSquares.isEmpty()) {
            "<none>"
        } else {
            uncertainSquares.joinToString(", ") { sq ->
                String.format(Locale.US, "%s(%.3f)", sq.square, sq.confidence)
            }
        }
        sb.appendLine("UncertainSquares: $uncertainSummary")

        val refinement: BoxRefinementReport = diagnostics?.refinement ?: BoxRefinementReport()
        if (refinement.used) {
            sb.appendLine(
                String.format(
                    Locale.US,
                    "BoxRefinement: used=true, offset=(%+d, %+d), scale=%+d, meanBefore=%.4f, meanAfter=%.4f, candidates=%d, durationMs=%d, timedOut=%s",
                    refinement.offsetX,
                    refinement.offsetY,
                    refinement.sizeDelta,
                    refinement.meanBefore,
                    refinement.meanAfter,
                    refinement.candidatesEvaluated,
                    refinement.durationMs,
                    refinement.timedOut
                )
            )
        } else {
            sb.appendLine("BoxRefinement: used=false")
        }

        if (recognition == null) {
            sb.appendLine("FEN: <none>")
            sb.appendLine("Orientation: <none>")
            sb.appendLine("SideToMove: <none>")
            sb.appendLine("SquareConfidences: <none>")
            return sb.toString()
        }

        sb.appendLine("FEN: ${recognition.fen.value}")
        sb.appendLine("Orientation: ${recognition.orientation}")
        sb.appendLine("SideToMove: ${recognition.fen.sideToMove}")
        sb.appendLine("Plausible: ${recognition.plausible}")
        sb.appendLine("Reliable: ${recognition.reliable}")
        sb.appendLine("NeedsReview: ${recognition.needsReview}")
        sb.appendLine("ValidationIssues: ${recognition.validationIssues.joinToString(", ").ifEmpty { "NONE" }}")
        sb.appendLine(
            "Corners: (${recognition.corners.x0}, ${recognition.corners.y0}, ${recognition.corners.x1}, ${recognition.corners.y1})"
        )
        sb.appendLine("FrameSize: ${recognition.frameWidth}x${recognition.frameHeight}")
        sb.appendLine("MeanConfidence: ${String.format(Locale.US, "%.4f", recognition.meanConfidence)}")
        sb.appendLine("MinConfidence: ${String.format(Locale.US, "%.4f", recognition.minConfidence)}")
        sb.appendLine("SquareConfidences (rank 8 down to 1):")

        for (rank in 7 downTo 0) {
            val rowEntries = (0 until 8).joinToString(" ") { file ->
                val idx = rank * 8 + file
                val coord = SquareContent.algebraicSquare(idx)
                val piece = recognition.squares.getOrElse(idx) { SquareContent.EMPTY }
                val ch = if (piece.isEmpty) '.' else piece.fenChar
                val conf = recognition.squareConfidences.getOrElse(idx) { 0f }
                String.format(Locale.US, "%s=%c(%.3f)", coord, ch, conf)
            }
            sb.appendLine("  $rowEntries")
        }
        return sb.toString()
    }

    fun pruneOldDebugFiles(dir: File, maxFiles: Int = MAX_DEBUG_FILES) {
        if (maxFiles < 0 || !dir.isDirectory) return
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= maxFiles) return

        val sortedNewestFirst = files.sortedWith(
            compareByDescending<File> { it.lastModified() }.thenByDescending { it.name }
        )
        for (oldFile in sortedNewestFirst.drop(maxFiles)) {
            runCatching { oldFile.delete() }
        }
    }
}
