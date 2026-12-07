package com.chessvision.app.recognition

import android.content.Context
import android.graphics.Bitmap
import com.chessvision.app.core.BoardColorFingerprint
import com.chessvision.app.core.BoardIgnoreRegion
import com.chessvision.app.core.BoardLockMode
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.OrientationMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Contract for offline chessboard recognition from in-memory frames or grayscale buffers.
 */
interface BoardRecognizer : AutoCloseable {
    fun isReady(): Boolean

    suspend fun recognize(
        bitmap: Bitmap,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
        confidenceThreshold: Float = RecognitionPostProcessor.CONFIDENCE_FLOOR,
        orientationMode: OrientationMode = OrientationMode.AUTO,
        lockedCorners: BoardCorners? = null,
        lockedColorFingerprint: BoardColorFingerprint? = null,
        isManualLock: Boolean = false,
        ignoreRegions: List<BoardIgnoreRegion> = emptyList()
    ): RecognitionResult?

    suspend fun recognizeGray(
        gray: GrayImage,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
        confidenceThreshold: Float = RecognitionPostProcessor.CONFIDENCE_FLOOR,
        orientationMode: OrientationMode = OrientationMode.AUTO,
        lockedCorners: BoardCorners? = null,
        lockedColorFingerprint: BoardColorFingerprint? = null,
        isManualLock: Boolean = false,
        ignoreRegions: List<BoardIgnoreRegion> = emptyList()
    ): RecognitionResult?
}

/**
 * Full Fenshot-based offline chessboard recognition pipeline:
 * 1. Board detection + grid snap + blurred second-look candidates ([BoardDetector])
 * 2. Edge-clamped 256x256 bilinear warp and 64x[32x32] tile extraction ([TileExtractor])
 * 3. 13-class CNN inference via ONNX Runtime ([TileClassifier])
 * 4. Multi-pass plausibility gating, alignment arbitration, orientation resolution,
 *    and FEN composition ([RecognitionPostProcessor]).
 */
