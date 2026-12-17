package com.msahil432.multitool.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Room Data Access Object for wallpaper photo rows.
 */
@Dao
interface WallpaperDao {
    /** Returns a [Flow] of all wallpaper photos ordered by list position. */
    @Query("SELECT * FROM wallpaper_items ORDER BY position ASC")
    fun observeAll(): Flow<List<WallpaperItem>>

    /** Synchronously returns all wallpaper photos ordered by list position. */
    @Query("SELECT * FROM wallpaper_items ORDER BY position ASC")
    suspend fun getAll(): List<WallpaperItem>

    /** Returns the photo with [id], or null if it does not exist. */
    @Query("SELECT * FROM wallpaper_items WHERE id = :id")
    suspend fun getById(id: Long): WallpaperItem?

    /** Returns the number of wallpaper photos stored. */
    @Query("SELECT COUNT(*) FROM wallpaper_items")
    suspend fun count(): Int

    /** Returns the highest list position in use, or -1 if the list is empty. */
    @Query("SELECT COALESCE(MAX(position), -1) FROM wallpaper_items")
    suspend fun maxPosition(): Int

    /** Inserts a photo and returns its row ID. */
    @Insert
    suspend fun insert(item: WallpaperItem): Long

    /** Updates a single photo row. */
    @Update
    suspend fun update(item: WallpaperItem)

    /** Updates several photo rows in one call. */
    @Update
    suspend fun updateAll(items: List<WallpaperItem>)

    /** Deletes a photo row. Does not touch files on disk. */
    @Delete
    suspend fun delete(item: WallpaperItem)
}
