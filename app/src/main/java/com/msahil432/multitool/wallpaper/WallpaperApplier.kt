package com.msahil432.multitool.wallpaper

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import com.msahil432.multitool.data.WallpaperTarget
import java.io.IOException

/**
 * Sets the system wallpaper. An interface so that the rotator can be tested without WallpaperManager (spec 27 §6.1).
 */
interface WallpaperApplier {
    /** Sets [bitmap] as the wallpaper for [target]. Throws on failure. */
    fun apply(bitmap: Bitmap, target: WallpaperTarget)
}

/**
 * Production [WallpaperApplier] that calls [WallpaperManager.setBitmap].
 *
 * It receives an already cropped, upright, screen-sized bitmap, never the original photo,
 * because the system would ignore EXIF rotation and the user's crop.
 */
class SystemWallpaperApplier(private val context: Context) : WallpaperApplier {
    override fun apply(bitmap: Bitmap, target: WallpaperTarget) {
        val flags = when (target) {
            WallpaperTarget.HOME -> WallpaperManager.FLAG_SYSTEM
            WallpaperTarget.LOCK -> WallpaperManager.FLAG_LOCK
            WallpaperTarget.BOTH -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
        }
        val manager = WallpaperManager.getInstance(context)
        if (!manager.isWallpaperSupported) throw IOException("Wallpaper not supported on this device")
        manager.setBitmap(bitmap, null, true, flags)
    }
}
