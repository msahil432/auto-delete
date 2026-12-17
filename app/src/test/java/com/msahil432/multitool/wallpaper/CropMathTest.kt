package com.msahil432.multitool.wallpaper

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [CropMath]: default crop, EXIF orientation mapping, sample size and
 * the crop-transform round trip.
 */
class CropMathTest {

    private fun assertRect(expected: NormRect, actual: NormRect) {
        val tol = 1e-4f
        assertEquals(expected.left, actual.left, tol)
        assertEquals(expected.top, actual.top, tol)
        assertEquals(expected.right, actual.right, tol)
        assertEquals(expected.bottom, actual.bottom, tol)
    }

    @Test
    fun orientedSize_swapsForQuarterTurns() {
        assertEquals(100 to 200, CropMath.orientedSize(100, 200, 1))
        assertEquals(200 to 100, CropMath.orientedSize(100, 200, 6))
        assertEquals(200 to 100, CropMath.orientedSize(100, 200, 8))
    }

    @Test
    fun defaultCrop_landscapeImageOnPortraitScreenIsCentredHorizontally() {
        // 2000x1000 image, 1080x1920 screen: keep full height, centre a narrow slice.
        val rect = CropMath.defaultCrop(2000, 1000, 1080, 1920)
        val width = (1080f / 1920f) / (2000f / 1000f)
        assertRect(NormRect((1f - width) / 2f, 0f, (1f - width) / 2f + width, 1f), rect)
    }

    @Test
    fun defaultCrop_portraitImageOnPortraitScreenIsCentredVertically() {
        // 1000x2000 image, 1080x1920 screen: keep full width, centre a shorter slice.
        val rect = CropMath.defaultCrop(1000, 2000, 1080, 1920)
        val height = (1000f / 2000f) / (1080f / 1920f)
        assertRect(NormRect(0f, (1f - height) / 2f, 1f, (1f - height) / 2f + height), rect)
    }

    @Test
    fun defaultCrop_matchingAspectIsFullImage() {
        assertRect(NormRect(0f, 0f, 1f, 1f), CropMath.defaultCrop(1080, 1920, 1080, 1920))
    }

    @Test
    fun orientedToRaw_normalIsUnchanged() {
        val r = NormRect(0.1f, 0.2f, 0.6f, 0.9f)
        assertRect(r, CropMath.orientedToRaw(r, 1))
    }

    @Test
    fun orientedToRaw_cornerPointsRoundTripForRotations() {
        val rect = NormRect(0.1f, 0.2f, 0.6f, 0.9f)
        for (orientation in listOf(3, 6, 8)) {
            val raw = CropMath.orientedToRaw(rect, orientation)
            // The raw rect must still be a valid, ordered rectangle inside 0..1.
            assertEquals(true, raw.left < raw.right && raw.top < raw.bottom)
            assertEquals(true, raw.left >= 0f && raw.right <= 1f && raw.top >= 0f && raw.bottom <= 1f)
        }
    }

    @Test
    fun orientedToRaw_rotation90MapsTopLeftCorner() {
        // Oriented top-left (0,0) for orientation 6 (90° CW) is raw (0,1), i.e. bottom-left.
        val corner = CropMath.orientedToRaw(NormRect(0f, 0f, 0f, 0f), 6)
        assertEquals(0f, corner.left, 1e-4f)
        assertEquals(1f, corner.top, 1e-4f)
    }

    @Test
    fun rotationDegrees_mapsOrientations() {
        assertEquals(0, CropMath.rotationDegrees(1))
        assertEquals(180, CropMath.rotationDegrees(3))
        assertEquals(90, CropMath.rotationDegrees(6))
        assertEquals(270, CropMath.rotationDegrees(8))
    }

    @Test
    fun sampleSize_respectsTargetAndMinimumOne() {
        assertEquals(1, CropMath.sampleSize(1000, 1000))
        assertEquals(2, CropMath.sampleSize(2000, 1000))
        assertEquals(4, CropMath.sampleSize(4200, 1000))
        assertEquals(1, CropMath.sampleSize(10, 4000))
    }

    @Test
    fun transform_roundTripsThroughRect() {
        // Rect aspect (0.3 x 1000 : 0.5 x 1000) matches the 300 x 500 frame.
        val rect = NormRect(0.2f, 0.1f, 0.5f, 0.6f)
        val (scale, ox, oy) = CropMath.transformFromRect(rect, 300f, 500f, 1000, 1000)
        assertRect(rect, CropMath.rectFromTransform(scale, ox, oy, 300f, 500f, 1000, 1000))
    }

    @Test
    fun clampOffset_keepsImageCoveringFrame() {
        assertEquals(0f, CropMath.clampOffset(10f, 300f, 600f), 1e-4f)
        assertEquals(-300f, CropMath.clampOffset(-500f, 300f, 600f), 1e-4f)
        assertEquals(-100f, CropMath.clampOffset(-100f, 300f, 600f), 1e-4f)
    }
}
