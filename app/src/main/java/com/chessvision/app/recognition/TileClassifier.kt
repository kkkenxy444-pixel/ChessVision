package com.chessvision.app.recognition

/**
 * Classifies 64 flattened 32x32 grayscale board tiles (`[64 * 1024]` float32 in `[0f, 1f]`)
 * into `[64 * 13]` class probabilities ordered `"1KQRBNPkqrbnp"`.
 */
interface TileClassifier : AutoCloseable {
    fun isReady(): Boolean
    fun classifyTiles(tilesInput: FloatArray): FloatArray
}
