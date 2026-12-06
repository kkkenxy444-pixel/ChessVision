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
 * Strategy for choosing active side to move during board analysis.
 */
enum class TurnMode(val label: String) {
    AUTO("Otomatis"),
    WHITE("Putih"),
    BLACK("Hitam");

    fun resolveSide(orientation: BoardOrientation): FenPosition.Side = when (this) {
        AUTO -> if (orientation == BoardOrientation.BLACK_BOTTOM) {
            FenPosition.Side.BLACK
        } else {
            FenPosition.Side.WHITE
        }
        WHITE -> FenPosition.Side.WHITE
        BLACK -> FenPosition.Side.BLACK
    }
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
    val engineMoveTimeMs: Long = DEFAULT_ENGINE_MOVETIME_MS,
    val engineThreads: Int = DEFAULT_ENGINE_THREADS,
    val orientationMode: OrientationMode = OrientationMode.AUTO,
    val cpuUsageMode: CpuUsageMode = CpuUsageMode.BALANCED,
    val turnMode: TurnMode = TurnMode.AUTO,
    val saveDebugFrames: Boolean = false,
    val autoReanalysisEnabled: Boolean = true,
    val autoReanalysisIntervalMs: Long = DEFAULT_AUTO_REANALYSIS_INTERVAL_MS,
    val openingBookEnabled: Boolean = true,
    val openingBookBand: String = DEFAULT_OPENING_BOOK_BAND
) {
    val effectiveIntervalMs: Long
        get() = maxOf(recognitionIntervalMs, cpuUsageMode.minIntervalMs)

    companion object {
        const val MIN_INTERVAL_MS = 400L
        const val MAX_INTERVAL_MS = 3000L
        const val DEFAULT_RECOGNITION_INTERVAL_MS = 1000L

        const val MIN_CONFIDENCE_THRESHOLD = 0.50f
        const val MAX_CONFIDENCE_THRESHOLD = 0.95f
        const val DEFAULT_CONFIDENCE_THRESHOLD = 0.70f

        const val MIN_ENGINE_DEPTH = 4
        const val MAX_ENGINE_DEPTH = 20
        const val DEFAULT_ENGINE_DEPTH = 14

        const val MIN_ENGINE_MOVETIME_MS = 1000L
        const val MAX_ENGINE_MOVETIME_MS = 10_000L
        const val DEFAULT_ENGINE_MOVETIME_MS = 3_000L

        const val MIN_ENGINE_THREADS = 1
        const val MAX_ENGINE_THREADS = 4
        const val DEFAULT_ENGINE_THREADS = 2

        const val DEFAULT_OPENING_BOOK_BAND = "all"

        const val MIN_AUTO_REANALYSIS_INTERVAL_MS = 800L
        const val MAX_AUTO_REANALYSIS_INTERVAL_MS = 5_000L
        const val DEFAULT_AUTO_REANALYSIS_INTERVAL_MS = 1_200L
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
        val moveTimeMs = prefs.getLong(KEY_ENGINE_MOVETIME_MS, AppSettings.DEFAULT_ENGINE_MOVETIME_MS)
        val threads = prefs.getInt(KEY_ENGINE_THREADS, AppSettings.DEFAULT_ENGINE_THREADS)
        val orientName = prefs.getString(KEY_ORIENTATION_MODE, OrientationMode.AUTO.name)
        val cpuName = prefs.getString(KEY_CPU_USAGE_MODE, CpuUsageMode.BALANCED.name)
        val turnName = prefs.getString(KEY_TURN_MODE, TurnMode.AUTO.name)
        val saveDebug = prefs.getBoolean(KEY_SAVE_DEBUG_FRAMES, false)
        val autoReanalysis = prefs.getBoolean(KEY_AUTO_REANALYSIS_ENABLED, true)
        val autoReanalysisInterval =
            prefs.getLong(KEY_AUTO_REANALYSIS_INTERVAL_MS, AppSettings.DEFAULT_AUTO_REANALYSIS_INTERVAL_MS)
        val openingBook = prefs.getBoolean(KEY_OPENING_BOOK_ENABLED, true)
        val openingBookBand = prefs.getString(
            KEY_OPENING_BOOK_BAND,
            AppSettings.DEFAULT_OPENING_BOOK_BAND
        ) ?: AppSettings.DEFAULT_OPENING_BOOK_BAND

        return sanitize(
            AppSettings(
                recognitionIntervalMs = interval,
                confidenceThreshold = threshold,
                engineDepth = depth,
                engineMoveTimeMs = moveTimeMs,
                engineThreads = threads,
                orientationMode = OrientationMode.entries.firstOrNull { it.name == orientName }
                    ?: OrientationMode.AUTO,
                cpuUsageMode = CpuUsageMode.entries.firstOrNull { it.name == cpuName }
                    ?: CpuUsageMode.BALANCED,
                turnMode = TurnMode.entries.firstOrNull { it.name == turnName }
                    ?: TurnMode.AUTO,
                saveDebugFrames = saveDebug,
                autoReanalysisEnabled = autoReanalysis,
                autoReanalysisIntervalMs = autoReanalysisInterval,
                openingBookEnabled = openingBook,
                openingBookBand = openingBookBand
            )
        )
    }

    private fun saveToPrefs(value: AppSettings) {
        prefs.edit()
            .putLong(KEY_INTERVAL_MS, value.recognitionIntervalMs)
            .putFloat(KEY_CONFIDENCE_THRESHOLD, value.confidenceThreshold)
            .putInt(KEY_ENGINE_DEPTH, value.engineDepth)
            .putLong(KEY_ENGINE_MOVETIME_MS, value.engineMoveTimeMs)
            .putInt(KEY_ENGINE_THREADS, value.engineThreads)
            .putString(KEY_ORIENTATION_MODE, value.orientationMode.name)
            .putString(KEY_CPU_USAGE_MODE, value.cpuUsageMode.name)
            .putString(KEY_TURN_MODE, value.turnMode.name)
            .putBoolean(KEY_SAVE_DEBUG_FRAMES, value.saveDebugFrames)
            .putBoolean(KEY_AUTO_REANALYSIS_ENABLED, value.autoReanalysisEnabled)
            .putLong(KEY_AUTO_REANALYSIS_INTERVAL_MS, value.autoReanalysisIntervalMs)
            .putBoolean(KEY_OPENING_BOOK_ENABLED, value.openingBookEnabled)
            .putString(KEY_OPENING_BOOK_BAND, value.openingBookBand)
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
            engineMoveTimeMs = raw.engineMoveTimeMs.coerceIn(
                AppSettings.MIN_ENGINE_MOVETIME_MS,
                AppSettings.MAX_ENGINE_MOVETIME_MS
            ),
            engineThreads = raw.engineThreads.coerceIn(
                AppSettings.MIN_ENGINE_THREADS,
                AppSettings.MAX_ENGINE_THREADS
            ),
            autoReanalysisIntervalMs = raw.autoReanalysisIntervalMs.coerceIn(
                AppSettings.MIN_AUTO_REANALYSIS_INTERVAL_MS,
                AppSettings.MAX_AUTO_REANALYSIS_INTERVAL_MS
            )
        )
    }

    companion object {
        private const val PREFS_NAME = "chessvision_settings"
        private const val KEY_INTERVAL_MS = "recognition_interval_ms"
        private const val KEY_CONFIDENCE_THRESHOLD = "confidence_threshold"
        private const val KEY_ENGINE_DEPTH = "engine_depth"
        private const val KEY_ENGINE_MOVETIME_MS = "engine_movetime_ms"
        private const val KEY_ENGINE_THREADS = "engine_threads"
        private const val KEY_ORIENTATION_MODE = "orientation_mode"
        private const val KEY_CPU_USAGE_MODE = "cpu_usage_mode"
        private const val KEY_TURN_MODE = "turn_mode"
        private const val KEY_SAVE_DEBUG_FRAMES = "save_debug_frames"
        private const val KEY_AUTO_REANALYSIS_ENABLED = "auto_reanalysis_enabled"
        private const val KEY_AUTO_REANALYSIS_INTERVAL_MS = "auto_reanalysis_interval_ms"
        private const val KEY_OPENING_BOOK_ENABLED = "opening_book_enabled"
        private const val KEY_OPENING_BOOK_BAND = "opening_book_band"
    }
}
