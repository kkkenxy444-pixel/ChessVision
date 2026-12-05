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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chessvision.app.capture.CaptureState
import com.chessvision.app.engine.EngineStatus
import com.chessvision.app.ui.theme.BorderSubtle
import com.chessvision.app.ui.theme.PrimaryAccent
import com.chessvision.app.ui.theme.StatusInitializing
import com.chessvision.app.ui.theme.StatusOffline
import com.chessvision.app.ui.theme.SurfaceDark
import com.chessvision.app.ui.theme.TextSecondary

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
    StatusChip(label = label, dotColor = dotColor, modifier = modifier)
}

/**
 * Pill badge displaying Android MediaProjection capture state.
 */
@Composable
fun CaptureStatusBadge(
    state: CaptureState,
    modifier: Modifier = Modifier
) {
    val dotColor = when (state) {
        CaptureState.IDLE -> TextSecondary
        CaptureState.REQUESTING_PERMISSION, CaptureState.STARTING -> StatusInitializing
        CaptureState.ACTIVE -> PrimaryAccent
        CaptureState.STOPPED_BY_SYSTEM, CaptureState.ERROR -> StatusOffline
    }
    val label = when (state) {
        CaptureState.IDLE -> "Capture Idle"
        CaptureState.REQUESTING_PERMISSION -> "Permission Pending"
        CaptureState.STARTING -> "Capture Starting"
        CaptureState.ACTIVE -> "Capture Active"
        CaptureState.STOPPED_BY_SYSTEM -> "Stopped by System"
        CaptureState.ERROR -> "Capture Error"
    }
    StatusChip(label = label, dotColor = dotColor, modifier = modifier)
}

@Composable
fun StatusChip(
    label: String,
    dotColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = SurfaceDark,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
