package com.chessvision.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chessvision.app.core.BoardArrowGeometry
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.core.BoardRectF
import com.chessvision.app.core.SquareContent
import com.chessvision.app.overlay.OverlayArrowPolygonBuilder
import com.chessvision.app.ui.theme.BoardDarkSquare
import com.chessvision.app.ui.theme.BoardLightSquare
import com.chessvision.app.ui.theme.BorderSubtle
import com.chessvision.app.ui.theme.PrimaryAccent
import com.chessvision.app.ui.theme.StatusInitializing
import com.chessvision.app.ui.theme.SurfaceDark
import com.chessvision.app.ui.theme.SurfaceVariantDark
import com.chessvision.app.ui.theme.TextSecondary

private val ManualEditAccent = Color(0xFF38BDF8)

private val WHITE_EDITOR_PIECES = listOf(
    SquareContent.WHITE_KING,
    SquareContent.WHITE_QUEEN,
    SquareContent.WHITE_ROOK,
    SquareContent.WHITE_BISHOP,
    SquareContent.WHITE_KNIGHT,
    SquareContent.WHITE_PAWN
)

private val BLACK_EDITOR_PIECES = listOf(
    SquareContent.BLACK_KING,
    SquareContent.BLACK_QUEEN,
    SquareContent.BLACK_ROOK,
    SquareContent.BLACK_BISHOP,
    SquareContent.BLACK_KNIGHT,
    SquareContent.BLACK_PAWN
)

/**
 * Interactive 8x8 chessboard displaying recognized, edited, or sample squares,
 * low-confidence and manual-edit highlights, Stockfish best-move arrow and square indicators,
 * orientation coordinates (a–h / 1–8), and tap-to-inspect/edit support.
 */
@Composable
fun InteractiveChessBoard(
    squares: List<SquareContent>,
    squareConfidences: FloatArray?,
    manualOverrideMask: BooleanArray?,
    confidenceThreshold: Float,
    orientation: BoardOrientation,
    selectedSquareIndex: Int?,
    bestMove: String?,
    onSquareClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val parsedBestMove = BoardArrowGeometry.parseUciMove(bestMove)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f),
        shape = RoundedCornerShape(12.dp),
        color = SurfaceDark,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                for (visualRow in 0 until 8) {
                    val rank = if (orientation == BoardOrientation.WHITE_BOTTOM) 7 - visualRow else visualRow
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        for (visualCol in 0 until 8) {
                            val file = if (orientation == BoardOrientation.WHITE_BOTTOM) visualCol else 7 - visualCol
                            val squareIdx = rank * 8 + file
                            val piece = squares.getOrElse(squareIdx) { SquareContent.EMPTY }
                            val isManual = manualOverrideMask?.getOrNull(squareIdx) == true
                            val confidence = if (isManual) null else squareConfidences?.getOrNull(squareIdx)
                            val isLight = (rank + file) % 2 == 1
                            val isSelected = selectedSquareIndex == squareIdx
                            val isLowConfidence = !isManual &&
                                confidence != null &&
                                confidence >= 0f &&
                                confidence < confidenceThreshold
                            val isBestMoveSquare = parsedBestMove != null &&
                                (squareIdx == parsedBestMove.fromIndex || squareIdx == parsedBestMove.toIndex)

                            val baseColor = if (isLight) BoardLightSquare else BoardDarkSquare
                            val bgColor = if (isBestMoveSquare) {
                                blendTint(baseColor, PrimaryAccent, 0.24f)
                            } else {
                                baseColor
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .background(bgColor)
                                    .then(
                                        when {
                                            isSelected -> Modifier.border(2.dp, PrimaryAccent)
                                            isManual -> Modifier.border(1.5.dp, ManualEditAccent)
                                            isLowConfidence -> Modifier.border(1.5.dp, StatusInitializing)
                                            else -> Modifier
                                        }
                                    )
                                    .clickable { onSquareClick(squareIdx) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (visualCol == 0) {
                                    Text(
                                        text = ('1' + rank).toString(),
                                        fontSize = 9.sp,
                                        color = TextSecondary.copy(alpha = 0.85f),
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(start = 2.dp, top = 1.dp)
                                    )
                                }
                                if (visualRow == 7) {
                                    Text(
                                        text = ('a' + file).toString(),
                                        fontSize = 9.sp,
                                        color = TextSecondary.copy(alpha = 0.85f),
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(end = 2.dp, bottom = 1.dp)
                                    )
                                }

                                if (piece.isPiece) {
                                    PieceGlyph(piece = piece)
                                }
                            }
                        }
                    }
                }
            }

            if (parsedBestMove != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val boardRect = BoardRectF(0f, 0f, size.width, size.height)
                    val vertices = OverlayArrowPolygonBuilder.buildForMove(
                        move = parsedBestMove,
                        orientation = orientation,
                        boardRect = boardRect
                    )
                    if (vertices.isNotEmpty()) {
                        val arrowPath = Path().apply {
                            moveTo(vertices[0].x, vertices[0].y)
                            for (i in 1 until vertices.size) {
                                lineTo(vertices[i].x, vertices[i].y)
                            }
                            close()
                        }
                        drawPath(
                            path = arrowPath,
                            color = PrimaryAccent.copy(alpha = 0.72f),
                            style = Fill
                        )
                        drawPath(
                            path = arrowPath,
                            color = Color(0xFF052E16).copy(alpha = 0.55f),
                            style = Stroke(width = 1.5.dp.toPx())
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PieceGlyph(piece: SquareContent) {
    val glyph = unicodeGlyphFor(piece)
    val textColor = if (piece.isWhite) Color(0xFFF8FAFC) else Color(0xFF0B0F17)
    val shadowColor = if (piece.isWhite) Color(0xCC090D12) else Color(0xAA94A3B8)

    Text(
        text = glyph,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        softWrap = false,
        maxLines = 1,
        style = MaterialTheme.typography.headlineSmall.copy(
            color = textColor,
            shadow = Shadow(
                color = shadowColor,
                offset = Offset(0f, 0f),
                blurRadius = 3f
            )
        )
    )
}

@Composable
fun SelectedSquareInspector(
    squareIndex: Int,
    piece: SquareContent,
    confidence: Float?,
    isManuallyEdited: Boolean,
    confidenceThreshold: Float,
    modifier: Modifier = Modifier
) {
    val coord = SquareContent.algebraicSquare(squareIndex)
    val pieceLabel = readablePieceName(piece)
    val confText = when {
        isManuallyEdited -> "Edited manually (not model)"
        confidence != null && confidence >= 0f -> "Confidence: ${(confidence * 100f).toInt()}%"
        else -> "Sample board"
    }
    val isLow = !isManuallyEdited && confidence != null && confidence >= 0f && confidence < confidenceThreshold
    val borderColor = when {
        isManuallyEdited -> ManualEditAccent
        isLow -> StatusInitializing
        else -> BorderSubtle
    }
    val badgeColor = when {
        isManuallyEdited -> ManualEditAccent
        isLow -> StatusInitializing
        else -> PrimaryAccent
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(SurfaceDark)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${coord.uppercase()}: $pieceLabel",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = confText,
                style = MaterialTheme.typography.labelMedium,
                color = badgeColor
            )
        }
    }
}

/**
 * Compact per-square manual piece editor displayed when a square is selected.
 */
@Composable
fun SquareEditorPanel(
    squareIndex: Int,
    currentContent: SquareContent,
    onSelectContent: (SquareContent) -> Unit,
    modifier: Modifier = Modifier
) {
    val coord = SquareContent.algebraicSquare(squareIndex).uppercase()

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = SurfaceDark,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Edit Square $coord",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary
                )
                OutlinedButton(
                    onClick = { onSelectContent(SquareContent.EMPTY) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp),
                    shape = RoundedCornerShape(6.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (currentContent == SquareContent.EMPTY) {
                            SurfaceVariantDark
                        } else {
                            Color.Transparent
                        }
                    )
                ) {
                    Text("Empty", style = MaterialTheme.typography.labelSmall)
                }
            }

            EditorPieceRow(
                label = "White",
                pieces = WHITE_EDITOR_PIECES,
                currentContent = currentContent,
                onSelectContent = onSelectContent
            )
            EditorPieceRow(
                label = "Black",
                pieces = BLACK_EDITOR_PIECES,
                currentContent = currentContent,
                onSelectContent = onSelectContent
            )
        }
    }
}

