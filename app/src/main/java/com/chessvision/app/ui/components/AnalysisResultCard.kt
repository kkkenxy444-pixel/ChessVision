package com.chessvision.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.FenPosition
import com.chessvision.app.engine.EngineAnalysis
import com.chessvision.app.recognition.RecognitionIssue
import com.chessvision.app.recognition.RecognitionResult
import com.chessvision.app.ui.theme.BorderSubtle
import com.chessvision.app.ui.theme.PrimaryAccent
import com.chessvision.app.ui.theme.StatusInitializing
import com.chessvision.app.ui.theme.StatusOffline
import com.chessvision.app.ui.theme.SurfaceDark
import com.chessvision.app.ui.theme.TextSecondary

/**
 * Displays the active FEN, offline board recognition metrics/warnings, and local Stockfish analysis.
 */
@Composable
fun AnalysisResultCard(
    activeFen: FenPosition,
    isSamplePosition: Boolean,
    hasManualEdits: Boolean,
    recognitionResult: RecognitionResult?,
    analysis: EngineAnalysis?,
    isAnalyzing: Boolean,
    errorMessage: String?,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = SurfaceDark,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when {
                        recognitionResult != null && hasManualEdits ->
                            "Recognized + Manually Edited"
                        recognitionResult != null ->
                            "Recognized Position (Offline ONNX)"
                        hasManualEdits ->
                            "Manually Edited Position"
                        isSamplePosition ->
                            "Sample FEN (test data — not from screen recognition)"
                        else ->
                            "Current FEN"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )

                if (recognitionResult != null) {
                    val badgeColor = when {
                        !recognitionResult.plausible -> StatusOffline
                        recognitionResult.needsReview -> StatusInitializing
                        else -> PrimaryAccent
                    }
                    val badgeText = when {
                        !recognitionResult.plausible -> "Implausible"
                        recognitionResult.needsReview -> "Needs Review"
                        else -> "Reliable"
                    }
                    StatusChip(label = badgeText, dotColor = badgeColor)
                }
            }

            Text(
                text = activeFen.value,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (recognitionResult != null) {
                val orientText = if (recognitionResult.orientation == BoardOrientation.WHITE_BOTTOM) {
                    "White Bottom"
                } else {
                    "Black Bottom"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MetricColumn(
                        label = "Mean Conf",
                        value = "${(recognitionResult.meanConfidence * 100f).toInt()}%"
                    )
                    MetricColumn(
                        label = "Min Conf",
                        value = "${(recognitionResult.minConfidence * 100f).toInt()}%"
                    )
                    MetricColumn(
                        label = "Orientation",
                        value = orientText
                    )
                }

                if (recognitionResult.validationIssues.isNotEmpty()) {
                    val issueText = recognitionResult.validationIssues.joinToString(" • ") { issue ->
                        when (issue) {
                            RecognitionIssue.LOW_CONFIDENCE -> "Low confidence square(s)"
                            RecognitionIssue.CONTESTED_ALIGNMENT -> "Ambiguous grid alignment"
                            RecognitionIssue.CLIPPED_BOARD -> "Board partially cropped"
                            RecognitionIssue.EMPTY_BOARD -> "Board is empty"
                            RecognitionIssue.MISSING_OR_EXTRA_KING -> "Missing/extra king"
                            RecognitionIssue.PAWN_ON_BACK_RANK -> "Pawn on back rank"
                            RecognitionIssue.EXCESSIVE_PIECES -> "Too many pieces"
                        }
                    }
                    Text(
                        text = issueText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!recognitionResult.plausible) StatusOffline else StatusInitializing
                    )
                }
            }

            HorizontalDivider(color = BorderSubtle)

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (analysis != null) {
                val sideLabel = if (analysis.sideToMove == FenPosition.Side.WHITE) "White" else "Black"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MetricColumn(label = "Best Move", value = analysis.bestMove)
                    MetricColumn(
                        label = "Eval ($sideLabel)",
                        value = analysis.score?.format() ?: "--"
                    )
                    MetricColumn(
                        label = if (isAnalyzing) "Depth (Live)" else "Depth",
                        value = analysis.depth.toString()
                    )
                }
                if (analysis.pv.isNotEmpty()) {
                    Text(
                        text = "PV: ${analysis.pv.take(8).joinToString(" ")}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else if (isAnalyzing) {
                Text(
                    text = "Analyzing position with local Stockfish...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = PrimaryAccent
                )
            } else {
                Text(
                    text = "Tap Analyze Position to evaluate with local Stockfish.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }
    }
}

@Composable
private fun MetricColumn(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
