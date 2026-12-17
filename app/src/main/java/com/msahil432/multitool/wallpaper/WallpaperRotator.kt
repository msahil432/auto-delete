package com.msahil432.multitool.wallpaper

import com.msahil432.multitool.data.WallpaperItem
import com.msahil432.multitool.data.WallpaperMode
import com.msahil432.multitool.data.WallpaperRepository
import com.msahil432.multitool.data.WallpaperSettings
import com.msahil432.multitool.data.WallpaperSettingsRepository
import com.msahil432.multitool.util.Breadcrumbs
import io.sentry.Sentry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Decides which photo should be showing and applies it (spec 27 §6.2).
 *
 * Time-based modes ask [WallpaperSlotCalculator] what should be showing now. UNLOCK mode
 * advances a stored sequence counter, at most once per [UNLOCK_MIN_GAP_MS]. Every public
 * entry point runs under one [Mutex], so an unlock and a worker run never apply together.
 */
class WallpaperRotator(
    private val repo: WallpaperRepository,
    private val settings: WallpaperSettingsRepository,
    private val renderer: BitmapRenderer,
    private val applier: WallpaperApplier,
    private val fileFor: (WallpaperItem) -> File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault
) {
    /** Fixed constants for rotation. */
    companion object {
        /** Minimum gap between unlock-triggered changes (spec 27 D8). Not user-editable. */
        const val UNLOCK_MIN_GAP_MS = 15 * 60_000L
    }

    /** Why a rotation check was started, recorded in breadcrumbs. */
    enum class Reason { WORKER, UNLOCK, SETTINGS_CHANGED, LIST_CHANGED, CROP_CHANGED, APPLY_NOW, BOOT, TIME_CHANGED }

    private val mutex = Mutex()

    /**
     * Applies the photo that should be showing now, for the time-based modes. No-op in UNLOCK mode.
     * With [force] it applies even if that photo is already the last one applied.
     */
    suspend fun applyForNow(reason: Reason, force: Boolean = false) = mutex.withLock {
        applyForNowLocked(reason, force)
    }

    /**
     * Called on device unlock. UNLOCK mode advances to the next photo, subject to the gap.
     * Time-based modes re-check the current slot, which corrects a missed run.
     */
    suspend fun onUnlock() = mutex.withLock {
        val s = settings.settings.first()
        if (!s.enabled) return@withLock
        if (s.mode != WallpaperMode.UNLOCK) {
            applyForNowLocked(Reason.UNLOCK, force = false)
            return@withLock
        }
        val items = repo.getAll()
        if (items.isEmpty()) return@withLock
        if (clock() - s.lastAppliedAt < UNLOCK_MIN_GAP_MS) return@withLock
        val sequence = s.unlockCount + 1
        val position = WallpaperSlotCalculator.positionForUnlock(sequence, items.size, s.shuffle)
        if (applyItemLocked(items[position], s, Reason.UNLOCK, position, items.size)) {
            settings.setUnlockCount(sequence)
        }
    }

    /**
     * Re-applies the current photo after a crop or list change, or on "Apply now".
     * In UNLOCK mode this uses the stored sequence position and ignores the gap.
     */
    suspend fun reapplyCurrent(reason: Reason) = mutex.withLock {
        val s = settings.settings.first()
        if (!s.enabled) return@withLock
        if (s.mode == WallpaperMode.UNLOCK) {
            val items = repo.getAll()
            if (items.isEmpty()) return@withLock
            val sequence = s.unlockCount.coerceAtLeast(0)
            val position = WallpaperSlotCalculator.positionForUnlock(sequence, items.size, s.shuffle)
            applyItemLocked(items[position], s, reason, position, items.size)
        } else {
            applyForNowLocked(reason, force = true)
        }
    }

    /** Lock-free body of [applyForNow]; callers must hold [mutex]. */
    private suspend fun applyForNowLocked(reason: Reason, force: Boolean) {
        val s = settings.settings.first()
        if (!s.enabled || s.mode == WallpaperMode.UNLOCK) return
        if (s.screenWidthPx <= 0 || s.screenHeightPx <= 0) {
            Breadcrumbs.record(Breadcrumbs.CAT_WALLPAPER, "Rotation skipped: screen size not measured")
            return
        }
        val items = repo.getAll()
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(clock()), zone())
        val position = WallpaperSlotCalculator.positionAt(s.mode, s.shuffle, items, now) ?: return
        val item = items[position]
        if (!force && item.id == s.lastAppliedId) return
        applyItemLocked(item, s, reason, position, items.size)
    }

    /**
     * Renders [item] for the screen and applies it. Returns true only if the system accepted it.
     * Failures are reported to Sentry and never thrown to the caller.
     */
    private suspend fun applyItemLocked(
        item: WallpaperItem,
        s: WallpaperSettings,
        reason: Reason,
        position: Int,
        count: Int
    ): Boolean {
        val file = fileFor(item)
        if (!file.exists()) {
            Breadcrumbs.record(
                Breadcrumbs.CAT_WALLPAPER, "Photo file missing",
                level = io.sentry.SentryLevel.WARNING, data = mapOf("position" to position)
            )
            Sentry.captureMessage("Wallpaper photo file missing")
            return false
        }
        return try {
            val bitmap = renderer.render(file, item, s.screenWidthPx, s.screenHeightPx)
            try {
                applier.apply(bitmap, s.target)
            } finally {
                bitmap.recycle()
            }
            val now = clock()
            settings.setLastApplied(item.id, now)
            Breadcrumbs.record(
                Breadcrumbs.CAT_WALLPAPER, "Wallpaper applied",
                data = mapOf(
                    "mode" to s.mode.name, "shuffle" to s.shuffle,
                    "reason" to reason.name, "position" to position, "count" to count
                )
            )
            true
        } catch (e: Exception) {
            Sentry.captureException(e)
            false
        } catch (e: OutOfMemoryError) {
            Sentry.captureException(e)
            false
        }
    }
}