@Composable
private fun EditorPieceRow(
    label: String,
    pieces: List<SquareContent>,
    currentContent: SquareContent,
    onSelectContent: (SquareContent) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
            modifier = Modifier.padding(end = 4.dp)
        )
        pieces.forEach { option ->
            val selected = option == currentContent
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (selected) PrimaryAccent.copy(alpha = 0.22f) else SurfaceVariantDark)
                    .border(
                        width = 1.dp,
                        color = if (selected) PrimaryAccent else BorderSubtle,
                        shape = RoundedCornerShape(6.dp)
                    )
                    .clickable { onSelectContent(option) },
                contentAlignment = Alignment.Center
            ) {
                PieceGlyph(piece = option)
            }
        }
    }
}

private fun unicodeGlyphFor(piece: SquareContent): String = when (piece) {
    SquareContent.WHITE_KING, SquareContent.BLACK_KING -> "\u265A"
    SquareContent.WHITE_QUEEN, SquareContent.BLACK_QUEEN -> "\u265B"
    SquareContent.WHITE_ROOK, SquareContent.BLACK_ROOK -> "\u265C"
    SquareContent.WHITE_BISHOP, SquareContent.BLACK_BISHOP -> "\u265D"
    SquareContent.WHITE_KNIGHT, SquareContent.BLACK_KNIGHT -> "\u265E"
    SquareContent.WHITE_PAWN, SquareContent.BLACK_PAWN -> "\u265F"
    SquareContent.EMPTY -> ""
}

private fun readablePieceName(piece: SquareContent): String = when (piece) {
    SquareContent.EMPTY -> "Empty Square"
    SquareContent.WHITE_KING -> "White King"
    SquareContent.WHITE_QUEEN -> "White Queen"
    SquareContent.WHITE_ROOK -> "White Rook"
    SquareContent.WHITE_BISHOP -> "White Bishop"
    SquareContent.WHITE_KNIGHT -> "White Knight"
    SquareContent.WHITE_PAWN -> "White Pawn"
    SquareContent.BLACK_KING -> "Black King"
    SquareContent.BLACK_QUEEN -> "Black Queen"
    SquareContent.BLACK_ROOK -> "Black Rook"
    SquareContent.BLACK_BISHOP -> "Black Bishop"
    SquareContent.BLACK_KNIGHT -> "Black Knight"
    SquareContent.BLACK_PAWN -> "Black Pawn"
}

private fun blendTint(base: Color, tint: Color, alpha: Float): Color {
    val inv = 1f - alpha
    return Color(
        red = base.red * inv + tint.red * alpha,
        green = base.green * inv + tint.green * alpha,
        blue = base.blue * inv + tint.blue * alpha,
        alpha = 1f
    )
}
