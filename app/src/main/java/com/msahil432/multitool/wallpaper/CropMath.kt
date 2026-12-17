package com.msahil432.multitool.wallpaper

/**
 * A crop rectangle with every edge normalised to 0..1 (spec 27 §4.7).
 */
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * Pure crop and orientation maths for wallpaper photos (spec 27 §4.7).
 *
 * Has no Android imports so that it can be unit-tested with plain JUnit.
 * Orientation values follow the EXIF orientation tag (1 = normal, 3 = 180°,
 * 6 = 90° clockwise, 8 = 270° clockwise; 2, 4, 5, 7 are the mirrored variants).
 */
object CropMath {

    /** Returns the upright (oriented) width and height, swapping them for 90° rotations. */
    fun orientedSize(rawW: Int, rawH: Int, exifOrientation: Int): Pair<Int, Int> =
        if (isQuarterTurn(exifOrientation)) rawH to rawW else rawW to rawH

    /**
     * Returns the largest rectangle with the aspect ratio [screenW] : [screenH] that is
     * centred in an upright image of [imgW] x [imgH]. Used as the default crop.
     */
    fun defaultCrop(imgW: Int, imgH: Int, screenW: Int, screenH: Int): NormRect {
        val imgRatio = imgW.toFloat() / imgH
        val screenRatio = screenW.toFloat() / screenH
        return if (imgRatio > screenRatio) {
            // Image is wider than the screen: keep full height, trim the sides.
            val width = screenRatio / imgRatio
            val left = (1f - width) / 2f
            NormRect(left, 0f, left + width, 1f)
        } else {
            // Image is taller than the screen: keep full width, trim top and bottom.
            val height = imgRatio / screenRatio
            val top = (1f - height) / 2f
            NormRect(0f, top, 1f, top + height)
        }
    }

    /**
     * Maps a rectangle in upright (oriented) space to the raw, as-stored space so it can be
     * passed to a region decoder. See the table in spec 27 §4.7.
     */
    fun orientedToRaw(rect: NormRect, exifOrientation: Int): NormRect {
        val (l, t, r, b) = listOf(rect.left, rect.top, rect.right, rect.bottom)
        return when (exifOrientation) {
            3, 4 -> NormRect(1f - r, 1f - b, 1f - l, 1f - t)
            6, 5 -> NormRect(t, 1f - r, b, 1f - l)
            8, 7 -> NormRect(1f - b, l, 1f - t, r)
            else -> NormRect(l, t, r, b)
        }
    }

    /** Returns the clockwise rotation in degrees to apply to a raw bitmap: 0, 90, 180 or 270. */
    fun rotationDegrees(exifOrientation: Int): Int = when (exifOrientation) {
        3, 4 -> 180
        6, 5 -> 90
        8, 7 -> 270
        else -> 0
    }

    /**
     * Returns the largest power-of-two sample size such that the region's long edge, after
     * sampling, is still at least [targetLongEdgePx]. Minimum 1.
     */
    fun sampleSize(regionLongEdgePx: Int, targetLongEdgePx: Int): Int {
        var sample = 1
        while (regionLongEdgePx / (sample * 2) >= targetLongEdgePx && regionLongEdgePx / (sample * 2) > 0) {
            sample *= 2
        }
        return sample
    }

    /** Returns the scale at which an image exactly covers a frame of [frameW] x [frameH] px. */
    fun minScale(frameW: Float, frameH: Float, previewW: Int, previewH: Int): Float =
        maxOf(frameW / previewW, frameH / previewH)

    /** Clamps an offset so the scaled image still covers the frame: the result is in [frame - scaled, 0]. */
    fun clampOffset(offset: Float, frame: Float, scaledImage: Float): Float =
        offset.coerceIn(minOf(frame - scaledImage, 0f), 0f)

    /**
     * Converts a live transform (scale and top-left offset in frame pixels) back to a
     * normalised crop rectangle on the preview bitmap.
     */
    fun rectFromTransform(
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        frameW: Float,
        frameH: Float,
        previewW: Int,
        previewH: Int
    ): NormRect {
        val l = -offsetX / (scale * previewW)
        val t = -offsetY / (scale * previewH)
        val r = l + frameW / (scale * previewW)
        val b = t + frameH / (scale * previewH)
        return NormRect(l, t, r, b)
    }

    /** Converts a normalised crop rectangle to a transform (scale, offsetX, offsetY) for the frame. */
    fun transformFromRect(
        rect: NormRect,
        frameW: Float,
        frameH: Float,
        previewW: Int,
        previewH: Int
    ): Triple<Float, Float, Float> {
        val scale = frameW / ((rect.right - rect.left) * previewW)
        val offsetX = -rect.left * scale * previewW
        val offsetY = -rect.top * scale * previewH
        return Triple(scale, offsetX, offsetY)
    }

    /** True for orientations that swap width and height (5, 6, 7, 8). */
    private fun isQuarterTurn(orientation: Int): Boolean = orientation in 5..8
}
