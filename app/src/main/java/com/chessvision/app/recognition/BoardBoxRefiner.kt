package com.chessvision.app.recognition

import com.chessvision.app.core.BoardIgnoreRegion
import com.chessvision.app.core.FenPosition
import com.chessvision.app.core.OrientationMode
import kotlin.math.abs

/**
 * Output of [BoardBoxRefiner.refine], bundling the best [RecognitionResult] found within the time
 * budget alongside its [BoxRefinementReport].
 */
data class BoxRefinementResult(
    val result: RecognitionResult?,
    val report: BoxRefinementReport
)

/**
 * Local ONNX-confidence-guided bounding-box refiner:
 * - Stage 1 evaluates up to 27 candidates around `initialCorners`:
 *   `dx ∈ {-4, 0, +4}`, `dy ∈ {-4, 0, +4}`, `sizeDelta ∈ {-6, 0, +6}` (ordered closest-first).
 * - Stage 2 optionally evaluates up to 8 finer offsets (`±2 px` around the Stage 1 winner)
 *   while remaining inside the total time budget ([DEFAULT_TIME_BUDGET_MS] = 700 ms).
 * - Every candidate paints [ignoreRegions] on a copy of [gray] before [TileExtractor.extractTiles].
 * - Candidate preference: `plausible == true` first, then highest `meanConfidence`.
 */
object BoardBoxRefiner {

    const val CLEAN_MEAN_CONFIDENCE = 0.93f
    const val DEFAULT_TIME_BUDGET_MS = 700L
    private const val MIN_CANDIDATE_BOARD_PX = 48

    private val STAGE1_SHIFTS = intArrayOf(0, -4, 4)
    private val STAGE1_SIZE_DELTAS = intArrayOf(0, -6, 6)
    private val STAGE2_SHIFTS = intArrayOf(-2, 0, 2)

    private data class CandidateOffset(
        val dx: Int,
        val dy: Int,
        val dSize: Int
    )

    private val STAGE1_OFFSETS: List<CandidateOffset> = buildList {
        for (dSize in STAGE1_SIZE_DELTAS) {
            for (dy in STAGE1_SHIFTS) {
                for (dx in STAGE1_SHIFTS) {
                    add(CandidateOffset(dx, dy, dSize))
                }
            }
        }
    }.sortedWith(
        compareBy<CandidateOffset> { abs(it.dSize) + abs(it.dx) + abs(it.dy) }
            .thenBy { abs(it.dSize) }
            .thenBy { abs(it.dx) + abs(it.dy) }
    )

    private val STAGE2_DELTAS: List<Pair<Int, Int>> = buildList {
        for (dy in STAGE2_SHIFTS) {
            for (dx in STAGE2_SHIFTS) {
                if (dx == 0 && dy == 0) continue
                add(dx to dy)
            }
        }
    }.sortedBy { abs(it.first) + abs(it.second) }

    fun shouldRefine(
        result: RecognitionResult,
        confidenceThreshold: Float
    ): Boolean {
        return result.minConfidence < confidenceThreshold ||
            result.meanConfidence < CLEAN_MEAN_CONFIDENCE ||
            RecognitionIssue.CONTESTED_ALIGNMENT in result.validationIssues ||
            !result.plausible
    }

    fun applyOffset(base: BoardCorners, dx: Int, dy: Int, sizeDelta: Int): BoardCorners {
        val halfDelta = sizeDelta / 2
        return BoardCorners(
            x0 = base.x0 + dx - halfDelta,
            y0 = base.y0 + dy - halfDelta,
            x1 = base.x1 + dx + halfDelta,
            y1 = base.y1 + dy + halfDelta
        )
    }

    fun isBetter(candidate: RecognitionResult, currentBest: RecognitionResult): Boolean {
        if (candidate.plausible != currentBest.plausible) {
            return candidate.plausible
        }
        return candidate.meanConfidence > currentBest.meanConfidence
    }