class ChessBoardRecognizer(
    private val classifier: TileClassifier,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) : BoardRecognizer {

    private data class CandidateRead(
        val prediction: TilePrediction,
        val corners: BoardCorners,
        val unreliableVisualSquares: Set<Int> = emptySet()
    )

    private data class ScanCandidateResult(
        val result: RecognitionResult,
        val isSingleKingInvariantMet: Boolean
    )

    override fun isReady(): Boolean = classifier.isReady()

    suspend fun warmUp(intraOpThreads: Int? = null) = withContext(computeDispatcher) {
        val onnx = classifier as? OnnxTileClassifier ?: return@withContext
        if (intraOpThreads != null) {
            onnx.configureThreads(intraOpThreads)
        }
        onnx.warmUp()
    }

    fun configureThreads(intraOpThreads: Int) {
        (classifier as? OnnxTileClassifier)?.configureThreads(intraOpThreads)
    }

    override suspend fun recognize(
        bitmap: Bitmap,
        sideToMove: FenPosition.Side,
        confidenceThreshold: Float,
        orientationMode: OrientationMode,
        lockedCorners: BoardCorners?,
        lockedColorFingerprint: BoardColorFingerprint?,
        isManualLock: Boolean,
        ignoreRegions: List<BoardIgnoreRegion>
    ): RecognitionResult? = recognizeWithDiagnostics(
        bitmap = bitmap,
        sideToMove = sideToMove,
        confidenceThreshold = confidenceThreshold,
        orientationMode = orientationMode,
        lockedCorners = lockedCorners,
        lockedColorFingerprint = lockedColorFingerprint,
        isManualLock = isManualLock,
        ignoreRegions = ignoreRegions
    ).result

    suspend fun recognizeWithDiagnostics(
        bitmap: Bitmap,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
        confidenceThreshold: Float = RecognitionPostProcessor.CONFIDENCE_FLOOR,
        orientationMode: OrientationMode = OrientationMode.AUTO,
        lockedCorners: BoardCorners? = null,
        lockedColorFingerprint: BoardColorFingerprint? = null,
        isManualLock: Boolean = false,
        ignoreRegions: List<BoardIgnoreRegion> = emptyList(),
        enableBoxRefinement: Boolean = true,
        refinementBudgetMs: Long = BoardBoxRefiner.DEFAULT_TIME_BUDGET_MS
    ): RecognitionOutcome = withContext(computeDispatcher) {
        val gray = BitmapConverter.toGrayImage(bitmap)
        val scaledLocked = lockedCorners?.let {
            scaleCornersToGray(it, bitmap.width, bitmap.height, gray.width, gray.height)
        }
        recognizeGrayWithDiagnosticsInternal(
            gray = gray,
            sideToMove = sideToMove,
            confidenceThreshold = confidenceThreshold,
            orientationMode = orientationMode,
            lockedCorners = scaledLocked,
            lockedColorFingerprint = lockedColorFingerprint,
            isManualLock = isManualLock,
            ignoreRegions = ignoreRegions,
            enableBoxRefinement = enableBoxRefinement,
            refinementBudgetMs = refinementBudgetMs
        )
    }

    override suspend fun recognizeGray(
        gray: GrayImage,
        sideToMove: FenPosition.Side,
        confidenceThreshold: Float,
        orientationMode: OrientationMode,
        lockedCorners: BoardCorners?,
        lockedColorFingerprint: BoardColorFingerprint?,
        isManualLock: Boolean,
        ignoreRegions: List<BoardIgnoreRegion>
    ): RecognitionResult? = recognizeGrayWithDiagnostics(
        gray = gray,
        sideToMove = sideToMove,
        confidenceThreshold = confidenceThreshold,
        orientationMode = orientationMode,
        lockedCorners = lockedCorners,
        lockedColorFingerprint = lockedColorFingerprint,
        isManualLock = isManualLock,
        ignoreRegions = ignoreRegions
    ).result

    suspend fun recognizeGrayWithDiagnostics(
        gray: GrayImage,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
        confidenceThreshold: Float = RecognitionPostProcessor.CONFIDENCE_FLOOR,
        orientationMode: OrientationMode = OrientationMode.AUTO,
        lockedCorners: BoardCorners? = null,
        lockedColorFingerprint: BoardColorFingerprint? = null,
        isManualLock: Boolean = false,
        ignoreRegions: List<BoardIgnoreRegion> = emptyList(),
        enableBoxRefinement: Boolean = true,
        refinementBudgetMs: Long = BoardBoxRefiner.DEFAULT_TIME_BUDGET_MS
    ): RecognitionOutcome = withContext(computeDispatcher) {
        recognizeGrayWithDiagnosticsInternal(
            gray = gray,
            sideToMove = sideToMove,
            confidenceThreshold = confidenceThreshold,
            orientationMode = orientationMode,
            lockedCorners = lockedCorners,
            lockedColorFingerprint = lockedColorFingerprint,
            isManualLock = isManualLock,
            ignoreRegions = ignoreRegions,
            enableBoxRefinement = enableBoxRefinement,
            refinementBudgetMs = refinementBudgetMs
        )
    }

    /**
     * Runs ONNX-confidence box refinement once around [initialCorners] so newly created manual
     * or automatic board locks persist optimal corners and future taps require only one inference.
     */
    suspend fun refineCornersForLock(
        gray: GrayImage,
        initialCorners: BoardCorners,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
        confidenceThreshold: Float = RecognitionPostProcessor.CONFIDENCE_FLOOR,
        orientationMode: OrientationMode = OrientationMode.AUTO,
        ignoreRegions: List<BoardIgnoreRegion> = emptyList(),
        timeBudgetMs: Long = BoardBoxRefiner.DEFAULT_TIME_BUDGET_MS
    ): BoxRefinementResult = withContext(computeDispatcher) {
        BoardBoxRefiner.refine(
            gray = gray,
            initialCorners = initialCorners,
            initialResult = null,
            classifier = classifier,
            sideToMove = sideToMove,
            confidenceThreshold = confidenceThreshold,
            orientationMode = orientationMode,
            ignoreRegions = ignoreRegions,
            timeBudgetMs = timeBudgetMs,
            clockMs = clockMs
        )
    }

    suspend fun refineBitmapCornersForLock(
        bitmap: Bitmap,
        initialCorners: BoardCorners,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
        confidenceThreshold: Float = RecognitionPostProcessor.CONFIDENCE_FLOOR,
        orientationMode: OrientationMode = OrientationMode.AUTO,
        ignoreRegions: List<BoardIgnoreRegion> = emptyList(),
        timeBudgetMs: Long = BoardBoxRefiner.DEFAULT_TIME_BUDGET_MS
    ): BoxRefinementResult = withContext(computeDispatcher) {
        val gray = BitmapConverter.toGrayImage(bitmap)
        val scaled = scaleCornersToGray(initialCorners, bitmap.width, bitmap.height, gray.width, gray.height)
        BoardBoxRefiner.refine(
            gray = gray,
            initialCorners = scaled,
            initialResult = null,
            classifier = classifier,
            sideToMove = sideToMove,
            confidenceThreshold = confidenceThreshold,
            orientationMode = orientationMode,
            ignoreRegions = ignoreRegions,
            timeBudgetMs = timeBudgetMs,
            clockMs = clockMs
        )
    }

    override fun close() {
        classifier.close()
    }

    private fun recognizeGrayWithDiagnosticsInternal(
        gray: GrayImage,
        sideToMove: FenPosition.Side,
        confidenceThreshold: Float,
        orientationMode: OrientationMode,
        lockedCorners: BoardCorners?,
        lockedColorFingerprint: BoardColorFingerprint?,
        isManualLock: Boolean,
        ignoreRegions: List<BoardIgnoreRegion>,
        enableBoxRefinement: Boolean,
        refinementBudgetMs: Long
    ): RecognitionOutcome {
        if (lockedCorners != null) {
            return recognizeWithLock(
                gray = gray,
                lockedCorners = lockedCorners,
                lockedColorFingerprint = lockedColorFingerprint,
                isManualLock = isManualLock,
                ignoreRegions = ignoreRegions,
                sideToMove = sideToMove,
                confidenceThreshold = confidenceThreshold,
                orientationMode = orientationMode,
                enableBoxRefinement = enableBoxRefinement,
                refinementBudgetMs = refinementBudgetMs
            )
        }

        val rawFull = recognizeGrayFullPipeline(
            gray = gray,
            sideToMove = sideToMove,
            confidenceThreshold = confidenceThreshold,
            orientationMode = orientationMode,
            ignoreRegions = ignoreRegions
        )
        val (refinedFull, refinementReport) = maybeRefine(
            gray = gray,
            result = rawFull,
            sideToMove = sideToMove,
            confidenceThreshold = confidenceThreshold,
            orientationMode = orientationMode,
            ignoreRegions = ignoreRegions,
            enableBoxRefinement = enableBoxRefinement,
            refinementBudgetMs = refinementBudgetMs
        )
        val full = refinedFull?.let {
            enrichWithBoardMetrics(
                gray = gray,
                result = it,
                path = RecognitionPath.FULL_PIPELINE,
                lockValidationFailed = false
            )
        }
        return RecognitionOutcome(
            result = full,
            diagnostics = RecognitionDiagnostics(
                path = RecognitionPath.FULL_PIPELINE,
                boardness = full?.boardnessScore,
                lockValidationFailed = false,
                manualLockFallbackTriggered = false,
                lockedAreaBoardness = null,
                lockMode = BoardLockMode.NONE,
                frameWidth = gray.width,
                frameHeight = gray.height,
                refinement = refinementReport
            )
        )
    }

    private fun recognizeWithLock(
        gray: GrayImage,
        lockedCorners: BoardCorners,
        lockedColorFingerprint: BoardColorFingerprint?,
        isManualLock: Boolean,
        ignoreRegions: List<BoardIgnoreRegion>,
        sideToMove: FenPosition.Side,
        confidenceThreshold: Float,
        orientationMode: OrientationMode,
        enableBoxRefinement: Boolean,
        refinementBudgetMs: Long
    ): RecognitionOutcome {
        val lockMode = if (isManualLock) BoardLockMode.MANUAL else BoardLockMode.AUTO
        val validGeometry = lockedCorners.width >= MIN_LOCKED_BOARD_PX &&
            lockedCorners.height >= MIN_LOCKED_BOARD_PX

        var lockedAreaBoardness: Float? = null
        if (validGeometry) {
            val maxShiftPx = BoardDetector.lockedSnapMaxShiftPx(lockedCorners)
            val snapped = BoardDetector.snapCorners(gray, lockedCorners, maxShiftPx = maxShiftPx)
            val snappedBoardness = BoardDetector.boardness(gray, snapped)
            lockedAreaBoardness = snappedBoardness
            val snappedFingerprint = BoardDetector.extractColorFingerprint(gray, snapped)
            val boardnessOk = snappedBoardness >= MIN_LOCKED_BOARDNESS
            val fingerprintOk = lockedColorFingerprint == null ||
                (snappedFingerprint != null && snappedFingerprint.matches(lockedColorFingerprint))

            if (boardnessOk && fingerprintOk) {
                val singleRead = readAll(gray, listOf(snapped), ignoreRegions).firstOrNull()
                if (singleRead != null) {
                    val baseFast = RecognitionPostProcessor.buildRecognitionResult(
                        prediction = singleRead.prediction,
                        corners = singleRead.corners,
                        frameWidth = gray.width,
                        frameHeight = gray.height,
                        contested = false,
                        sideToMove = sideToMove,
                        confidenceThreshold = confidenceThreshold,
                        orientationMode = orientationMode,
                        unreliableVisualSquares = singleRead.unreliableVisualSquares
                    )
                    val (refinedFast, fastRefinement) = maybeRefine(
                        gray = gray,
                        result = baseFast,
                        sideToMove = sideToMove,
                        confidenceThreshold = confidenceThreshold,
                        orientationMode = orientationMode,
                        ignoreRegions = ignoreRegions,
                        enableBoxRefinement = enableBoxRefinement,
                        refinementBudgetMs = refinementBudgetMs
                    )
                    val activeFast = refinedFast ?: baseFast
                    val finalBoardness = if (activeFast.corners == snapped) {
                        snappedBoardness
                    } else {
                        BoardDetector.boardness(gray, activeFast.corners)
                    }
                    val finalFingerprint = if (activeFast.corners == snapped) {
                        snappedFingerprint
                    } else {
                        BoardDetector.extractColorFingerprint(gray, activeFast.corners)
                    }
                    val fastResult = activeFast.copy(
                        recognitionPath = RecognitionPath.LOCKED_FAST_PATH,
                        boardnessScore = finalBoardness,
                        lockValidationFailed = false,
                        colorFingerprint = finalFingerprint
                    )

                    if (fastResult.plausible) {
                        return RecognitionOutcome(
                            result = fastResult,
                            diagnostics = RecognitionDiagnostics(
                                path = RecognitionPath.LOCKED_FAST_PATH,
                                boardness = finalBoardness,
                                lockValidationFailed = false,
                                manualLockFallbackTriggered = false,
                                lockedAreaBoardness = snappedBoardness,
                                lockMode = lockMode,
                                frameWidth = gray.width,
                                frameHeight = gray.height,
                                refinement = fastRefinement
                            )
                        )
                    }

                    if (isManualLock) {
                        val rawFallback = recognizeGrayFullPipeline(
                            gray = gray,
                            sideToMove = sideToMove,
                            confidenceThreshold = confidenceThreshold,
                            orientationMode = orientationMode,
                            ignoreRegions = ignoreRegions
                        )
                        val (refinedFallback, fbRefinement) = maybeRefine(
                            gray = gray,
                            result = rawFallback,
                            sideToMove = sideToMove,
                            confidenceThreshold = confidenceThreshold,
                            orientationMode = orientationMode,
                            ignoreRegions = ignoreRegions,
                            enableBoxRefinement = enableBoxRefinement,
                            refinementBudgetMs = refinementBudgetMs
                        )
                        val fallback = refinedFallback?.let {
                            enrichWithBoardMetrics(
                                gray = gray,
                                result = it,
                                path = RecognitionPath.LOCKED_FALLBACK,
                                lockValidationFailed = true
                            )
                        }
                        val chosen = fallback ?: fastResult.copy(
                            recognitionPath = RecognitionPath.LOCKED_FALLBACK,
                            lockValidationFailed = true
                        )
                        val chosenReport = if (fbRefinement.used) fbRefinement else fastRefinement
                        return RecognitionOutcome(
                            result = chosen,
                            diagnostics = RecognitionDiagnostics(
                                path = RecognitionPath.LOCKED_FALLBACK,
                                boardness = chosen.boardnessScore ?: snappedBoardness,
                                lockValidationFailed = true,
                                manualLockFallbackTriggered = true,
                                lockedAreaBoardness = snappedBoardness,
                                lockMode = lockMode,
                                frameWidth = gray.width,
                                frameHeight = gray.height,
                                refinement = chosenReport
                            )
                        )
                    }

                    val failedFast = fastResult.copy(lockValidationFailed = true)
                    return RecognitionOutcome(
                        result = failedFast,
                        diagnostics = RecognitionDiagnostics(
                            path = RecognitionPath.LOCKED_FAST_PATH,
                            boardness = finalBoardness,
                            lockValidationFailed = true,
                            manualLockFallbackTriggered = false,
                            lockedAreaBoardness = snappedBoardness,
                            lockMode = lockMode,
                            frameWidth = gray.width,
                            frameHeight = gray.height,
                            refinement = fastRefinement
                        )
                    )
                }
            }
        }

        val rawFallback = recognizeGrayFullPipeline(
            gray = gray,
            sideToMove = sideToMove,
            confidenceThreshold = confidenceThreshold,
            orientationMode = orientationMode,
            ignoreRegions = ignoreRegions
        )
        val (refinedFallback, fbRefinement) = maybeRefine(
            gray = gray,
            result = rawFallback,
            sideToMove = sideToMove,
            confidenceThreshold = confidenceThreshold,
            orientationMode = orientationMode,
            ignoreRegions = ignoreRegions,
            enableBoxRefinement = enableBoxRefinement,
            refinementBudgetMs = refinementBudgetMs
        )
        val fallback = refinedFallback?.let {
            enrichWithBoardMetrics(
                gray = gray,
                result = it,
                path = RecognitionPath.LOCKED_FALLBACK,
                lockValidationFailed = true
            )
        }
        return RecognitionOutcome(
            result = fallback,
            diagnostics = RecognitionDiagnostics(
                path = RecognitionPath.LOCKED_FALLBACK,
                boardness = fallback?.boardnessScore ?: lockedAreaBoardness,
                lockValidationFailed = true,
                manualLockFallbackTriggered = isManualLock,
                lockedAreaBoardness = lockedAreaBoardness,
                lockMode = lockMode,
                frameWidth = gray.width,
                frameHeight = gray.height,
                refinement = fbRefinement
            )
        )
    }

    private fun maybeRefine(
        gray: GrayImage,
        result: RecognitionResult?,
        sideToMove: FenPosition.Side,
        confidenceThreshold: Float,
        orientationMode: OrientationMode,
        ignoreRegions: List<BoardIgnoreRegion>,
        enableBoxRefinement: Boolean,
        refinementBudgetMs: Long
    ): Pair<RecognitionResult?, BoxRefinementReport> {
        if (result == null || !enableBoxRefinement || !BoardBoxRefiner.shouldRefine(result, confidenceThreshold)) {
            return result to BoxRefinementReport()
        }
        val refined = BoardBoxRefiner.refine(
            gray = gray,
            initialCorners = result.corners,
            initialResult = result,
            classifier = classifier,
            sideToMove = sideToMove,
            confidenceThreshold = confidenceThreshold,
            orientationMode = orientationMode,
            ignoreRegions = ignoreRegions,
            timeBudgetMs = refinementBudgetMs,
            clockMs = clockMs
        )
        return (refined.result ?: result) to refined.report
    }

    private fun enrichWithBoardMetrics(
        gray: GrayImage,
        result: RecognitionResult,
        path: RecognitionPath,
        lockValidationFailed: Boolean
    ): RecognitionResult {
        val boardness = BoardDetector.boardness(gray, result.corners)
        val fingerprint = BoardDetector.extractColorFingerprint(gray, result.corners)
        return result.copy(
            recognitionPath = path,
            boardnessScore = boardness,
            lockValidationFailed = lockValidationFailed,
            colorFingerprint = fingerprint
        )
    }

    private fun scaleCornersToGray(
        corners: BoardCorners,
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int
    ): BoardCorners {
        if (srcWidth == dstWidth && srcHeight == dstHeight) return corners
        if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) return corners
        val sx = dstWidth.toFloat() / srcWidth.toFloat()
        val sy = dstHeight.toFloat() / srcHeight.toFloat()
        return BoardCorners(
            x0 = (corners.x0 * sx).roundToInt(),
            y0 = (corners.y0 * sy).roundToInt(),
            x1 = (corners.x1 * sx).roundToInt(),
            y1 = (corners.y1 * sy).roundToInt()
        )
    }

    private fun recognizeGrayFullPipeline(
        gray: GrayImage,
        sideToMove: FenPosition.Side,
        confidenceThreshold: Float,
        orientationMode: OrientationMode,
        ignoreRegions: List<BoardIgnoreRegion>
    ): RecognitionResult? {
        var working = gray
        var fallback: RecognitionResult? = null

        for (pass in 0 until MAX_SCAN_PASSES) {
            val scan = scanOnce(
                gray = working,
                frameWidth = gray.width,
                frameHeight = gray.height,
                sideToMove = sideToMove,
                confidenceThreshold = confidenceThreshold,
                orientationMode = orientationMode,
                ignoreRegions = ignoreRegions
            ) ?: break

            if (scan.isSingleKingInvariantMet && scan.result.plausible) {
                return scan.result
            }
            val current = scan.result
            val fallbackIsEmpty = fallback == null ||
                fallback.placement == RecognitionPostProcessor.EMPTY_PLACEMENT
            if (fallbackIsEmpty &&
                (fallback == null || current.placement != RecognitionPostProcessor.EMPTY_PLACEMENT)
            ) {
                fallback = current
            }
            working = maskRegion(working, current.corners)
        }
        return fallback
    }

    private fun scanOnce(
        gray: GrayImage,
        frameWidth: Int,
        frameHeight: Int,
        sideToMove: FenPosition.Side,
        confidenceThreshold: Float,
        orientationMode: OrientationMode,
        ignoreRegions: List<BoardIgnoreRegion>
    ): ScanCandidateResult? {
        val boxes = firstLookBoxes(gray)
        val reads = readAll(gray, boxes, ignoreRegions)
        val first = mostConfident(reads)
        if (first != null &&
            first.prediction.minConfidence >= confidenceThreshold &&
            RecognitionPostProcessor.hasOneKingPerSide(first.prediction.placement) &&
            BoardDetector.boardness(gray, first.corners) >= SETTLED_BOARDNESS &&
            !RecognitionPostProcessor.isBoardClipped(first.corners, frameWidth, frameHeight)
        ) {
            val result = RecognitionPostProcessor.buildRecognitionResult(
                prediction = first.prediction,
                corners = first.corners,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                contested = false,
                sideToMove = sideToMove,
                confidenceThreshold = confidenceThreshold,
                orientationMode = orientationMode,
                unreliableVisualSquares = first.unreliableVisualSquares
            )
            return ScanCandidateResult(
                result = result,
                isSingleKingInvariantMet = RecognitionPostProcessor.hasOneKingPerSide(result.placement)
            )
        }

        val blurredBoxes = BoardDetector.findBlurredBoardCandidates(gray, boxes)
        if (blurredBoxes.isNotEmpty()) {
            reads.addAll(readAll(gray, blurredBoxes, ignoreRegions))
        }

        val best = mostConfident(reads) ?: return null
        val contested = reads.any { other ->
            other.prediction.placement != best.prediction.placement &&
                other.prediction.meanConfidence >= best.prediction.meanConfidence - CONTEST_MARGIN
        }
        val result = RecognitionPostProcessor.buildRecognitionResult(
            prediction = best.prediction,
            corners = best.corners,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            contested = contested,
            sideToMove = sideToMove,
            confidenceThreshold = confidenceThreshold,
            orientationMode = orientationMode,
            unreliableVisualSquares = best.unreliableVisualSquares
        )
        return ScanCandidateResult(
            result = result,
            isSingleKingInvariantMet = RecognitionPostProcessor.hasOneKingPerSide(result.placement)
        )
    }

    private fun firstLookBoxes(gray: GrayImage): List<BoardCorners> {
        val corners = BoardDetector.findChessboardCorners(gray) ?: return emptyList()
        val snapped = BoardDetector.snapCorners(gray, corners)
        return if (snapped == corners) listOf(corners) else listOf(corners, snapped)
    }

    private fun readAll(
        gray: GrayImage,
        boxes: List<BoardCorners>,
        ignoreRegions: List<BoardIgnoreRegion>
    ): MutableList<CandidateRead> {
        val reads = ArrayList<CandidateRead>(boxes.size)
        for (corners in boxes) {
            if (corners.width <= 0 || corners.height <= 0) continue
            val painted = BoardIgnoreRegionPainter.paintIgnoreRegions(gray, corners, ignoreRegions)
            val tiles = TileExtractor.extractTiles(painted.image, corners)
            val probs = classifier.classifyTiles(tiles)
            val prediction = RecognitionPostProcessor.probsToTilePrediction(probs)
            reads.add(
                CandidateRead(
                    prediction = prediction,
                    corners = corners,
                    unreliableVisualSquares = painted.unreliableVisualSquares
                )
            )
        }
        return reads
    }

    private fun mostConfident(reads: List<CandidateRead>): CandidateRead? {
        var best: CandidateRead? = null
        for (r in reads) {
            if (best == null || r.prediction.meanConfidence > best.prediction.meanConfidence) {
                best = r
            }
        }
        return best
    }

    private fun maskRegion(gray: GrayImage, box: BoardCorners): GrayImage {
        val masked = gray.data.copyOf()
        val x0 = max(0, floor(box.x0.toDouble()).toInt())
        val y0 = max(0, floor(box.y0.toDouble()).toInt())
        val x1 = min(gray.width, ceil(box.x1.toDouble()).toInt())
        val y1 = min(gray.height, ceil(box.y1.toDouble()).toInt())
        for (y in y0 until y1) {
            val rowOffset = y * gray.width
            masked.fill(128f, rowOffset + x0, rowOffset + x1)
        }
        return GrayImage(masked, gray.width, gray.height)
    }

    companion object {
        private const val MAX_SCAN_PASSES = 3
        private const val SETTLED_BOARDNESS = 0.8f
        private const val MIN_LOCKED_BOARDNESS = BoardDetector.MIN_BOARDNESS
        private const val MIN_LOCKED_BOARD_PX = 48
        private const val CONTEST_MARGIN = 0.03f

        fun create(context: Context): ChessBoardRecognizer {
            return ChessBoardRecognizer(classifier = OnnxTileClassifier.fromAssets(context))
        }
    }
}
