package com.chessvision.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chessvision.app.book.OpeningBook
import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.CpuUsageMode
import com.chessvision.app.core.OrientationMode
import kotlin.math.roundToInt

/**
 * Local settings dialog controlling capture cadence, confidence floor, Stockfish parameters,
 * orientation mode, and CPU throttling.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsDialog(
    settings: AppSettings,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onResetDefaults: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Recognition Interval
                SettingSlider(
                    title = "Recognition Interval",
                    valueLabel = "${settings.recognitionIntervalMs} ms (effective ${settings.effectiveIntervalMs} ms)",
                    value = settings.recognitionIntervalMs.toFloat(),
                    valueRange = AppSettings.MIN_INTERVAL_MS.toFloat()..AppSettings.MAX_INTERVAL_MS.toFloat(),
                    steps = 12,
                    onValueChange = { raw ->
                        val snapped = ((raw / 200f).roundToInt() * 200L)
                        onUpdateSettings { it.copy(recognitionIntervalMs = snapped) }
                    }
                )

                // Confidence Threshold
                SettingSlider(
                    title = "Confidence Threshold",
                    valueLabel = "${(settings.confidenceThreshold * 100f).roundToInt()}%",
                    value = settings.confidenceThreshold,
                    valueRange = AppSettings.MIN_CONFIDENCE_THRESHOLD..AppSettings.MAX_CONFIDENCE_THRESHOLD,
                    steps = 8,
                    onValueChange = { raw ->
                        val snapped = (raw * 20f).roundToInt() / 20f
                        onUpdateSettings { it.copy(confidenceThreshold = snapped) }
                    }
                )

                // Engine Depth
                SettingSlider(
                    title = "Stockfish Depth",
                    valueLabel = "Depth ${settings.engineDepth}",
                    value = settings.engineDepth.toFloat(),
                    valueRange = AppSettings.MIN_ENGINE_DEPTH.toFloat()..AppSettings.MAX_ENGINE_DEPTH.toFloat(),
                    steps = AppSettings.MAX_ENGINE_DEPTH - AppSettings.MIN_ENGINE_DEPTH - 1,
                    onValueChange = { raw ->
                        onUpdateSettings { it.copy(engineDepth = raw.roundToInt()) }
                    }
                )

                // Engine Move Time Limit
                SettingSlider(
                    title = "Batas waktu mikir",
                    valueLabel = "${settings.engineMoveTimeMs} ms",
                    value = settings.engineMoveTimeMs.toFloat(),
                    valueRange = AppSettings.MIN_ENGINE_MOVETIME_MS.toFloat()..AppSettings.MAX_ENGINE_MOVETIME_MS.toFloat(),
                    steps = 17,
                    onValueChange = { raw ->
                        val snapped = ((raw / 500f).roundToInt() * 500L)
                        onUpdateSettings { it.copy(engineMoveTimeMs = snapped) }
                    }
                )

                // Engine Threads
                Text(
                    text = "Stockfish Threads",
                    style = MaterialTheme.typography.labelLarge
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (threads in AppSettings.MIN_ENGINE_THREADS..AppSettings.MAX_ENGINE_THREADS) {
                        FilterChip(
                            selected = settings.engineThreads == threads,
                            onClick = { onUpdateSettings { it.copy(engineThreads = threads) } },
                            label = { Text("$threads") }
                        )
                    }
                }

                // Board Orientation Mode
                Text(
                    text = "Board Orientation",
                    style = MaterialTheme.typography.labelLarge
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OrientationMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.orientationMode == mode,
                            onClick = { onUpdateSettings { it.copy(orientationMode = mode) } },
                            label = { Text(mode.label) }
                        )
                    }
                }

                // CPU Usage Preset
                Text(
                    text = "CPU Usage",
                    style = MaterialTheme.typography.labelLarge
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CpuUsageMode.entries.forEach { cpuMode ->
                        FilterChip(
                            selected = settings.cpuUsageMode == cpuMode,
                            onClick = { onUpdateSettings { it.copy(cpuUsageMode = cpuMode) } },
                            label = { Text(cpuMode.label) }
                        )
                    }
                }

                // Debug Capture Toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Simpan frame debug",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text(
                            text = "Simpan PNG & log ke folder debug saat deteksi ditolak",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.saveDebugFrames,
                        onCheckedChange = { enabled ->
                            onUpdateSettings { it.copy(saveDebugFrames = enabled) }
                        }
                    )
                }

                // Auto Re-analysis Toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Auto analisis ulang",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text(
                            text = "Analisa ulang otomatis saat posisi papan berubah",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.autoReanalysisEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateSettings { it.copy(autoReanalysisEnabled = enabled) }
                        }
                    )
                }

                // Auto Re-analysis Interval
                SettingSlider(
                    title = "Interval auto analisis",
                    valueLabel = "${settings.autoReanalysisIntervalMs} ms",
                    value = settings.autoReanalysisIntervalMs.toFloat(),
                    valueRange = AppSettings.MIN_AUTO_REANALYSIS_INTERVAL_MS.toFloat()..
                        AppSettings.MAX_AUTO_REANALYSIS_INTERVAL_MS.toFloat(),
                    steps = 41,
                    onValueChange = { raw ->
                        val snapped = ((raw / 100f).roundToInt() * 100L)
                        onUpdateSettings { it.copy(autoReanalysisIntervalMs = snapped) }
                    }
                )

                // Opening Book Toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Opening book",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text(
                            text = "Tampilkan langkah opening paling sering dimainkan",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.openingBookEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateSettings { it.copy(openingBookEnabled = enabled) }
                        }
                    )
                }

                // Opening Book Rating Band
                Text(
                    text = "Level pemain (opening book)",
                    style = MaterialTheme.typography.labelLarge
                )
                Text(
                    text = "Butuh book per-level: regenerate dengan LICHESS_TOKEN. " +
                        "Kalau tidak ada, otomatis pakai data semua level.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OpeningBook.RATING_BANDS.forEach { band ->
                        FilterChip(
                            selected = settings.openingBookBand == band,
                            onClick = { onUpdateSettings { it.copy(openingBookBand = band) } },
                            label = { Text(bandLabel(band)) }
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onResetDefaults) {
                Text("Reset Defaults")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}

private fun bandLabel(band: String): String = when (band) {
    OpeningBook.DEFAULT_BAND -> "Semua"
    "0-1500" -> "<1500"
    "2400-" -> "2400+"
    else -> band
}

@Composable
private fun SettingSlider(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = title, style = MaterialTheme.typography.labelLarge)
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps
        )
    }
}
