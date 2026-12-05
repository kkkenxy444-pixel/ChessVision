package com.chessvision.app.engine

/**
 * Operational state of the local chess analysis engine.
 */
enum class EngineStatus {
    OFFLINE,
    READY
}

/**
 * Contract for local chess engine integration (e.g., Stockfish in future milestones).
 */
interface ChessEngine {
    fun status(): EngineStatus
}
