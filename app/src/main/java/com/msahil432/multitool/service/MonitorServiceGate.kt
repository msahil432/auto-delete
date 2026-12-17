package com.msahil432.multitool.service

import android.content.Context
import android.content.Intent
import android.os.Build
import com.msahil432.multitool.data.WallpaperMode
import com.msahil432.multitool.data.WallpaperSettings
import io.sentry.Sentry

/**
 * Decides whether [FileMonitorService] must run, and starts it (spec 27 §7, decision D2).
 */
object MonitorServiceGate {

    /**
     * True when the service is needed: File Cleanup is on, or wallpaper rotation is on in UNLOCK mode,
     * since only the running service can receive device-unlock broadcasts.
     */
    fun shouldRunMonitorService(fileCleanup: Boolean, wallpaper: WallpaperSettings): Boolean =
        fileCleanup || (wallpaper.enabled && wallpaper.mode == WallpaperMode.UNLOCK)

    /** Starts [FileMonitorService] as a foreground service, reporting (not throwing) any refusal. */
    fun startMonitorService(context: Context) {
        val serviceIntent = Intent(context, FileMonitorService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                context.startForegroundService(serviceIntent)
            } catch (e: Exception) {
                // Ignore if not allowed in background
                Sentry.captureException(e)
            }
        } else {
            context.startService(serviceIntent)
        }
    }
}
