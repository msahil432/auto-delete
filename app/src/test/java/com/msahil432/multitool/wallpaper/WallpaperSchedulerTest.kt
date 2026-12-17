package com.msahil432.multitool.wallpaper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [WallpaperScheduler]: sync enqueues the unique chain, cancel removes it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WallpaperSchedulerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        try {
            WorkManager.initialize(context, Configuration.Builder().build())
        } catch (_: Exception) {
            // Already initialised by another test in this JVM.
        }
    }

    @Test
    fun sync_enqueuesUniqueRotationWork() {
        WallpaperScheduler.sync(context)
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(WallpaperScheduler.WORK_NAME).get()
        assertTrue(infos.isNotEmpty())
    }

    @Test
    fun cancel_removesRotationWork() {
        WallpaperScheduler.sync(context)
        WallpaperScheduler.cancel(context)
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(WallpaperScheduler.WORK_NAME).get()
        assertTrue(infos.all { it.state.isFinished })
        assertEquals("wallpaper_rotation", WallpaperScheduler.WORK_NAME)
    }
}
