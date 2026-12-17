package com.msahil432.multitool.ui.screens

import android.content.Context
import android.net.Uri
import android.text.format.DateFormat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.msahil432.multitool.data.WallpaperItem
import com.msahil432.multitool.data.WallpaperMode
import com.msahil432.multitool.data.WallpaperRepository
import com.msahil432.multitool.data.WallpaperSettings
import com.msahil432.multitool.data.WallpaperSettingsRepository
import com.msahil432.multitool.data.WallpaperTarget
import com.msahil432.multitool.service.MonitorServiceGate
import com.msahil432.multitool.wallpaper.WallpaperComponents
import com.msahil432.multitool.wallpaper.WallpaperImporter
import com.msahil432.multitool.wallpaper.WallpaperRotator
import com.msahil432.multitool.wallpaper.WallpaperScheduler
import com.msahil432.multitool.wallpaper.WallpaperSlotCalculator
import io.sentry.Sentry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * One row in the wallpaper photo list, with its derived state (spec 27 §8.1).
 */
data class WallpaperItemUi(
    /** The stored photo. */
    val item: WallpaperItem,
    /** Thumbnail file to display. */
    val thumbFile: File,
    /** True when the original copy is missing from disk. */
    val fileMissing: Boolean,
    /** True when this photo is the one that should be showing now. */
    val isShowingNow: Boolean,
    /** Short schedule text for the row, see spec 27 §8.2. */
    val scheduleLabel: String
)

/** One-off messages and navigation requests from the wallpaper list. */
sealed interface WallpaperUiEvent {
    /** Shows a snackbar message. */
    data class Message(val text: String) : WallpaperUiEvent
    /** Opens the crop journey for the given photo ids. */
    data class OpenCrop(val ids: List<Long>) : WallpaperUiEvent
}

/**
 * State and actions for the wallpaper rotation screen (spec 27 §8.1).
 *
 * Every change to settings or the list ends with a call to [WallpaperScheduler.sync] (or cancel),
 * so the rotation always matches what the user sees.
 */
