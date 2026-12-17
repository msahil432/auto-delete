package com.msahil432.multitool.ui.screens

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.msahil432.multitool.data.WallpaperItem
import com.msahil432.multitool.data.WallpaperRepository
import com.msahil432.multitool.data.WallpaperSettingsRepository
import com.msahil432.multitool.util.Breadcrumbs
import com.msahil432.multitool.wallpaper.BitmapRenderer
import com.msahil432.multitool.wallpaper.CropMath
import com.msahil432.multitool.wallpaper.NormRect
import com.msahil432.multitool.wallpaper.WallpaperComponents
import com.msahil432.multitool.wallpaper.WallpaperImporter
import com.msahil432.multitool.wallpaper.WallpaperRotator
import com.msahil432.multitool.wallpaper.WallpaperScheduler
import io.sentry.Sentry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the crop screen shows for the photo currently being cropped (spec 27 §8.3).
 */
data class CropUiState(
    /** Zero-based index of the photo in the journey. */
    val index: Int = 0,
    /** Number of photos in the journey. */
    val total: Int = 0,
    /** The photo being cropped, or null while loading. */
    val item: WallpaperItem? = null,
    /** Upright preview of the whole photo, or null while loading. */
    val preview: Bitmap? = null,
    /** Crop used when the user taps Reset. */
    val defaultRect: NormRect? = null,
    /** Stored crop for this photo. */
    val storedRect: NormRect? = null,
    /** Screen size used for the frame's aspect ratio, in pixels. */
    val screenW: Int = 0,
    /** Screen height in pixels. */
    val screenH: Int = 0,
    /** True once the journey has no more photos. */
    val finished: Boolean = false
)

/**
 * Walks the user through cropping one or more photos (spec 27 §8.3).
 *
 * Photos not yet visited keep their stored crop, so leaving early loses nothing.
 */
class WallpaperCropViewModel(
    private val appContext: Context,
    private val ids: List<Long>,
    private val repo: WallpaperRepository,
    private val importer: WallpaperImporter,
    private val renderer: BitmapRenderer,
    private val settings: WallpaperSettingsRepository
) : ViewModel() {

    private val _state = MutableStateFlow(CropUiState(total = ids.size))

    /** Current journey state. */
    val state: StateFlow<CropUiState> = _state

    init {
        Breadcrumbs.record(Breadcrumbs.CAT_WALLPAPER, "Crop journey started", data = mapOf("count" to ids.size))
        viewModelScope.launch { loadCurrent() }
    }

    /** Saves [rect] as the crop for the current photo, regenerates its thumbnail, then moves on. */
    fun save(rect: NormRect) = viewModelScope.launch {
        val s = _state.value
        val item = s.item ?: return@launch
        val updated = item.copy(cropLeft = rect.left, cropTop = rect.top, cropRight = rect.right, cropBottom = rect.bottom)
        try {
            val thumb = importer.regenerateThumb(updated, s.screenW, s.screenH)
            repo.setCrop(item.id, rect.left, rect.top, rect.right, rect.bottom, thumb)
        } catch (e: Exception) {
            Sentry.captureException(e)
        }
        next()
    }

    /** Keeps the stored crop for the current photo and moves on. */
    fun skip() = viewModelScope.launch { next() }

    /** Goes back to the previous photo in the journey. */
    fun back() = viewModelScope.launch {
        val index = _state.value.index
        if (index > 0) {
            _state.value = _state.value.copy(index = index - 1, item = null, preview = null)
            loadCurrent()
        }
    }

    /** Applies the rotation change after the journey ends, then reports the journey as finished. */
    fun finish() = viewModelScope.launch {
        val s = settings.settings.first()
        if (s.enabled) {
            try {
                WallpaperComponents.rotator(appContext).reapplyCurrent(WallpaperRotator.Reason.CROP_CHANGED)
            } catch (e: Exception) {
                Sentry.captureException(e)
            }
        }
        WallpaperScheduler.sync(appContext)
        Breadcrumbs.record(Breadcrumbs.CAT_WALLPAPER, "Crop journey finished")
        _state.value = _state.value.copy(finished = true)
    }

    /** Moves to the next photo, or finishes when there are no more. */
    private suspend fun next() {
        val index = _state.value.index
        if (index + 1 < ids.size) {
            _state.value = _state.value.copy(index = index + 1, item = null, preview = null)
            loadCurrent()
        } else {
            finish()
        }
    }

    /** Loads the photo at the current index and renders its upright preview off the main thread. */
    private suspend fun loadCurrent() {
        val index = _state.value.index
        val id = ids.getOrNull(index) ?: return
        val item = repo.getById(id) ?: return next()
        val preview = withContext(Dispatchers.IO) {
            try {
                renderer.renderFull(importer.fileFor(item), item, maxLongEdge = 1600)
            } catch (e: Exception) {
                Sentry.captureException(e)
                null
            } catch (e: OutOfMemoryError) {
                Sentry.captureException(e)
                null
            }
        }
        val s = settings.settings.first()
        val old = _state.value.preview
        if (preview == null) {
            _state.value = _state.value.copy(item = item, preview = null, defaultRect = null, storedRect = null)
            return
        }
        val defaultRect = CropMath.defaultCrop(preview.width, preview.height, s.screenWidthPx, s.screenHeightPx)
        val stored = NormRect(item.cropLeft, item.cropTop, item.cropRight, item.cropBottom)
        _state.value = CropUiState(
            index = index,
            total = ids.size,
            item = item,
            preview = preview,
            defaultRect = defaultRect,
            storedRect = stored,
            screenW = s.screenWidthPx,
            screenH = s.screenHeightPx
        )
        old?.recycle()
    }

    override fun onCleared() {
        _state.value.preview?.recycle()
        super.onCleared()
    }

    /** Factory for [WallpaperCropViewModel] with the photo ids for the journey. */
    class Factory(private val context: Context, private val ids: List<Long>) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(WallpaperCropViewModel::class.java)) {
                val app = context.applicationContext
                return WallpaperCropViewModel(
                    appContext = app,
                    ids = ids,
                    repo = WallpaperComponents.repository(app),
                    importer = WallpaperComponents.importer(app),
                    renderer = WallpaperComponents.renderer(),
                    settings = WallpaperComponents.settings(app)
                ) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }
}
