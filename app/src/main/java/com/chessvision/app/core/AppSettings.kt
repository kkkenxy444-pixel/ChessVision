package com.chessvision.app.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Board orientation strategy applied after frame recognition.
 */
enum class OrientationMode(val label: String) {
    AUTO("Automatic"),
    MANUAL_WHITE("White at Bottom"),
    MANUAL_BLACK("Black at Bottom")
}

/**
 * CPU throttling preset governing ONNX thread budget and effective frame cadence.
 */
enum class CpuUsageMode(
    val label: String,
    val onnxThreads: Int,
    val minIntervalMs: Long
) {
    LOW_POWER("Low Power", onnxThreads = 1, minIntervalMs = 1500L),
    BALANCED("Balanced", onnxThreads = 2, minIntervalMs = 800L),
    HIGH_PERFORMANCE("High Performance", onnxThreads = 4, minIntervalMs = 400L)
}

/**
 * Locally persisted application configuration.
 */
data class AppSettings(
    val recognitionIntervalMs: Long = DEFAULT_RECOGNITION_INTERVAL_MS,
    val confidenceThreshold: Float = DEFAULT_CONFIDENCE_THRESHOLD,
    val engineDepth: Int = DEFAULT_ENGINE_DEPTH,
    val engineThreads: Int = DEFAULT_ENGINE_THREADS,
    val orientationMode: OrientationMode = OrientationMode.AUTO,
    val cpuUsageMode: CpuUsageMode = CpuUsageMode.BALANCED,
    val autoAnalyzeOnMove: Boolean = DEFAULT_AUTO_ANALYZE_ON_MOVE,
    val floatingOverlayEnabled: Boolean = DEFAULT_FLOATING_OVERLAY_ENABLED
) {
    val effectiveIntervalMs: Long
        get() = maxOf(recognitionIntervalMs, cpuUsageMode.minIntervalMs)

    companion object {
        const val MIN_INTERVAL_MS = 400L
        const val MAX_INTERVAL_MS = 3000L
        const val DEFAULT_RECOGNITION_INTERVAL_MS = 800L

        const val MIN_CONFIDENCE_THRESHOLD = 0.50f
        const val MAX_CONFIDENCE_THRESHOLD = 0.95f
        const val DEFAULT_CONFIDENCE_THRESHOLD = 0.70f

        const val MIN_ENGINE_DEPTH = 4
        const val MAX_ENGINE_DEPTH = 18
        const val DEFAULT_ENGINE_DEPTH = 10

        const val MIN_ENGINE_THREADS = 1
        const val MAX_ENGINE_THREADS = 4
        const val DEFAULT_ENGINE_THREADS = 1

        const val DEFAULT_AUTO_ANALYZE_ON_MOVE = true
        const val DEFAULT_FLOATING_OVERLAY_ENABLED = true
    }
}

/**
 * Local [SharedPreferences]-backed store for [AppSettings].
 */
class AppSettingsRepository(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private val _settings = MutableStateFlow(loadFromPrefs())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = sanitize(transform(_settings.value))
        saveToPrefs(next)
        _settings.value = next
    }

    fun resetDefaults() {
        val defaults = AppSettings()
        saveToPrefs(defaults)
        _settings.value = defaults
    }

    private fun loadFromPrefs(): AppSettings {
        val interval = prefs.getLong(KEY_INTERVAL_MS, AppSettings.DEFAULT_RECOGNITION_INTERVAL_MS)
        val threshold = prefs.getFloat(KEY_CONFIDENCE_THRESHOLD, AppSettings.DEFAULT_CONFIDENCE_THRESHOLD)
        val depth = prefs.getInt(KEY_ENGINE_DEPTH, AppSettings.DEFAULT_ENGINE_DEPTH)
        val threads = prefs.getInt(KEY_ENGINE_THREADS, AppSettings.DEFAULT_ENGINE_THREADS)
        val orientName = prefs.getString(KEY_ORIENTATION_MODE, OrientationMode.AUTO.name)
        val cpuName = prefs.getString(KEY_CPU_USAGE_MODE, CpuUsageMode.BALANCED.name)
        val autoAnalyze = prefs.getBoolean(KEY_AUTO_ANALYZE, AppSettings.DEFAULT_AUTO_ANALYZE_ON_MOVE)
        val floatingOverlay = prefs.getBoolean(KEY_FLOATING_OVERLAY, AppSettings.DEFAULT_FLOATING_OVERLAY_ENABLED)

        return sanitize(
            AppSettings(
                recognitionIntervalMs = interval,
                confidenceThreshold = threshold,
                engineDepth = depth,
                engineThreads = threads,
                orientationMode = OrientationMode.entries.firstOrNull { it.name == orientName }
                    ?: OrientationMode.AUTO,
                cpuUsageMode = CpuUsageMode.entries.firstOrNull { it.name == cpuName }
                    ?: CpuUsageMode.BALANCED,
                autoAnalyzeOnMove = autoAnalyze,
                floatingOverlayEnabled = floatingOverlay
            )
        )
    }

    private fun saveToPrefs(value: AppSettings) {
        prefs.edit()
            .putLong(KEY_INTERVAL_MS, value.recognitionIntervalMs)
            .putFloat(KEY_CONFIDENCE_THRESHOLD, value.confidenceThreshold)
            .putInt(KEY_ENGINE_DEPTH, value.engineDepth)
            .putInt(KEY_ENGINE_THREADS, value.engineThreads)
            .putString(KEY_ORIENTATION_MODE, value.orientationMode.name)
            .putString(KEY_CPU_USAGE_MODE, value.cpuUsageMode.name)
            .putBoolean(KEY_AUTO_ANALYZE, value.autoAnalyzeOnMove)
            .putBoolean(KEY_FLOATING_OVERLAY, value.floatingOverlayEnabled)
            .apply()
    }

    private fun sanitize(raw: AppSettings): AppSettings {
        return raw.copy(
            recognitionIntervalMs = raw.recognitionIntervalMs.coerceIn(
                AppSettings.MIN_INTERVAL_MS,
                AppSettings.MAX_INTERVAL_MS
            ),
            confidenceThreshold = raw.confidenceThreshold.coerceIn(
                AppSettings.MIN_CONFIDENCE_THRESHOLD,
                AppSettings.MAX_CONFIDENCE_THRESHOLD
            ),
            engineDepth = raw.engineDepth.coerceIn(
                AppSettings.MIN_ENGINE_DEPTH,
                AppSettings.MAX_ENGINE_DEPTH
            ),
            engineThreads = raw.engineThreads.coerceIn(
                AppSettings.MIN_ENGINE_THREADS,
                AppSettings.MAX_ENGINE_THREADS
            )
        )
    }

    companion object {
        private const val PREFS_NAME = "chessvision_settings"
        private const val KEY_INTERVAL_MS = "recognition_interval_ms"
        private const val KEY_CONFIDENCE_THRESHOLD = "confidence_threshold"
        private const val KEY_ENGINE_DEPTH = "engine_depth"
        private const val KEY_ENGINE_THREADS = "engine_threads"
        private const val KEY_ORIENTATION_MODE = "orientation_mode"
        private const val KEY_CPU_USAGE_MODE = "cpu_usage_mode"
        private const val KEY_AUTO_ANALYZE = "auto_analyze_on_move"
        private const val KEY_FLOATING_OVERLAY = "floating_overlay_enabled"
    }
}
