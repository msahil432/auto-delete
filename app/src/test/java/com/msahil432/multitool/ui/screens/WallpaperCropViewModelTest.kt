package com.msahil432.multitool.ui.screens

import android.graphics.Bitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.msahil432.multitool.data.AppDatabase
import com.msahil432.multitool.data.WallpaperItem
import com.msahil432.multitool.data.WallpaperRepository
import com.msahil432.multitool.data.WallpaperSettingsRepository
import com.msahil432.multitool.wallpaper.BitmapRenderer
import com.msahil432.multitool.wallpaper.NormRect
import com.msahil432.multitool.wallpaper.WallpaperImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
 * Unit tests for [WallpaperCropViewModel]: saving a crop, skipping, and finishing the journey.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WallpaperCropViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var repo: WallpaperRepository
    private lateinit var settings: WallpaperSettingsRepository
    private lateinit var importer: WallpaperImporter
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private val renderer = object : BitmapRenderer {
        override fun render(file: File, item: WallpaperItem, targetW: Int, targetH: Int): Bitmap =
            Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        override fun renderFull(file: File, item: WallpaperItem, maxLongEdge: Int): Bitmap =
            Bitmap.createBitmap(maxLongEdge, maxLongEdge / 2, Bitmap.Config.ARGB_8888)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            WorkManager.initialize(context, Configuration.Builder().build())
        } catch (_: Exception) {
            // already initialised
        }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = WallpaperRepository(db)
        settings = WallpaperSettingsRepository(
            PreferenceDataStoreFactory.create(produceFile = { tempFolder.newFile("crop.preferences_pb") })
        )
        importer = WallpaperImporter(context, repo, settings, renderer)
        File(context.filesDir, "wallpapers/thumbs").mkdirs()
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
        File(context.filesDir, "wallpapers").deleteRecursively()
    }

    /** Polls in real time until [check] is true, because DataStore and Room work on background threads. */
    private fun waitUntil(check: suspend () -> Boolean) = runBlocking {
        withTimeout(5_000) { while (!check()) delay(10) }
    }

    private suspend fun addPhotos(n: Int): List<Long> {
        repeat(n) { i ->
            repo.add(
                WallpaperItem(
                    fileName = "c$i.jpg", thumbFileName = "c$i-t.jpg", position = 0,
                    rawWidthPx = 10, rawHeightPx = 10, exifOrientation = 1,
                    cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f,
                    sizeBytes = 1, addedAt = 0
                )
            )
        }
        return repo.getAll().map { it.id }
    }

    @Test
    fun save_storesCropAndAdvancesToNextPhoto() = runBlocking {
        val ids = addPhotos(2)
        settings.setScreenSize(1080, 2160)
        val vm = WallpaperCropViewModel(context, ids, repo, importer, renderer, settings)
        waitUntil { vm.state.value.item != null }
        vm.save(NormRect(0.1f, 0.0f, 0.6f, 1.0f))
        waitUntil { vm.state.value.index == 1 && vm.state.value.item != null }
        val stored = repo.getById(ids[0])!!
        assertEquals(0.1f, stored.cropLeft, 1e-6f)
        assertEquals(0.6f, stored.cropRight, 1e-6f)
        assertTrue(importer.thumbFor(stored).name != "c0-t.jpg")
    }

    @Test
    fun skip_keepsStoredCropAndFinishesOnLastPhoto() = runBlocking {
        val ids = addPhotos(1)
        settings.setScreenSize(1080, 2160)
        val vm = WallpaperCropViewModel(context, ids, repo, importer, renderer, settings)
        waitUntil { vm.state.value.item != null }
        vm.skip()
        waitUntil { vm.state.value.finished }
        assertEquals(0f, repo.getById(ids[0])!!.cropLeft, 1e-6f)
    }
}
