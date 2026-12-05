package com.chessvision.app.recognition

import android.content.Context
import android.graphics.Bitmap
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.OrientationMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Contract for offline chessboard recognition from in-memory frames or grayscale buffers.
 */
interface BoardRecognizer : AutoCloseable {
    fun isReady(): Boolean

    suspend fun recognize(
        bitmap: Bitmap,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
        confidenceThreshold: Float = RecognitionPostProcessor.CONFIDENCE_FLOOR,
        orientationMode: OrientationMode = OrientationMode.AUTO
    ): RecognitionResult?

    suspend fun recognizeGray(
        gray: GrayImage,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
        confidenceThreshold: Float = RecognitionPostProcessor.CONFIDENCE_FLOOR,
        orientationMode: OrientationMode = OrientationMode.AUTO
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
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default
) : BoardRecognizer {

    private data class CandidateRead(
        val prediction: TilePrediction,
        val corners: BoardCorners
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
        orientationMode: OrientationMode
    ): RecognitionResult? = withContext(computeDispatcher) {
        val gray = BitmapConverter.toGrayImage(bitmap)
        recognizeGrayInternal(gray, sideToMove, confidenceThreshold, orientationMode)
    }

    override suspend fun recognizeGray(
        gray: GrayImage,
        sideToMove: FenPosition.Side,
        confidenceThreshold: Float,
        orientationMode: OrientationMode
    ): RecognitionResult? = withContext(computeDispatcher) {
        recognizeGrayInternal(gray, sideToMove, confidenceThreshold, orientationMode)
    }

    override fun close() {
        classifier.close()
    }

    private fun recognizeGrayInternal(
        gray: GrayImage,
        sideToMove: FenPosition.Side,
        confidenceThreshold: Float,
        orientationMode: OrientationMode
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
                orientationMode = orientationMode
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
        orientationMode: OrientationMode
    ): ScanCandidateResult? {
        val boxes = firstLookBoxes(gray)
        val reads = readAll(gray, boxes)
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
                orientationMode = orientationMode
            )
            return ScanCandidateResult(
                result = result,
                isSingleKingInvariantMet = RecognitionPostProcessor.hasOneKingPerSide(result.placement)
            )
        }

        val blurredBoxes = BoardDetector.findBlurredBoardCandidates(gray, boxes)
        if (blurredBoxes.isNotEmpty()) {
            reads.addAll(readAll(gray, blurredBoxes))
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
            orientationMode = orientationMode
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

    private fun readAll(gray: GrayImage, boxes: List<BoardCorners>): MutableList<CandidateRead> {
        val reads = ArrayList<CandidateRead>(boxes.size)
        for (corners in boxes) {
            if (corners.width <= 0 || corners.height <= 0) continue
            val tiles = TileExtractor.extractTiles(gray, corners)
            val probs = classifier.classifyTiles(tiles)
            val prediction = RecognitionPostProcessor.probsToTilePrediction(probs)
            reads.add(CandidateRead(prediction = prediction, corners = corners))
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
        private const val CONTEST_MARGIN = 0.03f

        fun create(context: Context): ChessBoardRecognizer {
            return ChessBoardRecognizer(classifier = OnnxTileClassifier.fromAssets(context))
        }
    }
}
