package com.msahil432.multitool.wallpaper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.msahil432.multitool.util.Breadcrumbs

/**
 * Re-plans wallpaper rotation when the clock or the timezone changes, so the next change
 * happens at the right local time (spec 27 §6.5).
 */
class WallpaperTimeChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Breadcrumbs.record(
            Breadcrumbs.CAT_WALLPAPER, "Time or timezone changed",
            data = mapOf("action" to intent.action)
        )
        WallpaperScheduler.sync(context)
    }
}
