package com.msahil432.multitool.ui.screens

import android.graphics.Bitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.msahil432.multitool.MultiToolApp
import com.msahil432.multitool.data.AppDatabase
import com.msahil432.multitool.data.WallpaperItem
import com.msahil432.multitool.data.WallpaperMode
import com.msahil432.multitool.data.WallpaperRepository
import com.msahil432.multitool.data.WallpaperSettingsRepository
import com.msahil432.multitool.wallpaper.BitmapRenderer
import com.msahil432.multitool.wallpaper.WallpaperImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

/**
 * Unit tests for [WallpaperViewModel]: CUSTOM prefill, rejected overlapping times and schedule labels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WallpaperViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var repo: WallpaperRepository
    private lateinit var settings: WallpaperSettingsRepository
    private lateinit var vm: WallpaperViewModel
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before
    fun setUp() {
        // DataStore and Room do real I/O, so the test waits in real time (see waitUntil).
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            WorkManager.initialize(context, Configuration.Builder().build())
        } catch (_: Exception) {
            // already initialised
        }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = WallpaperRepository(db)
        settings = WallpaperSettingsRepository(
            PreferenceDataStoreFactory.create(produceFile = { tempFolder.newFile("vm.preferences_pb") })
        )
        val renderer = object : BitmapRenderer {
            override fun render(file: File, item: WallpaperItem, targetW: Int, targetH: Int): Bitmap =
                Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            override fun renderFull(file: File, item: WallpaperItem, maxLongEdge: Int): Bitmap =
                Bitmap.createBitmap(maxLongEdge, maxLongEdge, Bitmap.Config.ARGB_8888)
        }
        val importer = WallpaperImporter(context, repo, settings, renderer)
        vm = WallpaperViewModel(context, repo, settings, importer)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private suspend fun addPhotos(n: Int) {
        repeat(n) { i ->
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

    /** Polls [check] in real time until it is true, because DataStore and Room write on background threads. */
    private fun waitUntil(check: suspend () -> Boolean) = runBlocking {
        withTimeout(5_000) {
            while (!check()) delay(10)
        }
    }

    @Test
    fun switchingToCustom_prefillsEqualSplit() = runBlocking {
        addPhotos(4)
        vm.setMode(WallpaperMode.CUSTOM)
        waitUntil { settings.settings.first().mode == WallpaperMode.CUSTOM }
        waitUntil { repo.customTimesValid() }
        assertEquals(listOf(0, 360, 720, 1080), repo.getAll().map { it.customStartMinute })
    }

    @Test
    fun overlappingCustomTime_emitsMessageAndStoresNothing() = runBlocking {
        addPhotos(3)
        repo.resetCustomToEqualSplit() // 0, 480, 960
        val events = mutableListOf<WallpaperUiEvent>()
        val collector = launch { vm.events.collect { events += it } }
        val middle = repo.getAll()[1]
        vm.setCustomStart(middle.id, 0)
        waitUntil { events.any { it is WallpaperUiEvent.Message } }
        assertEquals(480, repo.getById(middle.id)!!.customStartMinute)
        collector.cancel()
    }

    @Test
    fun scheduleLabel_showsRangeForEachEqualSplitRow() = runBlocking {
        addPhotos(4)
        vm.setMode(WallpaperMode.EQUAL_SPLIT)
        waitUntil { settings.settings.first().mode == WallpaperMode.EQUAL_SPLIT }
        val collector = launch { vm.items.collect { } }
        waitUntil { vm.items.value.size == 4 }
        assertTrue(vm.items.value.all { it.scheduleLabel.contains("–") })
        collector.cancel()
    }
}
