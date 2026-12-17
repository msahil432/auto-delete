package com.msahil432.multitool.wallpaper

import android.content.Context
import com.msahil432.multitool.MultiToolApp
import com.msahil432.multitool.data.WallpaperRepository
import com.msahil432.multitool.data.WallpaperSettingsRepository
import com.msahil432.multitool.wallpaperDataStore

/**
 * Builds wallpaper collaborators from the application context. The app has no DI framework (AGENTS.md §1),
 * so this is the one place that wires them together for workers, receivers and services.
 */
object WallpaperComponents {

    /** Returns the photo list repository backed by the app database. */
    fun repository(context: Context): WallpaperRepository =
        WallpaperRepository((context.applicationContext as MultiToolApp).database)

    /** Returns the wallpaper settings repository backed by its own DataStore file. */
    fun settings(context: Context): WallpaperSettingsRepository =
        WallpaperSettingsRepository(context.applicationContext.wallpaperDataStore)

    /** Returns the renderer that turns originals into upright bitmaps. */
    fun renderer(): WallpaperRenderer = WallpaperRenderer()

    /** Returns the importer for adding, removing and re-cropping photos. */
    fun importer(context: Context): WallpaperImporter =
        WallpaperImporter(context.applicationContext, repository(context), settings(context), WallpaperRenderer())

    /** Returns a rotator wired to the system wallpaper service. */
    fun rotator(context: Context): WallpaperRotator {
        val app = context.applicationContext
        return WallpaperRotator(
            repo = repository(app),
            settings = settings(app),
            renderer = WallpaperRenderer(),
            applier = SystemWallpaperApplier(app),
            fileFor = { WallpaperImporter.fileFor(app, it) }
        )
    }
}
