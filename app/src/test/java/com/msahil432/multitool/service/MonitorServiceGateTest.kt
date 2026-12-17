package com.msahil432.multitool.service

import com.msahil432.multitool.data.WallpaperMode
import com.msahil432.multitool.data.WallpaperSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Truth-table tests for [MonitorServiceGate.shouldRunMonitorService].
 */
class MonitorServiceGateTest {

    private fun wallpaper(enabled: Boolean, mode: WallpaperMode) =
        WallpaperSettings(enabled = enabled, mode = mode)

    @Test
    fun fileCleanupAloneStartsService() {
        assertTrue(MonitorServiceGate.shouldRunMonitorService(true, wallpaper(false, WallpaperMode.HOURLY)))
    }

    @Test
    fun wallpaperUnlockModeStartsServiceWithoutFileCleanup() {
        assertTrue(MonitorServiceGate.shouldRunMonitorService(false, wallpaper(true, WallpaperMode.UNLOCK)))
    }

    @Test
    fun disabledWallpaperOrTimeModeDoesNotStartService() {
        assertFalse(MonitorServiceGate.shouldRunMonitorService(false, wallpaper(false, WallpaperMode.UNLOCK)))
        assertFalse(MonitorServiceGate.shouldRunMonitorService(false, wallpaper(true, WallpaperMode.HOURLY)))
        assertFalse(MonitorServiceGate.shouldRunMonitorService(false, wallpaper(true, WallpaperMode.EQUAL_SPLIT)))
        assertFalse(MonitorServiceGate.shouldRunMonitorService(false, wallpaper(true, WallpaperMode.CUSTOM)))
    }
}
