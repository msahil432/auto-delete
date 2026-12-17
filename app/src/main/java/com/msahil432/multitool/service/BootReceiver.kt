package com.msahil432.multitool.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.msahil432.multitool.MultiToolApp
import com.msahil432.multitool.data.GeofenceRepository
import com.msahil432.multitool.location.GeofenceManager
import com.msahil432.multitool.tracking.UsageCollectorWorker
import com.msahil432.multitool.util.Breadcrumbs
import io.sentry.Sentry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * [BroadcastReceiver] triggered on system boot to restart the file monitor service,
 * schedule usage tracking work, and re-register geofences.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Breadcrumbs.record(
                category = Breadcrumbs.CAT_SYSTEM,
                message = "BootReceiver: BOOT_COMPLETED received, restarting services & workers"
            )
            val serviceIntent = Intent(context, FileMonitorService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }

            UsageCollectorWorker.schedule(context)
            com.msahil432.multitool.wallpaper.WallpaperScheduler.sync(context)

            val app = context.applicationContext as? MultiToolApp
            if (app != null) {
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val geofenceRepo = GeofenceRepository(app.database.geofenceDao())
                        val geofenceManager = GeofenceManager(context)
                        geofenceManager.reRegisterAll(geofenceRepo)
                    } catch (e: Exception) {
                        Log.e("BootReceiver", "Failed to re-register geofences on boot", e)
                        Sentry.captureException(e)
                    } finally {
                        pendingResult?.finish()
                    }
                }
            }
        }
    }
}

