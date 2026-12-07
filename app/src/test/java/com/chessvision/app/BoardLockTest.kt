package com.chessvision.app

import com.chessvision.app.core.AppSettings
import com.chessvision.app.core.BoardColorFingerprint
import com.chessvision.app.core.BoardLock
import com.chessvision.app.core.BoardLockMode
import com.chessvision.app.core.lockMode
import com.chessvision.app.recognition.BoardCorners
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardLockTest {

    @Test
    fun `converts pixel corners to fractions and back losslessly for matching frame size`() {
        val corners = BoardCorners(x0 = 36, y0 = 400, x1 = 684, y1 = 1048)
        val lock = BoardLock.fromPixelCorners(
            corners = corners,
            frameWidth = 720,
            frameHeight = 1600,
            isManual = true,
            colorFingerprint = BoardColorFingerprint(lightLuma = 228.5f, darkLuma = 118.25f)
        )

        assertNotNull(lock)
        assertEquals(36f / 720f, lock!!.leftFrac, 1e-6f)
        assertEquals(400f / 1600f, lock.topFrac, 1e-6f)
        assertEquals(684f / 720f, lock.rightFrac, 1e-6f)
        assertEquals(1048f / 1600f, lock.bottomFrac, 1e-6f)
        assertEquals(BoardLockMode.MANUAL, lock.mode)
        assertTrue(lock.matchesFrameSize(720, 1600))

        val restored = lock.toPixelCorners(720, 1600)
        assertEquals(corners, restored)
    }

    @Test
    fun `supports edge-touching boards from zero to full frame width`() {
        val edgeCorners = BoardCorners(x0 = 0, y0 = 280, x1 = 720, y1 = 1000)
        val lock = BoardLock.fromPixelCorners(
            corners = edgeCorners,
            frameWidth = 720,
            frameHeight = 1600,
            isManual = false
        )

        assertNotNull(lock)
        assertEquals(0f, lock!!.leftFrac, 1e-6f)
        assertEquals(1f, lock.rightFrac, 1e-6f)
        assertEquals(BoardLockMode.AUTO, lock.mode)
        assertEquals(edgeCorners, lock.toPixelCorners(720, 1600))
    }

    @Test
    fun `invalidates lock when frame dimensions change such as screen rotation`() {
        val lock = BoardLock.fromPixelCorners(
            corners = BoardCorners(40, 320, 680, 960),
            frameWidth = 720,
            frameHeight = 1600,
            isManual = true
        )!!

        // Rotated to landscape (1600x720)
        assertFalse(lock.matchesFrameSize(1600, 720))
        assertNull(lock.toPixelCorners(1600, 720))

        // Different resolution (1080x2400)
        assertFalse(lock.matchesFrameSize(1080, 2400))
        assertNull(lock.toPixelCorners(1080, 2400))

        // Degenerate dimensions
        assertFalse(lock.matchesFrameSize(0, 1600))
        assertNull(lock.toPixelCorners(720, 0))
    }

    @Test
    fun `serializes and deserializes manual lock with fingerprint accurately`() {
        val original = BoardLock.fromPixelCorners(
            corners = BoardCorners(24, 310, 696, 982),
            frameWidth = 720,
            frameHeight = 1600,
            isManual = true,
            colorFingerprint = BoardColorFingerprint(lightLuma = 235.25f, darkLuma = 122.75f)
        )!!

        val encoded = original.serialize()
        val decoded = BoardLock.deserialize(encoded)

        assertNotNull(decoded)
        assertEquals(original, decoded)
        assertTrue(decoded!!.isManual)
        assertEquals(235.25f, decoded.colorFingerprint!!.lightLuma, 1e-5f)
        assertEquals(122.75f, decoded.colorFingerprint!!.darkLuma, 1e-5f)
    }

    @Test
    fun `serializes and deserializes auto lock without color fingerprint accurately`() {
        val original = BoardLock.fromPixelCorners(
            corners = BoardCorners(10, 200, 710, 900),
            frameWidth = 720,
            frameHeight = 1600,
            isManual = false,
            colorFingerprint = null
        )!!

        val encoded = original.serialize()
        val decoded = BoardLock.deserialize(encoded)

        assertNotNull(decoded)
        assertEquals(original, decoded)
        assertFalse(decoded!!.isManual)
        assertNull(decoded.colorFingerprint)
    }

    @Test
    fun `deserialize rejects blank, malformed, wrong-version, and out-of-range strings`() {
        assertNull(BoardLock.deserialize(null))
        assertNull(BoardLock.deserialize(""))
        assertNull(BoardLock.deserialize("   "))
        assertNull(BoardLock.deserialize("v2|0.1|0.2|0.9|0.8|720|1600|true||"))
        assertNull(BoardLock.deserialize("v1|0.1|0.2|0.9|0.8|720|1600"))
        assertNull(BoardLock.deserialize("v1|0.1|0.2|0.9|0.8|720|1600|maybe||"))
        assertNull(BoardLock.deserialize("v1|0.9|0.2|0.1|0.8|720|1600|true||"))
        assertNull(BoardLock.deserialize("v1|-0.2|0.2|0.9|0.8|720|1600|true||"))
        assertNull(BoardLock.deserialize("v1|0.1|0.2|1.2|0.8|720|1600|true||"))
        assertNull(BoardLock.deserialize("v1|NaN|0.2|0.9|0.8|720|1600|true||"))
        assertNull(BoardLock.deserialize("v1|0.1|0.2|0.9|0.8|0|1600|true||"))
        assertNull(BoardLock.deserialize("v1|0.1|0.2|0.9|0.8|720|1600|true|220.0|"))
        assertNull(BoardLock.deserialize("v1|0.1|0.2|0.9|0.8|720|1600|true|300.0|100.0"))
    }

    @Test
    fun `color fingerprint matching tolerates small drift and rejects theme shifts`() {
        val reference = BoardColorFingerprint(lightLuma = 230f, darkLuma = 120f)
        val minorShift = BoardColorFingerprint(lightLuma = 222f, darkLuma = 126f)
        val themeShift = BoardColorFingerprint(lightLuma = 150f, darkLuma = 80f)
        val inverted = BoardColorFingerprint(lightLuma = 120f, darkLuma = 230f)

        assertTrue(reference.matches(minorShift))
        assertFalse(reference.matches(themeShift))
        assertFalse(reference.matches(inverted))
    }

    @Test
    fun `app settings defaults boardLock to null and reports NONE mode`() {
        val defaults = AppSettings()
        assertNull(defaults.boardLock)
        assertEquals(BoardLockMode.NONE, defaults.boardLock.lockMode())

        val lock = BoardLock.fromPixelCorners(
            corners = BoardCorners(40, 320, 680, 960),
            frameWidth = 720,
            frameHeight = 1600,
            isManual = true
        )!!
        val updated = defaults.copy(boardLock = lock)
        assertEquals(lock, updated.boardLock)
        assertEquals(BoardLockMode.MANUAL, updated.boardLock.lockMode())
    }
}
