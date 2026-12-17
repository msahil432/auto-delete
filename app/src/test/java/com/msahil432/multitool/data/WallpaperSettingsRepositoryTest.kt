package com.msahil432.multitool.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [WallpaperSettingsRepository]: defaults, round trips and invalid enum fallback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WallpaperSettingsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun repo(): WallpaperSettingsRepository {
        val store = PreferenceDataStoreFactory.create(
            produceFile = { tempFolder.newFile("wallpaper_test_${System.nanoTime()}.preferences_pb") }
        )
        return WallpaperSettingsRepository(store)
    }

    @Test
    fun defaults_areDisabledEqualSplitBoth() = runTest {
        val s = repo().settings.first()
        assertEquals(false, s.enabled)
        assertEquals(WallpaperMode.EQUAL_SPLIT, s.mode)
        assertEquals(WallpaperTarget.BOTH, s.target)
        assertEquals(false, s.shuffle)
        assertEquals(-1L, s.lastAppliedId)
        assertEquals(-1L, s.unlockCount)
        assertEquals(0, s.screenWidthPx)
    }

    @Test
    fun roundTrip_storesEveryField() = runTest {
        val r = repo()
        r.setEnabled(true)
        r.setMode(WallpaperMode.CUSTOM)
        r.setTarget(WallpaperTarget.LOCK)
        r.setShuffle(true)
        r.setLastApplied(42L, 1_000L)
        r.setUnlockCount(7L)
        r.setScreenSize(1080, 2400)
        val s = r.settings.first()
        assertEquals(true, s.enabled)
        assertEquals(WallpaperMode.CUSTOM, s.mode)
        assertEquals(WallpaperTarget.LOCK, s.target)
        assertEquals(true, s.shuffle)
        assertEquals(42L, s.lastAppliedId)
        assertEquals(1_000L, s.lastAppliedAt)
        assertEquals(7L, s.unlockCount)
        assertEquals(1080, s.screenWidthPx)
        assertEquals(2400, s.screenHeightPx)
    }

    @Test
    fun invalidEnumString_fallsBackToDefault() = runTest {
        val store = PreferenceDataStoreFactory.create(
            produceFile = { tempFolder.newFile("wallpaper_bad_${System.nanoTime()}.preferences_pb") }
        )
        store.edit { it[stringPreferencesKey("mode")] = "NOT_A_MODE" }
        val s = WallpaperSettingsRepository(store).settings.first()
        assertEquals(WallpaperMode.EQUAL_SPLIT, s.mode)
    }
}
