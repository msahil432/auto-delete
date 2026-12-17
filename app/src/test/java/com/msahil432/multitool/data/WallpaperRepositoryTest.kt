package com.msahil432.multitool.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [WallpaperRepository]: adding up to 24 photos, renumbering, swaps and custom slot times.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WallpaperRepositoryTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: WallpaperRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = WallpaperRepository(db, clock = { 1_000L })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun photo(name: String) = WallpaperItem(
        fileName = "$name.jpg", thumbFileName = "$name-t.jpg", position = 0,
        rawWidthPx = 100, rawHeightPx = 100, exifOrientation = 1,
        cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f,
        sizeBytes = 1L, addedAt = 0L
    )

    @Test
    fun add_assignsContiguousPositionsAndTimestamp() = runTest {
        repo.add(photo("a"))
        repo.add(photo("b"))
        val all = repo.getAll()
        assertEquals(listOf(0, 1), all.map { it.position })
        assertEquals(1_000L, all.first().addedAt)
    }

    @Test(expected = IllegalStateException::class)
    fun add_rejectsTwentyFifthPhoto() = runTest {
        repeat(WallpaperRepository.MAX_ITEMS) { repo.add(photo("p$it")) }
        assertEquals(0, repo.remainingSlots())
        repo.add(photo("overflow"))
    }

    @Test
    fun remove_renumbersRemainingPhotos() = runTest {
        repo.add(photo("a")); repo.add(photo("b")); repo.add(photo("c"))
        repo.remove(repo.getAll()[0])
        assertEquals(listOf(0, 1), repo.getAll().map { it.position })
        assertEquals(listOf("b.jpg", "c.jpg"), repo.getAll().map { it.fileName })
    }

    @Test
    fun moveUp_atTopIsNoOp_andMoveDownSwaps() = runTest {
        repo.add(photo("a")); repo.add(photo("b"))
        val (first, second) = repo.getAll()
        repo.moveUp(first.id)
        assertEquals(listOf("a.jpg", "b.jpg"), repo.getAll().map { it.fileName })
        repo.moveDown(first.id)
        assertEquals(listOf("b.jpg", "a.jpg"), repo.getAll().map { it.fileName })
        assertEquals(second.id, repo.getAll()[0].id)
    }

    @Test
    fun moveDown_keepsCustomStartOnSlot() = runTest {
        repo.add(photo("a")); repo.add(photo("b"))
        repo.resetCustomToEqualSplit()
        val before = repo.getAll().map { it.customStartMinute }
        repo.moveDown(repo.getAll()[0].id)
        assertEquals(before, repo.getAll().map { it.customStartMinute })
        assertEquals(listOf("b.jpg", "a.jpg"), repo.getAll().map { it.fileName })
    }

    @Test
    fun setCustomStart_rejectsTimesOutsideNeighbours() = runTest {
        repo.add(photo("a")); repo.add(photo("b")); repo.add(photo("c"))
        repo.resetCustomToEqualSplit() // 0, 480, 960
        val middle = repo.getAll()[1]
        assertFalse(repo.setCustomStart(middle.id, 0))
        assertFalse(repo.setCustomStart(middle.id, 960))
        assertTrue(repo.setCustomStart(middle.id, 600))
        assertEquals(600, repo.getById(middle.id)!!.customStartMinute)
    }

    @Test
    fun resetCustomToEqualSplit_writesSlotTimes() = runTest {
        repeat(4) { repo.add(photo("p$it")) }
        repo.resetCustomToEqualSplit()
        assertEquals(listOf(0, 360, 720, 1080), repo.getAll().map { it.customStartMinute })
        assertTrue(repo.customTimesValid())
    }

    @Test
    fun setCrop_storesRectAndThumb() = runTest {
        repo.add(photo("a"))
        val id = repo.getAll()[0].id
        repo.setCrop(id, 0.1f, 0.2f, 0.5f, 0.9f, "new-t.jpg")
        val stored = repo.getById(id)!!
        assertEquals(0.1f, stored.cropLeft, 1e-6f)
        assertEquals("new-t.jpg", stored.thumbFileName)
        assertNull(stored.customStartMinute)
    }

    @Test
    fun items_flowEmitsOrderedList() = runTest {
        repo.add(photo("a")); repo.add(photo("b"))
        assertEquals(2, repo.items.first().size)
    }
}