    fun refine(
        gray: GrayImage,
        initialCorners: BoardCorners,
        initialResult: RecognitionResult?,
        classifier: TileClassifier,
        sideToMove: FenPosition.Side = FenPosition.Side.WHITE,
        confidenceThreshold: Float = RecognitionPostProcessor.CONFIDENCE_FLOOR,
        orientationMode: OrientationMode = OrientationMode.AUTO,
        ignoreRegions: List<BoardIgnoreRegion> = emptyList(),
        timeBudgetMs: Long = DEFAULT_TIME_BUDGET_MS,
        enableStageTwo: Boolean = true,
        clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
    ): BoxRefinementResult {
        val startMs = clockMs()
        val budget = timeBudgetMs.coerceAtLeast(1L)

        var bestResult: RecognitionResult? = initialResult
        var bestDx = 0
        var bestDy = 0
        var bestSizeDelta = 0
        var meanBefore = initialResult?.meanConfidence ?: 0f
        var candidatesEvaluated = 0
        var timedOut = false
        val visited = HashSet<BoardCorners>(40)

        fun evaluate(dx: Int, dy: Int, dSize: Int): Boolean {
            if (clockMs() - startMs >= budget) {
                timedOut = true
                return false
            }
            val candidateBox = applyOffset(initialCorners, dx, dy, dSize)
            if (candidateBox.width < MIN_CANDIDATE_BOARD_PX ||
                candidateBox.height < MIN_CANDIDATE_BOARD_PX
            ) {
                return true
            }
            if (!visited.add(candidateBox)) {
                return true
            }

            val painted = BoardIgnoreRegionPainter.paintIgnoreRegions(
                gray = gray,
                corners = candidateBox,
                ignoreRegions = ignoreRegions
            )
            val tiles = TileExtractor.extractTiles(painted.image, candidateBox)
            val probs = classifier.classifyTiles(tiles)
            val prediction = RecognitionPostProcessor.probsToTilePrediction(probs)
            val candidateResult = RecognitionPostProcessor.buildRecognitionResult(
                prediction = prediction,
                corners = candidateBox,
                frameWidth = gray.width,
                frameHeight = gray.height,
                contested = false,
                sideToMove = sideToMove,
                confidenceThreshold = confidenceThreshold,
                orientationMode = orientationMode,
                unreliableVisualSquares = painted.unreliableVisualSquares
            )
            candidatesEvaluated++

            if (dx == 0 && dy == 0 && dSize == 0 && initialResult == null) {
                meanBefore = candidateResult.meanConfidence
            }

            val currentBest = bestResult
            if (currentBest == null || isBetter(candidateResult, currentBest)) {
                bestResult = candidateResult
                bestDx = dx
                bestDy = dy
                bestSizeDelta = dSize
            }
            return true
        }

        if (initialResult != null) {
            visited.add(initialCorners)
        }

        // Stage 1: up to 27 candidates (dx, dy in {-4, 0, +4}, sizeDelta in {-6, 0, +6})
        for (offset in STAGE1_OFFSETS) {
            if (!evaluate(offset.dx, offset.dy, offset.dSize)) {
                break
            }
        }

        // Stage 2: optional ±2 px fine pass around Stage 1 winner while inside budget
        if (enableStageTwo && !timedOut && bestResult != null) {
            val stage1Dx = bestDx
            val stage1Dy = bestDy
            val stage1Size = bestSizeDelta
            for ((stepX, stepY) in STAGE2_DELTAS) {
                if (!evaluate(stage1Dx + stepX, stage1Dy + stepY, stage1Size)) {
                    break
                }
            }
        }

        val durationMs = (clockMs() - startMs).coerceAtLeast(0L)
        val finalResult = bestResult
        return BoxRefinementResult(
            result = finalResult,
            report = BoxRefinementReport(
                used = true,
                offsetX = bestDx,
                offsetY = bestDy,
                sizeDelta = bestSizeDelta,
                meanBefore = meanBefore,
                meanAfter = finalResult?.meanConfidence ?: meanBefore,
                candidatesEvaluated = candidatesEvaluated,
                durationMs = durationMs,
                timedOut = timedOut
            )
        )
    }
}
