package com.msahil432.multitool.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One user-selected wallpaper photo, stored as an unchanged private copy of the original.
 *
 * The original bytes live in `filesDir/wallpapers/`; the row holds the list position,
 * the optional custom start time of its slot, and the crop rectangle (spec 27 §4.1).
 */
@Entity(tableName = "wallpaper_items", indices = [Index("position")])
data class WallpaperItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** File name (not path) inside `filesDir/wallpapers/`. Original bytes, untouched. */
    val fileName: String,
    /** File name inside `filesDir/wallpapers/thumbs/`, rendered with the current crop. */
    val thumbFileName: String,
    /** 0-based, contiguous list order (the slot). Used by every mode. */
    val position: Int,
    /** CUSTOM mode: minute of day (0..1439) this slot starts. Stays with the slot on reorder. */
    val customStartMinute: Int? = null,
    /** Width of the encoded image as stored, before EXIF rotation. */
    val rawWidthPx: Int,
    /** Height of the encoded image as stored, before EXIF rotation. */
    val rawHeightPx: Int,
    /** EXIF orientation constant (1 = normal). */
    val exifOrientation: Int,
    /** Crop left edge, normalised 0..1, in oriented (upright) image space. */
    val cropLeft: Float,
    /** Crop top edge, normalised 0..1, in oriented image space. */
    val cropTop: Float,
    /** Crop right edge, normalised 0..1, in oriented image space. */
    val cropRight: Float,
    /** Crop bottom edge, normalised 0..1, in oriented image space. */
    val cropBottom: Float,
    /** Size of the stored original file in bytes. */
    val sizeBytes: Long,
    /** Epoch millis when the photo was added. */
    val addedAt: Long
)

/**
 * How the wallpaper is rotated. Persisted by name in the wallpaper DataStore.
 */
enum class WallpaperMode {
    /** Next photo on every device unlock, at most once per 15 minutes. */
    UNLOCK,
    /** Next photo at the top of every hour. */
    HOURLY,
    /** Day split into N equal slots starting at 00:00. */
    EQUAL_SPLIT,
    /** Each slot has its own user-editable start time. */
    CUSTOM
}

/**
 * Which system wallpaper(s) receive the photo.
 */
enum class WallpaperTarget {
    /** Home screen only. */
    HOME,
    /** Lock screen only. */
    LOCK,
    /** Both home and lock screen. */
    BOTH
}
