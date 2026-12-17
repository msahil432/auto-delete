package com.msahil432.multitool.wallpaper

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.msahil432.multitool.data.WallpaperMode
import kotlinx.coroutines.flow.first
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Enqueues [WallpaperRotationWorker] runs (spec 27 §6.4).
 *
 * Time-based modes chain one run per boundary: each run applies the current photo and then
 * enqueues the next boundary. UNLOCK mode and a disabled rotation schedule nothing.
 */
object WallpaperScheduler {

    /** Unique WorkManager name for the rotation chain. */
    const val WORK_NAME = "wallpaper_rotation"

    /** Grace after each boundary so the next run lands after the change. */
    private const val BOUNDARY_GRACE_MS = 5_000L

    /**
     * Cancels any pending chain and runs the worker now. Call after any settings, list or crop
     * change, on boot, and on time or timezone change.
     */
    fun sync(context: Context) {
        val request = OneTimeWorkRequestBuilder<WallpaperRotationWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Enqueues the next run at the next change boundary. Called by the worker at the end of each run.
     * Uses APPEND_OR_REPLACE so it never cancels the run that is calling it.
     */
    suspend fun scheduleNext(context: Context) {
        val s = WallpaperComponents.settings(context).settings.first()
        if (!s.enabled || s.mode == WallpaperMode.UNLOCK) return
        val items = WallpaperComponents.repository(context).getAll()
        val now = ZonedDateTime.now(ZoneId.systemDefault())
        val nextAt = WallpaperSlotCalculator.nextChangeAt(s.mode, items, now) ?: return
        val delay = (nextAt - System.currentTimeMillis()).coerceAtLeast(0) + BOUNDARY_GRACE_MS
        val request = OneTimeWorkRequestBuilder<WallpaperRotationWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Cancels the rotation chain, for example when the feature is turned off. */
    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }
}
