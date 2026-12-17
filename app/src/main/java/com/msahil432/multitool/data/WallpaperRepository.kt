package com.msahil432.multitool.data

import androidx.room.withTransaction
import com.msahil432.multitool.wallpaper.WallpaperSlotCalculator
import kotlinx.coroutines.flow.Flow

/**
 * Repository for the wallpaper photo list: ordering, custom slot times and crops (spec 27 §4.4).
 *
 * Multi-row writes run inside a Room transaction so the list never ends up half-renumbered.
 * This class never touches files on disk; callers delete files via the importer.
 */
class WallpaperRepository(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis
) {
    /** Limits and shared constants for the wallpaper list. */
    companion object {
        /** Maximum number of photos the user may keep. */
        const val MAX_ITEMS = 24
    }

    private val dao = db.wallpaperDao()

    /** Reactive list of photos ordered by position. */
    val items: Flow<List<WallpaperItem>> = dao.observeAll()

    /** Returns all photos ordered by position. */
    suspend fun getAll(): List<WallpaperItem> = dao.getAll()

    /** Returns the photo with [id], or null. */
    suspend fun getById(id: Long): WallpaperItem? = dao.getById(id)

    /** Returns how many more photos may be added, never less than zero. */
    suspend fun remainingSlots(): Int = (MAX_ITEMS - dao.count()).coerceAtLeast(0)

    /**
     * Appends [item] at the end of the list and returns its row id.
     *
     * The position and [WallpaperItem.addedAt] are set here, not taken from [item].
     * @throws IllegalStateException if the list already holds [MAX_ITEMS] photos.
     */
    suspend fun add(item: WallpaperItem): Long = db.withTransaction {
        check(dao.count() < MAX_ITEMS) { "Wallpaper list is full" }
        dao.insert(item.copy(position = dao.maxPosition() + 1, addedAt = clock()))
    }

    /** Deletes [item] and renumbers the remaining photos to 0..n-1. Does not delete files. */
    suspend fun remove(item: WallpaperItem) = db.withTransaction {
        dao.delete(item)
        renumber()
    }

    /** Swaps [id] with the photo above it. Start times stay with their slots. No-op at the top. */
    suspend fun moveUp(id: Long) = swapWithNeighbour(id, -1)

    /** Swaps [id] with the photo below it. Start times stay with their slots. No-op at the bottom. */
    suspend fun moveDown(id: Long) = swapWithNeighbour(id, +1)

    /** Stores a new crop for [id] together with its regenerated thumbnail file name. */
    suspend fun setCrop(id: Long, left: Float, top: Float, right: Float, bottom: Float, thumbFileName: String) {
        val item = dao.getById(id) ?: return
        dao.update(
            item.copy(
                cropLeft = left,
                cropTop = top,
                cropRight = right,
                cropBottom = bottom,
                thumbFileName = thumbFileName
            )
        )
    }

    /**
     * Sets the CUSTOM start time of [id]'s slot. Returns false, and stores nothing, if the
     * time is not strictly after the previous slot and strictly before the next one.
     */
    suspend fun setCustomStart(id: Long, minuteOfDay: Int): Boolean = db.withTransaction {
        val all = dao.getAll()
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return@withTransaction false
        val prev = all.getOrNull(index - 1)?.customStartMinute
        val next = all.getOrNull(index + 1)?.customStartMinute
        if (prev != null && minuteOfDay <= prev) return@withTransaction false
        if (next != null && minuteOfDay >= next) return@withTransaction false
        dao.update(all[index].copy(customStartMinute = minuteOfDay))
        true
    }

    /** Sets every slot's start time to the equal split for the current list size (spec D6). */
    suspend fun resetCustomToEqualSplit() = db.withTransaction {
        val all = dao.getAll()
        val starts = WallpaperSlotCalculator.equalSplitStarts(all.size)
        dao.updateAll(all.mapIndexed { i, item -> item.copy(customStartMinute = starts[i]) })
    }

    /** True when the stored custom slot times are complete and strictly increasing. */
    suspend fun customTimesValid(): Boolean = WallpaperSlotCalculator.customTimesValid(dao.getAll())

    /** Swaps the photo [id] with its neighbour at [delta] (-1 up, +1 down), keeping start times on slots. */
    private suspend fun swapWithNeighbour(id: Long, delta: Int) = db.withTransaction {
        val all = dao.getAll().toMutableList()
        val index = all.indexOfFirst { it.id == id }
        val target = index + delta
        if (index < 0 || target !in all.indices) return@withTransaction
        val a = all[index]
        val b = all[target]
        // Photos move between slots (D7): each slot keeps its own start time, so the
        // start times are exchanged along with the positions.
        val movedA = a.copy(position = b.position, customStartMinute = b.customStartMinute)
        val movedB = b.copy(position = a.position, customStartMinute = a.customStartMinute)
        dao.updateAll(listOf(movedA, movedB))
    }

    /** Renumbers all photos to contiguous positions 0..n-1 in their current order. */
    private suspend fun renumber() {
        val all = dao.getAll()
        val changed = all.mapIndexedNotNull { i, item ->
            if (item.position != i) item.copy(position = i) else null
        }
        if (changed.isNotEmpty()) dao.updateAll(changed)
    }
}
