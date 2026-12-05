package com.chessvision.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.ui.theme.BorderSubtle
import com.chessvision.app.ui.theme.PrimaryAccent
import com.chessvision.app.ui.theme.StatusInitializing
import com.chessvision.app.ui.theme.StatusOffline
import com.chessvision.app.ui.theme.SurfaceDark

/**
 * Pill badge displaying the current local chess engine status.
 */
@Composable
fun EngineStatusBadge(
    status: EngineStatus,
    modifier: Modifier = Modifier
) {
    val dotColor = when (status) {
        EngineStatus.OFFLINE -> StatusOffline
        EngineStatus.INITIALIZING -> StatusInitializing
        EngineStatus.READY -> PrimaryAccent
        EngineStatus.ERROR -> StatusOffline
    }
    val label = when (status) {
        EngineStatus.OFFLINE -> "Engine Offline"
        EngineStatus.INITIALIZING -> "Engine Initializing"
        EngineStatus.READY -> "Engine Ready"
        EngineStatus.ERROR -> "Engine Error"
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = SurfaceDark,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
