package com.msahil432.multitool.wallpaper

import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.msahil432.multitool.data.AppDatabase
import com.msahil432.multitool.data.WallpaperRepository
import com.msahil432.multitool.data.WallpaperSettingsRepository
import kotlinx.coroutines.test.runTest
import android.net.Uri
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Test renderer that returns a blank bitmap of the requested size; real decoding is covered on device. */
private class FakeRenderer : BitmapRenderer {
    override fun render(file: File, item: com.msahil432.multitool.data.WallpaperItem, targetW: Int, targetH: Int): Bitmap =
        Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
    override fun renderFull(file: File, item: com.msahil432.multitool.data.WallpaperItem, maxLongEdge: Int): Bitmap =
        Bitmap.createBitmap(maxLongEdge, maxLongEdge, Bitmap.Config.ARGB_8888)
}

/**
 * Unit tests for [WallpaperImporter]: byte-identical copies, invalid input cleanup, the 24-photo cap,
 * file deletion and orphan sweeping.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WallpaperImporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var repo: WallpaperRepository
    private lateinit var importer: WallpaperImporter
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = WallpaperRepository(db)
        val settings = WallpaperSettingsRepository(
            PreferenceDataStoreFactory.create(produceFile = { tempFolder.newFile("s.preferences_pb") })
        )
        importer = WallpaperImporter(context, repo, settings, FakeRenderer())
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "wallpapers").deleteRecursively()
    }

    private fun writePng(name: String, w: Int = 64, h: Int = 128): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.RED)
        val file = tempFolder.newFile(name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return file
    }

    @Test
    fun import_copiesOriginalByteForByteAndCreatesThumb() = runTest {
        val src = writePng("photo.png")
        val result = importer.import(listOf(Uri.fromFile(src)))
        assertEquals(1, result.addedIds.size)
        assertEquals(0, result.failed)
        val item = repo.getAll().single()
        assertArrayEquals(src.readBytes(), importer.fileFor(item).readBytes())
        assertTrue(importer.thumbFor(item).exists())
    }

    @Test
    fun import_invalidFileLeavesNoRowOrFiles() = runTest {
        val bogus = tempFolder.newFile("notes.txt").apply { writeText("not an image") }
        val result = importer.import(listOf(Uri.fromFile(bogus)))
        assertEquals(1, result.failed)
        assertTrue(repo.getAll().isEmpty())
        val leftovers = File(context.filesDir, "wallpapers").walkTopDown().filter { it.isFile }.toList()
        assertTrue("Unexpected leftover files: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun import_countsPhotosOverLimit() = runTest {
        repeat(WallpaperRepository.MAX_ITEMS) {
            repo.add(
                com.msahil432.multitool.data.WallpaperItem(
                    fileName = "x$it.jpg", thumbFileName = "t$it.jpg", position = 0,
                    rawWidthPx = 1, rawHeightPx = 1, exifOrientation = 1,
                    cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f,
                    sizeBytes = 1, addedAt = 0
                )
            )
        }
        val a = writePng("a.png")
        val b = writePng("b.png")
        val result = importer.import(listOf(Uri.fromFile(a), Uri.fromFile(b)))
        assertEquals(2, result.skippedOverLimit)
        assertEquals(0, result.addedIds.size)
    }

    @Test
    fun deleteFiles_removesOriginalAndThumb() = runTest {
        importer.import(listOf(Uri.fromFile(writePng("c.png"))))
        val item = repo.getAll().single()
        importer.deleteFiles(item)
        assertFalse(importer.fileFor(item).exists())
        assertFalse(importer.thumbFor(item).exists())
    }

    @Test
    fun sweepOrphans_keepsReferencedFilesOnly() = runTest {
        importer.import(listOf(Uri.fromFile(writePng("d.png"))))
        val item = repo.getAll().single()
        val orphan = File(File(context.filesDir, "wallpapers"), "orphan.jpg").apply { writeText("x") }
        importer.sweepOrphans()
        assertTrue(importer.fileFor(item).exists())
        assertTrue(importer.thumbFor(item).exists())
        assertFalse(orphan.exists())
    }
}
