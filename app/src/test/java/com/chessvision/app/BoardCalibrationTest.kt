package com.chessvision.app

import com.chessvision.app.core.BoardIgnoreRegion
import com.chessvision.app.core.BoardLock
import com.chessvision.app.core.BoardOrientation
import com.chessvision.app.overlay.BoardCalibrationGeometry
import com.chessvision.app.overlay.BoardCoordinateMapper
import com.chessvision.app.overlay.CalibrationHandle
import com.chessvision.app.overlay.ScreenRect
import com.chessvision.app.recognition.BoardCorners
import com.chessvision.app.recognition.BoardDetector
import com.chessvision.app.recognition.GrayImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BoardCalibrationTest {

    @Test
    fun `screenRectToFrameCorners is exact inverse of BoardCoordinateMapper without status bar offset`() {
        val screenW = 1080
        val screenH = 2400
        val frameW = 720
        val frameH = 1600
        val originalCorners = BoardCorners(x0 = 40, y0 = 320, x1 = 680, y1 = 960)

        // Full-screen overlay covering status bar (windowOffset = 0, 0)
        val screenRect = BoardCoordinateMapper.frameCornersToScreenRect(
            corners = originalCorners,
            frameWidth = frameW,
            frameHeight = frameH,
            screenWidth = screenW,
            screenHeight = screenH,
            windowOffsetX = 0,
            windowOffsetY = 0
        )!!
        assertEquals(60f, screenRect.left, 0.01f)
        assertEquals(480f, screenRect.top, 0.01f)
        assertEquals(1020f, screenRect.right, 0.01f)
        assertEquals(1440f, screenRect.bottom, 0.01f)

        val converted = BoardCoordinateMapper.screenRectToFrameCorners(
            rect = screenRect,
            screenWidth = screenW,
            screenHeight = screenH,
            frameWidth = frameW,
            frameHeight = frameH,
            windowOffsetX = 0,
            windowOffsetY = 0
        )
        assertEquals(originalCorners, converted)

        // Verify exact alignment with squareCenterToScreen for a8 (top-left square) and h1 (bottom-right)
        val a8 = BoardCoordinateMapper.squareCenterToScreen(
            square = "a8",
            corners = converted!!,
            frameWidth = frameW,
            frameHeight = frameH,
            orientation = BoardOrientation.WHITE_BOTTOM,
            screenWidth = screenW,
            screenHeight = screenH
        )!!
        assertEquals(screenRect.left + screenRect.width / 16f, a8.x, 0.01f)
        assertEquals(screenRect.top + screenRect.height / 16f, a8.y, 0.01f)
    }

    @Test
    fun `screenRectToFrameCorners compensates accurately for status bar and display cutout offsets`() {
        val screenW = 1080
        val screenH = 2400
        val frameW = 720
        val frameH = 1600
        val statusBarHeightPx = 72
        val expectedCorners = BoardCorners(x0 = 40, y0 = 320, x1 = 680, y1 = 960)

        // Window starts below a 72px status bar -> local rect shifted up by 72px
        val localRect = BoardCoordinateMapper.frameCornersToScreenRect(
            corners = expectedCorners,
            frameWidth = frameW,
            frameHeight = frameH,
            screenWidth = screenW,
            screenHeight = screenH,
            windowOffsetX = 0,
            windowOffsetY = statusBarHeightPx
        )!!
        assertEquals(408f, localRect.top, 0.01f)
        assertEquals(1368f, localRect.bottom, 0.01f)

        val convertedWithOffset = BoardCoordinateMapper.screenRectToFrameCorners(
            rect = localRect,
            screenWidth = screenW,
            screenHeight = screenH,
            frameWidth = frameW,
            frameHeight = frameH,
            windowOffsetX = 0,
            windowOffsetY = statusBarHeightPx
        )
        assertEquals(expectedCorners, convertedWithOffset)

        // Without accounting for status bar offset, y coordinates would be off by 72 * (1600/2400) = 48px
        val wrongWithoutOffset = BoardCoordinateMapper.screenRectToFrameCorners(
            rect = localRect,
            screenWidth = screenW,
            screenHeight = screenH,
            frameWidth = frameW,
            frameHeight = frameH,
            windowOffsetX = 0,
            windowOffsetY = 0
        )!!
        assertEquals(expectedCorners.y0 - 48, wrongWithoutOffset.y0)
        assertEquals(expectedCorners.y1 - 48, wrongWithoutOffset.y1)

        // Landscape mode with left cutout/status inset (windowOffsetX = 90)
        val landscapeCorners = BoardCorners(x0 = 440, y0 = 40, x1 = 1080, y1 = 680)
        val landscapeRect = BoardCoordinateMapper.frameCornersToScreenRect(
            corners = landscapeCorners,
            frameWidth = 1600,
            frameHeight = 720,
            screenWidth = 2400,
            screenHeight = 1080,
            windowOffsetX = 90,
            windowOffsetY = 0
        )!!
        val restoredLandscape = BoardCoordinateMapper.screenRectToFrameCorners(
            rect = landscapeRect,
            screenWidth = 2400,
            screenHeight = 1080,
            frameWidth = 1600,
            frameHeight = 720,
            windowOffsetX = 90,
            windowOffsetY = 0
        )
        assertEquals(landscapeCorners, restoredLandscape)
    }

    @Test
    fun `screenRectToFrameCorners rejects invalid dimensions and degenerate rects`() {
        val validRect = ScreenRect(100f, 200f, 500f, 600f)
        assertNull(BoardCoordinateMapper.screenRectToFrameCorners(validRect, 0, 2400, 720, 1600))
        assertNull(BoardCoordinateMapper.screenRectToFrameCorners(validRect, 1080, 2400, 720, 0))
        assertNull(BoardCoordinateMapper.screenRectToFrameCorners(ScreenRect(500f, 200f, 100f, 600f), 1080, 2400, 720, 1600))
        assertNull(BoardCoordinateMapper.screenRectToFrameCorners(ScreenRect(Float.NaN, 200f, 500f, 600f), 1080, 2400, 720, 1600))
    }

    @Test
    fun `manual calibration conversion snaps slightly offset box to exact chessboard and builds manual lock`() {
        val frameW = 720
        val frameH = 1280
        val screenW = 1080
        val screenH = 1920 // 1.5x scale
        val statusBarOffsetY = 60

        val data = FloatArray(frameW * frameH) { 35f }
        // True chessboard at (40, 320, 680, 960), tileSize = 80px
        for (y in 320 until 960) {
            val row = (y - 320) / 80
            for (x in 40 until 680) {
                val col = (x - 40) / 80
                data[y * frameW + x] = if ((row + col) % 2 == 0) 230f else 100f
            }
        }
        val gray = GrayImage(data, frameW, frameH)

        // User aligned box slightly off by (+15px X, -12px Y) in screen coords with status bar offset
        val userRectInWindow = ScreenRect(
            left = 40f * 1.5f + 15f,
            top = 320f * 1.5f - statusBarOffsetY - 12f,
            right = 680f * 1.5f + 15f,
            bottom = 960f * 1.5f - statusBarOffsetY - 12f
        )

        val rawCorners = BoardCoordinateMapper.screenRectToFrameCorners(
            rect = userRectInWindow,
            screenWidth = screenW,
            screenHeight = screenH,
            frameWidth = frameW,
            frameHeight = frameH,
            windowOffsetX = 0,
            windowOffsetY = statusBarOffsetY
        )!!
        val snapped = BoardDetector.snapCorners(
            img = gray,
            box = rawCorners,
            maxShiftPx = BoardDetector.lockedSnapMaxShiftPx(rawCorners)
        )
        val fp = BoardDetector.extractColorFingerprint(gray, snapped)
        val manualLock = BoardLock.fromPixelCorners(
            corners = snapped,
            frameWidth = frameW,
            frameHeight = frameH,
            isManual = true,
            colorFingerprint = fp
        )

        assertNotNull(manualLock)
        assertTrue(manualLock!!.isManual)
        assertNotNull(manualLock.colorFingerprint)
        assertEquals(230f, manualLock.colorFingerprint!!.lightLuma, 2f)
        assertEquals(100f, manualLock.colorFingerprint!!.darkLuma, 2f)

        val restored = manualLock.toPixelCorners(frameW, frameH)!!
        assertTrue("x0=${restored.x0}", abs(restored.x0 - 40) <= 2)
        assertTrue("y0=${restored.y0}", abs(restored.y0 - 320) <= 2)
        assertTrue("x1=${restored.x1}", abs(restored.x1 - 680) <= 2)
        assertTrue("y1=${restored.y1}", abs(restored.y1 - 960) <= 2)
    }

    @Test
    fun `calibration square preserves 1 to 1 aspect ratio during move and all four corner resizes`() {
        val viewW = 1080f
        val viewH = 2400f
        val minSide = 270f

        val initial = BoardCalibrationGeometry.defaultSquareRect(1080, 2400)
        assertEquals(initial.width, initial.height, 0.01f)
        assertTrue(initial.left >= 0f && initial.right <= viewW)
        assertTrue(initial.top >= 0f && initial.bottom <= viewH)

        // Move clamps inside screen without breaking 1:1 ratio
        val moved = BoardCalibrationGeometry.moveSquare(initial, dx = -500f, dy = 5000f, viewW, viewH)
        assertEquals(0f, moved.left, 0.01f)
        assertEquals(viewH, moved.bottom, 0.01f)
        assertEquals(initial.width, moved.width, 0.01f)
        assertEquals(moved.width, moved.height, 0.01f)

        val base = ScreenRect(200f, 400f, 800f, 1000f)

        // TOP_LEFT keeps bottom-right (800, 1000) pinned
        val resizedTL = BoardCalibrationGeometry.resizeSquare(
            base, CalibrationHandle.TOP_LEFT, 350f, 550f, viewW, viewH, minSide
        )
        assertEquals(800f, resizedTL.right, 0.01f)
        assertEquals(1000f, resizedTL.bottom, 0.01f)
        assertEquals(resizedTL.width, resizedTL.height, 0.01f)

        // TOP_RIGHT keeps bottom-left (200, 1000) pinned
        val resizedTR = BoardCalibrationGeometry.resizeSquare(
            base, CalibrationHandle.TOP_RIGHT, 950f, 250f, viewW, viewH, minSide
        )
        assertEquals(200f, resizedTR.left, 0.01f)
        assertEquals(1000f, resizedTR.bottom, 0.01f)
        assertEquals(resizedTR.width, resizedTR.height, 0.01f)

        // BOTTOM_LEFT keeps top-right (800, 400) pinned
        val resizedBL = BoardCalibrationGeometry.resizeSquare(
            base, CalibrationHandle.BOTTOM_LEFT, 100f, 1100f, viewW, viewH, minSide
        )
        assertEquals(800f, resizedBL.right, 0.01f)
        assertEquals(400f, resizedBL.top, 0.01f)
        assertEquals(resizedBL.width, resizedBL.height, 0.01f)

        // BOTTOM_RIGHT keeps top-left (200, 400) pinned and respects minSide
        val resizedBRSmall = BoardCalibrationGeometry.resizeSquare(
            base, CalibrationHandle.BOTTOM_RIGHT, 220f, 420f, viewW, viewH, minSide
        )
        assertEquals(200f, resizedBRSmall.left, 0.01f)
        assertEquals(400f, resizedBRSmall.top, 0.01f)
        assertEquals(minSide, resizedBRSmall.width, 0.01f)
        assertEquals(minSide, resizedBRSmall.height, 0.01f)

        // Hit-testing prioritizes corners over interior drag
        assertEquals(
            CalibrationHandle.TOP_LEFT,
            BoardCalibrationGeometry.hitTest(205f, 405f, base, handleRadius = 40f)
        )
        assertEquals(
            CalibrationHandle.BOTTOM_RIGHT,
            BoardCalibrationGeometry.hitTest(795f, 995f, base, handleRadius = 40f)
        )
        assertEquals(
            CalibrationHandle.MOVE,
            BoardCalibrationGeometry.hitTest(500f, 700f, base, handleRadius = 40f)
        )
        assertEquals(
            CalibrationHandle.NONE,
            BoardCalibrationGeometry.hitTest(50f, 50f, base, handleRadius = 40f)
        )
    }

    @Test
    fun `converts screen drag rects to board-relative ignore regions and back with clamping`() {
        val board = ScreenRect(left = 60f, top = 480f, right = 1020f, bottom = 1440f) // 960x960

        // Spectator badge at top-right corner (h8): x in [900..1020], y in [480..576]
        val badgeDrag = ScreenRect(left = 900f, top = 480f, right = 1020f, bottom = 576f)
        val region = BoardCalibrationGeometry.screenRectToBoardRelativeRegion(badgeDrag, board)
        assertNotNull(region)
        assertEquals(840f / 960f, region!!.leftFrac, 1e-5f)
        assertEquals(0f, region.topFrac, 1e-5f)
        assertEquals(1f, region.rightFrac, 1e-5f)
        assertEquals(96f / 960f, region.bottomFrac, 1e-5f)

        val projected = BoardCalibrationGeometry.boardRelativeRegionToScreenRect(region, board)
        assertEquals(badgeDrag.left, projected.left, 0.01f)
        assertEquals(badgeDrag.top, projected.top, 0.01f)
        assertEquals(badgeDrag.right, projected.right, 0.01f)
        assertEquals(badgeDrag.bottom, projected.bottom, 0.01f)

        // Reverse drag direction (bottom-right -> top-left) extending outside board clamps cleanly inside [0, 1]
        val reverseOvershoot = ScreenRect(left = 1150f, top = 600f, right = 924f, bottom = 400f)
        val clamped = BoardCalibrationGeometry.screenRectToBoardRelativeRegion(reverseOvershoot, board)
        assertNotNull(clamped)
        assertEquals((924f - 60f) / 960f, clamped!!.leftFrac, 1e-5f)
        assertEquals(0f, clamped.topFrac, 1e-5f)
        assertEquals(1f, clamped.rightFrac, 1e-5f)
        assertEquals((600f - 480f) / 960f, clamped.bottomFrac, 1e-5f)

        // Tiny accidental tap (< 2% of board) is rejected
        val tinyTap = ScreenRect(left = 500f, top = 700f, right = 505f, bottom = 705f)
        assertNull(BoardCalibrationGeometry.screenRectToBoardRelativeRegion(tinyTap, board))

        // Drag completely outside board is rejected
        val outside = ScreenRect(left = 0f, top = 100f, right = 40f, bottom = 200f)
        assertNull(BoardCalibrationGeometry.screenRectToBoardRelativeRegion(outside, board))
    }

    @Test
    fun `hitTestIgnoreRegion selects topmost tapped region and returns -1 outside`() {
        val board = ScreenRect(left = 60f, top = 480f, right = 1020f, bottom = 1440f)
        val r0 = BoardIgnoreRegion(0.85f, 0f, 1f, 0.12f)
        val r1 = BoardIgnoreRegion(0.88f, 0.02f, 0.98f, 0.10f) // overlaps r0
        val regions = listOf(r0, r1)

        // Point inside overlap -> returns topmost (index 1)
        assertEquals(1, BoardCalibrationGeometry.hitTestIgnoreRegion(950f, 520f, regions, board))
        // Point only in r0 -> returns index 0
        assertEquals(0, BoardCalibrationGeometry.hitTestIgnoreRegion(880f, 490f, regions, board))
        // Point slightly outside r0 edge within touch padding -> returns index 0
        assertEquals(0, BoardCalibrationGeometry.hitTestIgnoreRegion(872f, 490f, regions, board, padPx = 10f))
        // Point far away -> returns -1
        assertEquals(-1, BoardCalibrationGeometry.hitTestIgnoreRegion(200f, 900f, regions, board, padPx = 10f))
    }
}