class WallpaperViewModel(
    private val appContext: Context,
    private val repo: WallpaperRepository,
    private val settings: WallpaperSettingsRepository,
    private val importer: WallpaperImporter,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault
) : ViewModel() {

    private val _events = MutableSharedFlow<WallpaperUiEvent>(extraBufferCapacity = 16)

    /** One-off events such as snackbar messages and navigation to the crop screen. */
    val events: SharedFlow<WallpaperUiEvent> = _events.asSharedFlow()

    /** Current settings. */
    val settingsState: StateFlow<WallpaperSettings> = settings.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), WallpaperSettings())

    /** The photo list with schedule labels. Recomputed when the list or settings change, and at each change boundary. */
    val items: StateFlow<List<WallpaperItemUi>> = combine(repo.items, settings.settings) { list, s -> list to s }
        .transformLatest { (list, s) ->
            // Re-emit at each change boundary so "Now showing" and labels stay correct without a per-second ticker.
            while (true) {
                val now = clock()
                emit(buildRows(list, s, now))
                val nextAt = WallpaperSlotCalculator.nextChangeAt(s.mode, list, zdt(now)) ?: break
                delay((nextAt - clock()).coerceAtLeast(1_000L))
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Total size of stored originals in bytes. */
    val totalSizeBytes: StateFlow<Long> = repo.items
        .map { list -> list.sumOf { it.sizeBytes } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    /** Number of photos that can still be added. */
    val remainingSlots: Flow<Int> = repo.items
        .map { list -> (WallpaperRepository.MAX_ITEMS - list.size).coerceAtLeast(0) }

    init {
        viewModelScope.launch {
            try {
                importer.sweepOrphans()
            } catch (e: Exception) {
                Sentry.captureException(e)
            }
        }
    }

    /** Imports the picked [uris]. In CUSTOM mode resets slot times (D6) and opens the crop journey for new photos. */
    fun onImagesPicked(uris: List<Uri>) = viewModelScope.launch {
        val result = importer.import(uris)
        val parts = mutableListOf("Added ${result.addedIds.size}")
        if (result.failed > 0) parts += "${result.failed} failed"
        if (result.skippedOverLimit > 0) parts += "${result.skippedOverLimit} over the 24 limit"
        _events.emit(WallpaperUiEvent.Message(parts.joinToString(" · ")))
        if (result.addedIds.isNotEmpty()) {
            resetCustomIfNeeded()
            _events.emit(WallpaperUiEvent.OpenCrop(result.addedIds))
            afterListChanged()
        }
    }

    /** Removes [ui]'s photo, deleting its copy from app storage (D4). */
    fun remove(ui: WallpaperItemUi) = viewModelScope.launch {
        repo.remove(ui.item)
        importer.deleteFiles(ui.item)
        resetCustomIfNeeded()
        afterListChanged()
    }

    /** Moves a photo one place up. */
    fun moveUp(id: Long) = viewModelScope.launch {
        repo.moveUp(id)
        afterListChanged()
    }

    /** Moves a photo one place down. */
    fun moveDown(id: Long) = viewModelScope.launch {
        repo.moveDown(id)
        afterListChanged()
    }

    /** Turns rotation on or off. */
    fun setEnabled(enabled: Boolean) = viewModelScope.launch {
        settings.setEnabled(enabled)
        afterSettingsChanged()
    }

    /** Changes the rotation mode, prefilling CUSTOM times from the equal split when needed. */
    fun setMode(mode: WallpaperMode) = viewModelScope.launch {
        settings.setMode(mode)
        if (mode == WallpaperMode.CUSTOM && !repo.customTimesValid()) repo.resetCustomToEqualSplit()
        afterSettingsChanged()
    }

    /** Chooses which system wallpaper(s) receive the photo. */
    fun setTarget(target: WallpaperTarget) = viewModelScope.launch {
        settings.setTarget(target)
        afterSettingsChanged()
    }

    /** Turns shuffle on or off. */
    fun setShuffle(shuffle: Boolean) = viewModelScope.launch {
        settings.setShuffle(shuffle)
        afterSettingsChanged()
    }

    /** Sets a CUSTOM slot start time. Shows an error if the time overlaps a neighbouring slot. */
    fun setCustomStart(id: Long, minuteOfDay: Int) = viewModelScope.launch {
        val ok = repo.setCustomStart(id, minuteOfDay)
        if (!ok) {
            _events.emit(WallpaperUiEvent.Message("That time must sit between its neighbouring slot times"))
        } else {
            afterListChanged()
        }
    }

    /** Resets all CUSTOM slot times to the equal split. */
    fun resetCustomToEqualSplit() = viewModelScope.launch {
        repo.resetCustomToEqualSplit()
        afterListChanged()
    }

    /** Applies the current photo now, even if it is already the last one applied. */
    fun applyNow() = viewModelScope.launch {
        if (!settingsState.value.enabled) {
            _events.emit(WallpaperUiEvent.Message("Turn rotation on first"))
            return@launch
        }
        WallpaperComponents.rotator(appContext).reapplyCurrent(WallpaperRotator.Reason.APPLY_NOW)
        _events.emit(WallpaperUiEvent.Message("Wallpaper updated"))
    }

    /** Opens the crop journey for a single photo. */
    fun editCrop(id: Long) = viewModelScope.launch {
        _events.emit(WallpaperUiEvent.OpenCrop(listOf(id)))
    }

    /** Stores the measured display size so the rotator can render to the right dimensions. */
    fun onScreenSizeMeasured(shortSidePx: Int, longSidePx: Int) = viewModelScope.launch {
        val s = settings.settings.first()
        if (s.screenWidthPx != shortSidePx || s.screenHeightPx != longSidePx) {
            settings.setScreenSize(shortSidePx, longSidePx)
        }
    }

    /** In CUSTOM mode, resets the slot times to an equal split after the list changes (D6). */
    private suspend fun resetCustomIfNeeded() {
        if (settings.settings.first().mode == WallpaperMode.CUSTOM) {
            repo.resetCustomToEqualSplit()
            _events.emit(WallpaperUiEvent.Message("Times reset to an equal split"))
        }
    }

    /** Re-plans rotation after a list change. */
    private suspend fun afterListChanged() {
        afterSettingsChanged()
    }

    /** Starts or cancels the rotation chain and the monitor service as needed. */
    private suspend fun afterSettingsChanged() {
        val s = settings.settings.first()
        if (!s.enabled) {
            WallpaperScheduler.cancel(appContext)
            return
        }
        if (MonitorServiceGate.shouldRunMonitorService(fileCleanup = false, wallpaper = s)) {
            MonitorServiceGate.startMonitorService(appContext)
        }
        WallpaperScheduler.sync(appContext)
    }

    /** Builds the UI rows for [list] under settings [s] at time [now] (epoch millis). */
    private suspend fun buildRows(list: List<WallpaperItem>, s: WallpaperSettings, now: Long): List<WallpaperItemUi> {
        val nowZ = zdt(now)
        val showingPos = WallpaperSlotCalculator.positionAt(s.mode, s.shuffle, list, nowZ)
        return list.mapIndexed { index, item ->
            WallpaperItemUi(
                item = item,
                thumbFile = importer.thumbFor(item),
                fileMissing = !importer.fileFor(item).exists(),
                isShowingNow = index == showingPos,
                scheduleLabel = scheduleLabel(index, list, s, nowZ)
            )
        }
    }

    /** Returns the short schedule text for the photo at [index], see spec 27 §8.2. */
    private fun scheduleLabel(index: Int, list: List<WallpaperItem>, s: WallpaperSettings, now: ZonedDateTime): String {
        val n = list.size
        return when (s.mode) {
            WallpaperMode.UNLOCK -> {
                val nextPos = WallpaperSlotCalculator.positionForUnlock(s.unlockCount + 1, n, s.shuffle)
                when {
                    index == nextPos -> "Next on unlock"
                    s.shuffle -> "Shuffled on unlock"
                    else -> "#${index + 1} in order"
                }
            }
            WallpaperMode.HOURLY -> "Next at ${nextTimeFor(index, list, s, now)}"
            WallpaperMode.EQUAL_SPLIT -> if (s.shuffle) {
                "Next at ${nextTimeFor(index, list, s, now)}"
            } else {
                val starts = WallpaperSlotCalculator.equalSplitStarts(n)
                val end = starts.getOrNull(index + 1) ?: WallpaperSlotCalculator.MINUTES_PER_DAY
                "${formatMinute(starts[index])} – ${formatMinute(end)}"
            }
            WallpaperMode.CUSTOM -> {
                val sorted = list.sortedBy { it.position }
                val start = sorted[index].customStartMinute ?: return "No time set"
                val end = sorted.getOrNull(index + 1)?.customStartMinute ?: sorted.firstOrNull()?.customStartMinute ?: start
                "${formatMinute(start)} – ${formatMinute(end)}"
            }
        }
    }

    /** Walks forward through change boundaries to find when this position next shows, formatted for the device. */
    private fun nextTimeFor(index: Int, list: List<WallpaperItem>, s: WallpaperSettings, now: ZonedDateTime): String {
        var cursor = now
        repeat(2 * list.size + 2) {
            val next = WallpaperSlotCalculator.nextChangeAt(s.mode, list, cursor) ?: return "–"
            val at = zdt(next)
            if (WallpaperSlotCalculator.positionAt(s.mode, s.shuffle, list, at) == index) {
                return formatZoned(at)
            }
            cursor = at
        }
        return "–"
    }

    /** Formats a minute of day as HH:mm, or h:mm a when the device uses 12-hour time. */
    private fun formatMinute(minute: Int): String {
        // 1440 is the end of the day, shown as 00:00; wrap so the hour is always 0..23.
        val wrapped = minute % WallpaperSlotCalculator.MINUTES_PER_DAY
        val z = ZonedDateTime.now(zone()).withHour(wrapped / 60).withMinute(wrapped % 60).withSecond(0).withNano(0)
        return formatZoned(z)
    }

    /** Formats a time for display using the device's 12/24-hour preference. */
    private fun formatZoned(z: ZonedDateTime): String {
        val pattern = if (DateFormat.is24HourFormat(appContext)) "HH:mm" else "h:mm a"
        return z.format(DateTimeFormatter.ofPattern(pattern))
    }

    /** Converts epoch millis to a ZonedDateTime in the active zone. */
    private fun zdt(epochMillis: Long): ZonedDateTime =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), zone())

    /** Factory for [WallpaperViewModel] with the app's wallpaper collaborators. */
    class Factory(private val context: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(WallpaperViewModel::class.java)) {
                val app = context.applicationContext
                return WallpaperViewModel(
                    appContext = app,
                    repo = WallpaperComponents.repository(app),
                    settings = WallpaperComponents.settings(app),
                    importer = WallpaperComponents.importer(app)
                ) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }
}
