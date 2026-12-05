package com.chessvision.app

import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.GrayImage
import com.chessvision.app.recognition.TileExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class TileExtractorTest {

    @Test
    fun `rgbaBytesToGray and argbIntsToGray apply ITU-R 601 luma`() {
        val rgba = byteArrayOf(
            255.toByte(), 0, 0, 255.toByte(),
            0, 255.toByte(), 0, 255.toByte(),
            0, 0, 255.toByte(), 255.toByte(),
            255.toByte(), 255.toByte(), 255.toByte(), 255.toByte()
        )
        val gRgba = TileExtractor.rgbaBytesToGray(rgba, 4, 1)
        assertEquals(0.299f * 255f, gRgba.data[0], 0.01f)
        assertEquals(0.587f * 255f, gRgba.data[1], 0.01f)
        assertEquals(0.114f * 255f, gRgba.data[2], 0.01f)
        assertEquals(255f, gRgba.data[3], 0.01f)

        val argb = intArrayOf(
            0xFFFF0000.toInt(),
            0xFF00FF00.toInt(),
            0xFF0000FF.toInt(),
            0xFFFFFFFF.toInt()
        )
        val gArgb = TileExtractor.argbIntsToGray(argb, 4, 1)
        for (i in 0 until 4) {
            assertEquals(gRgba.data[i], gArgb.data[i], 0.001f)
        }
    }

    @Test
    fun `extractTiles emits 64x1024 floats normalized 0 to 1 even for out-of-bounds corners`() {
        val img = GrayImage(FloatArray(100 * 100) { 128f }, 100, 100)
        val tiles = TileExtractor.extractTiles(img, BoardCorners(-10, -10, 110, 110))
        assertEquals(TileExtractor.MODEL_INPUT_FLOATS, tiles.size)
        for (v in tiles) {
            assertTrue(v in 0f..1f)
            assertEquals(128f / 255f, v, 0.01f)
        }
    }

    @Test
    fun `extractTiles matches Fenshot golden PIL-bilinear tiles fixture`() {
        val grayBytes = javaClass.classLoader!!
            .getResourceAsStream("fixtures/example-gray.u8.bin")!!
            .use { it.readBytes() }
        val goldenBytes = javaClass.classLoader!!
            .getResourceAsStream("fixtures/example-tiles.f32.bin")!!
            .use { it.readBytes() }

        val img = GrayImage(
            data = FloatArray(606 * 548) { i -> (grayBytes[i].toInt() and 0xFF).toFloat() },
            width = 606,
            height = 548
        )
        val tiles = TileExtractor.extractTiles(img, BoardCorners(30, 14, 542, 526))

        val goldenBuf = ByteBuffer.wrap(goldenBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val golden = FloatArray(goldenBuf.remaining())
        goldenBuf.get(golden)

        assertEquals(golden.size, tiles.size)
        var maxDiff = 0f
        var sumDiff = 0.0
        for (i in tiles.indices) {
            val d = abs(tiles[i] - golden[i])
            if (d > maxDiff) maxDiff = d
            sumDiff += d
        }
        val meanDiff = sumDiff / tiles.size
        assertTrue("meanDiff=$meanDiff", meanDiff < 0.01)
        assertTrue("maxDiff=$maxDiff", maxDiff < 0.25f)
    }
}
