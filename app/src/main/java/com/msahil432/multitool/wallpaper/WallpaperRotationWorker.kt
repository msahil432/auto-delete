package com.msahil432.multitool.wallpaper

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.msahil432.multitool.util.Breadcrumbs
import io.sentry.Sentry

/**
 * Applies the photo for the current time, then schedules the next boundary (spec 27 §6.3).
 *
 * Never returns a retry: the next scheduled run or unlock corrects anything that was missed.
 */
class WallpaperRotationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    /** Runs one rotation check and chains the next one. Always reports success. */
    override suspend fun doWork(): Result {
        Breadcrumbs.record(Breadcrumbs.CAT_WALLPAPER, "Rotation worker run started")
        try {
            WallpaperComponents.rotator(applicationContext).applyForNow(WallpaperRotator.Reason.WORKER)
            WallpaperScheduler.scheduleNext(applicationContext)
        } catch (e: Exception) {
            Sentry.captureException(e)
        }
        return Result.success()
    }
}
