package com.msahil432.multitool.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import android.webkit.MimeTypeMap
import com.msahil432.multitool.data.WallpaperItem
import com.msahil432.multitool.data.WallpaperRepository
import com.msahil432.multitool.data.WallpaperSettingsRepository
import com.msahil432.multitool.util.Breadcrumbs
import io.sentry.Sentry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Copies picked photos into app-private storage, creates thumbnails, and deletes files
 * when photos are removed (spec 27 §5.1).
 *
 * Originals are copied byte-for-byte. Nothing here re-encodes the original.
 */
class WallpaperImporter(
    private val context: Context,
    private val repo: WallpaperRepository,
    private val settings: WallpaperSettingsRepository,
    private val renderer: BitmapRenderer,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    /** Outcome of one [import] call. */
    data class ImportResult(val addedIds: List<Long>, val failed: Int, val skippedOverLimit: Int)

    /** Folder holding the original photo copies. */
    private val photoDir: File get() = photoDirOf(context)

    /** Folder holding the thumbnails, inside [photoDir]. */
    private val thumbDir: File get() = File(photoDir, "thumbs")

    /** Returns the file of the original copy for [item]. */
    fun fileFor(item: WallpaperItem): File = fileFor(context, item)

    /** Returns the thumbnail file for [item]. */
    fun thumbFor(item: WallpaperItem): File = File(thumbDir, item.thumbFileName)

    /**
     * Imports [uris] one at a time, stopping at the 24-photo limit.
     * Failed photos are counted and leave no files behind.
     */
    suspend fun import(uris: List<Uri>): ImportResult = withContext(ioDispatcher) {
        Breadcrumbs.record(Breadcrumbs.CAT_WALLPAPER, "Import started", data = mapOf("requested" to uris.size))
        val addedIds = mutableListOf<Long>()
        var failed = 0
        var skipped = 0
        for (uri in uris) {
            if (repo.remainingSlots() == 0) {
                skipped++
                continue
            }
            try {
                addedIds += importOne(uri)
            } catch (e: Exception) {
                Sentry.captureException(e)
                failed++
            } catch (e: OutOfMemoryError) {
                Sentry.captureException(e)
                failed++
            }
        }
        Breadcrumbs.record(
            Breadcrumbs.CAT_WALLPAPER, "Import finished",
            data = mapOf("added" to addedIds.size, "failed" to failed, "skipped" to skipped)
        )
        ImportResult(addedIds, failed, skipped)
    }

    /** Copies, validates and records one photo, deleting partial files on any failure. */
    private suspend fun importOne(uri: Uri): Long {
        photoDir.mkdirs()
        thumbDir.mkdirs()
        val uuid = UUID.randomUUID().toString()
        val ext = extensionFor(uri)
        val fileName = "$uuid.$ext"
        val thumbName = "$uuid.jpg"
        val dest = File(photoDir, fileName)
        val destTmp = File(photoDir, "$fileName.tmp")
        val thumb = File(thumbDir, thumbName)
        val thumbTmp = File(thumbDir, "$thumbName.tmp")
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No stream for photo")
            input.use { src -> destTmp.outputStream().use { dst -> src.copyTo(dst) } }
            if (!destTmp.renameTo(dest)) throw IOException("Cannot finalise photo copy")

            // Read through closed streams: an open handle would block deleting the file on cleanup.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            dest.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Not an image" }

            val orientation = dest.inputStream().use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            }
            val (orientedW, orientedH) = CropMath.orientedSize(bounds.outWidth, bounds.outHeight, orientation)
            val screen = settings.settings.first()
            val crop = if (screen.screenWidthPx > 0 && screen.screenHeightPx > 0) {
                CropMath.defaultCrop(orientedW, orientedH, screen.screenWidthPx, screen.screenHeightPx)
            } else {
                NormRect(0f, 0f, 1f, 1f)
            }

            val draft = WallpaperItem(
                fileName = fileName,
                thumbFileName = thumbName,
                position = 0,
                rawWidthPx = bounds.outWidth,
                rawHeightPx = bounds.outHeight,
                exifOrientation = orientation,
                cropLeft = crop.left,
                cropTop = crop.top,
                cropRight = crop.right,
                cropBottom = crop.bottom,
                sizeBytes = dest.length(),
                addedAt = 0L
            )
            val thumbW = if (screen.screenWidthPx > 0) screen.screenWidthPx / 4 else 270
            val thumbH = if (screen.screenHeightPx > 0) screen.screenHeightPx / 4 else 480
            val bitmap = renderer.render(dest, draft, thumbW, thumbH)
            try {
                thumbTmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            } finally {
                bitmap.recycle()
            }
            if (!thumbTmp.renameTo(thumb)) throw IOException("Cannot finalise thumbnail")
            return repo.add(draft)
        } catch (e: Exception) {
            dest.delete(); destTmp.delete(); thumb.delete(); thumbTmp.delete()
            throw e
        } catch (e: OutOfMemoryError) {
            dest.delete(); destTmp.delete(); thumb.delete(); thumbTmp.delete()
            throw e
        }
    }

    /**
     * Replaces the thumbnail for [item] after a crop change and returns the new file name.
     * The old thumbnail file is deleted.
     */
    suspend fun regenerateThumb(item: WallpaperItem, screenW: Int, screenH: Int): String = withContext(ioDispatcher) {
        val newName = "${UUID.randomUUID()}.jpg"
        val target = File(thumbDir, newName)
        val tmp = File(thumbDir, "$newName.tmp")
        val bitmap = renderer.render(fileFor(item), item, screenW / 4, screenH / 4)
        try {
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        } finally {
            bitmap.recycle()
        }
        if (!tmp.renameTo(target)) throw IOException("Cannot finalise thumbnail")
        thumbFor(item).delete()
        newName
    }

    /** Deletes the original and thumbnail for [item]. Missing files are ignored. */
    suspend fun deleteFiles(item: WallpaperItem) = withContext(ioDispatcher) {
        fileFor(item).delete()
        thumbFor(item).delete()
        Breadcrumbs.record(Breadcrumbs.CAT_WALLPAPER, "Photo files deleted")
    }

    /** Deletes any file in the photo or thumbnail folders that no database row refers to. */
    suspend fun sweepOrphans() = withContext(ioDispatcher) {
        val known = repo.getAll()
        val keepPhotos = known.map { it.fileName }.toSet()
        val keepThumbs = known.map { it.thumbFileName }.toSet()
        photoDir.listFiles()?.filter { it.isFile && it.name !in keepPhotos }?.forEach { it.delete() }
        thumbDir.listFiles()?.filter { it.isFile && it.name !in keepThumbs }?.forEach { it.delete() }
    }

    /** Companion helpers that do not need an importer instance. */
    companion object {
        /** Returns the folder holding the original photo copies. */
        fun photoDirOf(context: Context): File = File(context.filesDir, "wallpapers")

        /** Returns the file of the original copy for [item]. */
        fun fileFor(context: Context, item: WallpaperItem): File = File(photoDirOf(context), item.fileName)
    }

    /** Returns a file extension for [uri] from its MIME type, defaulting to "jpg". */
    private fun extensionFor(uri: Uri): String {
        val mime = context.contentResolver.getType(uri)
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.takeIf { it.isNotBlank() } ?: "jpg"
    }
}
