package com.msahil432.multitool.wallpaper

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.BitmapRegionDecoder
import com.msahil432.multitool.data.WallpaperItem
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Renders stored photos into upright bitmaps. An interface so that importers and rotators
 * can be unit-tested without a real region decoder (spec 27 §5.2).
 */
interface BitmapRenderer {
    /** Renders [item]'s crop of [file] at exactly [targetW] x [targetH] pixels. Caller recycles the result. */
    fun render(file: File, item: WallpaperItem, targetW: Int, targetH: Int): Bitmap

    /** Renders the whole upright image with its long edge at most [maxLongEdge]. Caller recycles the result. */
    fun renderFull(file: File, item: WallpaperItem, maxLongEdge: Int): Bitmap
}

/**
 * Production [BitmapRenderer] that decodes only the cropped region, so memory stays bounded
 * even for very large photos. Callers own the returned bitmap and must recycle it.
 */
class WallpaperRenderer : BitmapRenderer {

    /**
     * Renders [item]'s crop of [file] at exactly [targetW] x [targetH] pixels, upright.
     *
     * @throws IOException if the file cannot be decoded as an image.
     */
    override fun render(file: File, item: WallpaperItem, targetW: Int, targetH: Int): Bitmap {
        val crop = NormRect(item.cropLeft, item.cropTop, item.cropRight, item.cropBottom)
        val raw = CropMath.orientedToRaw(crop, item.exifOrientation)
        val rawW = item.rawWidthPx
        val rawH = item.rawHeightPx
        val left = (raw.left * rawW).roundToInt().coerceIn(0, rawW - 1)
        val top = (raw.top * rawH).roundToInt().coerceIn(0, rawH - 1)
        val right = (raw.right * rawW).roundToInt().coerceIn(left + 1, rawW)
        val bottom = (raw.bottom * rawH).roundToInt().coerceIn(top + 1, rawH)
        val rect = Rect(left, top, right, bottom)

        val sample = CropMath.sampleSize(max(rect.width(), rect.height()), max(targetW, targetH))
        val decoder = BitmapRegionDecoder.newInstance(file.absolutePath)
            ?: throw IOException("Cannot open image region decoder")
        val region = try {
            decoder.decodeRegion(rect, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IOException("Cannot decode image region")
        } finally {
            decoder.recycle()
        }

        val degrees = CropMath.rotationDegrees(item.exifOrientation)
        val upright = if (degrees == 0) {
            region
        } else {
            val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
            Bitmap.createBitmap(region, 0, 0, region.width, region.height, matrix, true).also { region.recycle() }
        }
        val scaled = Bitmap.createScaledBitmap(upright, targetW, targetH, true)
        if (scaled !== upright) upright.recycle()
        return scaled
    }

    /**
     * Renders the whole upright image, long edge at most [maxLongEdge], for the crop screen.
     * Callers own the returned bitmap and must recycle it.
     */
    override fun renderFull(file: File, item: WallpaperItem, maxLongEdge: Int): Bitmap {
        val (ow, oh) = CropMath.orientedSize(item.rawWidthPx, item.rawHeightPx, item.exifOrientation)
        val w: Int
        val h: Int
        if (ow >= oh) {
            w = minOf(maxLongEdge, ow)
            h = (w.toFloat() * oh / ow).roundToInt().coerceAtLeast(1)
        } else {
            h = minOf(maxLongEdge, oh)
            w = (h.toFloat() * ow / oh).roundToInt().coerceAtLeast(1)
        }
        return render(file, item.copy(cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f), w, h)
    }
}
