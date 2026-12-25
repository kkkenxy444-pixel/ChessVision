package com.chessvision.app.recognition

import com.chessvision.app.core.SquareContent
import kotlin.math.floor

/**
 * Pure Kotlin port of Fenshot's tile extraction pipeline (`tiles.ts`).
 *
 * Crops the detected chessboard region (clamping out-of-bounds edges), bilinearly resizes it
 * to 256x256 normalized in `[0f, 1f]`, and emits 64 row-major 32x32 tiles in A1..H8 rank order
 * as a flat `[64 * 1024]` float array matching the `[N, 1024]` input tensor of `chess-tiles-v2.onnx`.
 */
object TileExtractor {

    const val BOARD_PX = 256
    const val TILE_PX = 32
    const val TILE_INPUT_SIZE = TILE_PX * TILE_PX // 1024
    const val MODEL_INPUT_FLOATS = SquareContent.BOARD_SQUARES * TILE_INPUT_SIZE // 65536

    private fun sampleClamped(img: GrayImage, x: Int, y: Int): Float {
        val cx = x.coerceIn(0, img.width - 1)
        val cy = y.coerceIn(0, img.height - 1)
        return img.data[cy * img.width + cx]
    }

    /**
     * Crops [corners] from [img] using edge-clamped bilinear interpolation, resizing to
     * `256x256` with pixel values normalized to `[0f, 1f]`.
     */
    fun extractBoardImage(img: GrayImage, corners: BoardCorners): FloatArray {
        require(img.width > 0 && img.height > 0) { "GrayImage must not be empty." }
        val x0 = corners.x0
        val y0 = corners.y0
        val cw = corners.width
        val ch = corners.height
        require(cw > 0 && ch > 0) { "BoardCorners must have positive dimensions: $corners" }

        val out = FloatArray(BOARD_PX * BOARD_PX)
        for (ty in 0 until BOARD_PX) {
            val sy = y0 + ((ty + 0.5f) * ch) / BOARD_PX - 0.5f
            val fy = floor(sy).toInt()
            val wy = sy - fy
            val invWy = 1f - wy
            val rowOut = ty * BOARD_PX

            for (tx in 0 until BOARD_PX) {
                val sx = x0 + ((tx + 0.5f) * cw) / BOARD_PX - 0.5f
                val fx = floor(sx).toInt()
                val wx = sx - fx
                val invWx = 1f - wx

                val v = sampleClamped(img, fx, fy) * invWx * invWy +
                    sampleClamped(img, fx + 1, fy) * wx * invWy +
                    sampleClamped(img, fx, fy + 1) * invWx * wy +
                    sampleClamped(img, fx + 1, fy + 1) * wx * wy

                out[rowOut + tx] = v / 255f
            }
        }
        return out
    }

    /**
     * Slices a normalized `256x256` board image into 64 flattened `32x32` tiles in A1..H8 order.
     */
    fun boardToTiles(board: FloatArray): FloatArray {
        require(board.size == BOARD_PX * BOARD_PX) {
            "Expected ${BOARD_PX * BOARD_PX} board floats, got ${board.size}."
        }
        val out = FloatArray(MODEL_INPUT_FLOATS)
        for (rank in 0 until 8) {
            val srcY0 = (7 - rank) * TILE_PX
            for (file in 0 until 8) {
                val tile = rank * 8 + file
                val srcX0 = file * TILE_PX
                val tileBase = tile * TILE_INPUT_SIZE
                for (y in 0 until TILE_PX) {
                    val srcRow = (srcY0 + y) * BOARD_PX + srcX0
                    val dstRow = tileBase + y * TILE_PX
                    System.arraycopy(board, srcRow, out, dstRow, TILE_PX)
                }
            }
        }
        return out
    }

    /**
     * Extracts `[64 * 1024]` float32 tiles directly from [img] and [corners].
     */
    fun extractTiles(img: GrayImage, corners: BoardCorners): FloatArray =
        boardToTiles(extractBoardImage(img, corners))

    /**
     * Converts a pre-cropped `256x256` [GrayImage] directly into `[64 * 1024]` normalized tiles.
     */
    fun extractTilesFromBoard256(boardGray256: GrayImage): FloatArray {
        require(boardGray256.width == BOARD_PX && boardGray256.height == BOARD_PX) {
            "Expected ${BOARD_PX}x${BOARD_PX} board image, got ${boardGray256.width}x${boardGray256.height}."
        }
        val normalized = FloatArray(BOARD_PX * BOARD_PX) { i -> boardGray256.data[i] / 255f }
        return boardToTiles(normalized)
    }

    /**
     * Converts packed RGBA bytes (`0..255` unsigned) to ITU-R 601 grayscale `[0f, 255f]`.
     */
    fun rgbaBytesToGray(rgba: ByteArray, width: Int, height: Int): GrayImage {
        require(rgba.size == width * height * 4) {
            "Expected ${width * height * 4} RGBA bytes, got ${rgba.size}."
        }
        val data = FloatArray(width * height)
        for (i in data.indices) {
            val off = i * 4
            val r = rgba[off].toInt() and 0xFF
            val g = rgba[off + 1].toInt() and 0xFF
            val b = rgba[off + 2].toInt() and 0xFF
            data[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        return GrayImage(data, width, height)
    }

    /**
     * Converts packed Android ARGB `Int` pixels to ITU-R 601 grayscale `[0f, 255f]`.
     */
    fun argbIntsToGray(pixels: IntArray, width: Int, height: Int): GrayImage {
        require(pixels.size == width * height) {
            "Expected ${width * height} ARGB pixels, got ${pixels.size}."
        }
        val data = FloatArray(width * height)
        for (i in pixels.indices) {
            val px = pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            data[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        return GrayImage(data, width, height)
    }
}
