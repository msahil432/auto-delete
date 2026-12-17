package com.msahil432.multitool.wallpaper

import android.graphics.Bitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.msahil432.multitool.data.AppDatabase
import com.msahil432.multitool.data.WallpaperItem
import com.msahil432.multitool.data.WallpaperMode
import com.msahil432.multitool.data.WallpaperRepository
import com.msahil432.multitool.data.WallpaperSettingsRepository
import com.msahil432.multitool.data.WallpaperTarget
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.ZoneId

/**
 * Unit tests for [WallpaperRotator]: time modes, the unlock sequence and gap, failure handling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WallpaperRotatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var repo: WallpaperRepository
    private lateinit var settings: WallpaperSettingsRepository
    private lateinit var photos: File
    private var now = 0L
    /** File names of the photos that were applied, in order. */
    private val applied = mutableListOf<String>()
    private var failApply = false
    private var nextFileName: String? = null

    /** Renderer that returns a blank bitmap of the requested size, so no decoder is needed. */
    private val renderer = object : BitmapRenderer {
        override fun render(file: File, item: WallpaperItem, targetW: Int, targetH: Int): Bitmap {
            nextFileName = item.fileName
            return Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        }
        override fun renderFull(file: File, item: WallpaperItem, maxLongEdge: Int): Bitmap =
            Bitmap.createBitmap(maxLongEdge, maxLongEdge, Bitmap.Config.ARGB_8888)
    }

    /** Applier that records the item it was asked to set, or fails on demand. */
    private val applier = object : WallpaperApplier {
        override fun apply(bitmap: Bitmap, target: WallpaperTarget) {
            if (failApply) throw IOException("boom")
            applied += nextFileName ?: "unknown"
        }
    }

    private lateinit var rotator: WallpaperRotator

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = WallpaperRepository(db, clock = { now })
        settings = WallpaperSettingsRepository(
            PreferenceDataStoreFactory.create(produceFile = { tempFolder.newFile("rot.preferences_pb") })
        )
        photos = tempFolder.newFolder("photos")
        rotator = WallpaperRotator(
            repo = repo,
            settings = settings,
            renderer = renderer,
            applier = applier,
            fileFor = { File(photos, it.fileName) },
            clock = { now },
            zone = { ZoneId.of("Europe/London") }
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun addPhotos(n: Int) {
        repeat(n) { i ->
            File(photos, "p$i.jpg").writeText("x")
            repo.add(
                WallpaperItem(
                    fileName = "p$i.jpg", thumbFileName = "t$i.jpg", position = 0,
                    rawWidthPx = 10, rawHeightPx = 10, exifOrientation = 1,
                    cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f,
                    sizeBytes = 1, addedAt = 0
                )
            )
        }
    }

    private suspend fun enable(mode: WallpaperMode) {
        settings.setEnabled(true)
        settings.setMode(mode)
        settings.setTarget(WallpaperTarget.BOTH)
        settings.setScreenSize(1080, 1920)
    }

    private fun atLondon(hour: Int, minute: Int): Long =
        java.time.ZonedDateTime.of(2026, 6, 1, hour, minute, 0, 0, ZoneId.of("Europe/London"))
            .toInstant().toEpochMilli()

    @Test
    fun disabledOrEmpty_appliesNothing() = runTest {
        now = atLondon(7, 0)
        rotator.applyForNow(WallpaperRotator.Reason.WORKER)
        assertTrue(applied.isEmpty())
        enable(WallpaperMode.EQUAL_SPLIT)
        rotator.applyForNow(WallpaperRotator.Reason.WORKER)
        assertTrue(applied.isEmpty())
    }

    @Test
    fun equalSplit_appliesOnceThenSkipsSamePhoto() = runTest {
        addPhotos(4)
        enable(WallpaperMode.EQUAL_SPLIT)
        now = atLondon(7, 0)
        rotator.applyForNow(WallpaperRotator.Reason.WORKER)
        rotator.applyForNow(WallpaperRotator.Reason.WORKER)
        assertEquals(1, applied.size)
        rotator.applyForNow(WallpaperRotator.Reason.APPLY_NOW, force = true)
        assertEquals(2, applied.size)
    }

    @Test
    fun unlock_cyclesThroughPhotosWhenGapPasses() = runTest {
        addPhotos(2)
        enable(WallpaperMode.UNLOCK)
        now = atLondon(9, 0)
        rotator.onUnlock()
        now += 20 * 60_000
        rotator.onUnlock()
        now += 20 * 60_000
        rotator.onUnlock()
        assertEquals(listOf("p0.jpg", "p1.jpg", "p0.jpg"), applied)
        assertEquals(2L, settings.settings.first().unlockCount)
    }

    @Test
    fun unlock_respectsFifteenMinuteGap() = runTest {
        addPhotos(2)
        enable(WallpaperMode.UNLOCK)
        now = atLondon(9, 0)
        rotator.onUnlock()
        now += 60_000
        rotator.onUnlock()
        assertEquals(1, applied.size)
    }

    @Test
    fun applierFailure_doesNotCrashOrAdvance() = runTest {
        addPhotos(2)
        enable(WallpaperMode.UNLOCK)
        failApply = true
        now = atLondon(9, 0)
        rotator.onUnlock()
        assertTrue(applied.isEmpty())
        assertEquals(-1L, settings.settings.first().unlockCount)
    }

    @Test
    fun missingFile_isSkippedWithoutCrash() = runTest {
        addPhotos(1)
        File(photos, "p0.jpg").delete()
        enable(WallpaperMode.HOURLY)
        now = atLondon(9, 0)
        rotator.applyForNow(WallpaperRotator.Reason.WORKER)
        assertTrue(applied.isEmpty())
    }
}
