package com.chessvision.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.chessvision.app.ui.theme.BoardDarkSquare
import com.chessvision.app.ui.theme.BoardLightSquare
import com.chessvision.app.ui.theme.BorderSubtle
import com.chessvision.app.ui.theme.SurfaceDark

private const val BOARD_SIZE = 8

/**
 * Responsive 8x8 empty chessboard placeholder rendered on a square Canvas.
 */
@Composable
fun ChessBoardPlaceholder(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f),
        shape = RoundedCornerShape(12.dp),
        color = SurfaceDark,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val squareSize = size.width / BOARD_SIZE
            for (row in 0 until BOARD_SIZE) {
                for (col in 0 until BOARD_SIZE) {
                    val isLightSquare = (row + col) % 2 == 0
                    drawRect(
                        color = if (isLightSquare) BoardLightSquare else BoardDarkSquare,
                        topLeft = Offset(col * squareSize, row * squareSize),
                        size = Size(squareSize, squareSize)
                    )
                }
            }
        }
    }
}
