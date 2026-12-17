package com.msahil432.multitool.wallpaper

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.msahil432.multitool.data.WallpaperItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * Device test for [WallpaperRenderer]: a left-half crop of a two-colour image is only red at the requested size.
 * Runs on a device because Robolectric does not provide a real BitmapRegionDecoder.
 */
@RunWith(AndroidJUnit4::class)
class WallpaperRendererInstrumentedTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun render_leftHalfCropIsOnlyRedAtTargetSize() {
        val src = Bitmap.createBitmap(100, 50, Bitmap.Config.ARGB_8888)
        for (x in 0 until 100) for (y in 0 until 50) {
            src.setPixel(x, y, if (x < 50) Color.RED else Color.BLUE)
        }
        val file = tempFolder.newFile("split.png")
        file.outputStream().use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val item = WallpaperItem(
            fileName = "split.png", thumbFileName = "t.jpg", position = 0,
            rawWidthPx = 100, rawHeightPx = 50, exifOrientation = 1,
            cropLeft = 0f, cropTop = 0f, cropRight = 0.5f, cropBottom = 1f,
            sizeBytes = 1, addedAt = 0
        )
        val out = WallpaperRenderer().render(file, item, 20, 10)
        assertEquals(20, out.width)
        assertEquals(10, out.height)
        assertEquals(Color.RED, out.getPixel(10, 5))
        assertEquals(Color.RED, out.getPixel(19, 9))
    }
}
