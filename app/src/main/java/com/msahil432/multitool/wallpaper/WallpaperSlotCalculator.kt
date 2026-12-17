package com.msahil432.multitool.wallpaper

import com.msahil432.multitool.data.WallpaperItem
import com.msahil432.multitool.data.WallpaperMode
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.random.Random

/**
 * Pure time-to-photo maths for wallpaper rotation (spec 27 §4.6).
 *
 * Has no Android imports so that it can be unit-tested with plain JUnit.
 * The photo to show depends only on mode, shuffle, list and the current time, so a
 * missed or delayed run self-corrects on the next run.
 */
object WallpaperSlotCalculator {

    /** Minutes in a day. */
    const val MINUTES_PER_DAY = 1440

    /** Returns the start minute of each of [count] equal slots from 00:00: `i * 1440 / count`. */
    fun equalSplitStarts(count: Int): List<Int> {
        if (count <= 0) return emptyList()
        return (0 until count).map { it * MINUTES_PER_DAY / count }
    }

    /**
     * Returns the list position that should be showing at [now] for time-based modes.
     *
     * Returns null for [WallpaperMode.UNLOCK], for an empty list, or for CUSTOM when
     * the stored slot times are not all present and strictly increasing.
     */
    fun positionAt(
        mode: WallpaperMode,
        shuffle: Boolean,
        items: List<WallpaperItem>,
        now: ZonedDateTime
    ): Int? {
        val n = items.size
        if (n == 0) return null
        return when (mode) {
            WallpaperMode.UNLOCK -> null
            WallpaperMode.HOURLY -> {
                val localHour = (now.toEpochSecond() + now.offset.totalSeconds) / 3600
                val cycle = Math.floorDiv(localHour, n.toLong())
                val slot = Math.floorMod(localHour, n.toLong()).toInt()
                slotToPosition(slot, cycle, n, shuffle)
            }
            WallpaperMode.EQUAL_SPLIT -> {
                val starts = equalSplitStarts(n)
                val slot = slotAtMinute(starts, minuteOfDay(now))
                slotToPosition(slot, now.toLocalDate().toEpochDay(), n, shuffle)
            }
            WallpaperMode.CUSTOM -> {
                if (!customTimesValid(items)) return null
                val starts = items.sortedBy { it.position }.map { it.customStartMinute!! }
                // Slot order is list order; shuffle is not offered in CUSTOM.
                slotAtMinute(starts, minuteOfDay(now))
            }
        }
    }

    /**
     * Returns the list position for the [sequenceIndex]-th unlock (0, 1, 2, ...).
     * Advances through every photo in order, cycling back to 0 after the last.
     */
    fun positionForUnlock(sequenceIndex: Long, count: Int, shuffle: Boolean): Int {
        if (count <= 0) return 0
        val cycle = Math.floorDiv(sequenceIndex, count.toLong())
        val slot = Math.floorMod(sequenceIndex, count.toLong()).toInt()
        return slotToPosition(slot, cycle, count, shuffle)
    }

    /**
     * Returns the epoch millis of the next change strictly after [now], or null for
     * [WallpaperMode.UNLOCK] or an empty list.
     */
    fun nextChangeAt(mode: WallpaperMode, items: List<WallpaperItem>, now: ZonedDateTime): Long? {
        if (items.isEmpty()) return null
        return when (mode) {
            WallpaperMode.UNLOCK -> null
            WallpaperMode.HOURLY -> now.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()
            WallpaperMode.EQUAL_SPLIT -> nextStart(equalSplitStarts(items.size), now)
            WallpaperMode.CUSTOM -> {
                if (!customTimesValid(items)) return null
                nextStart(items.sortedBy { it.position }.map { it.customStartMinute!! }, now)
            }
        }
    }

    /**
     * Returns a shuffled order of positions `0 until count` for one cycle.
     *
     * Deterministic for a given (count, cycle). Every position appears exactly once per
     * cycle. The first element never equals the last element of the previous cycle, so
     * the same photo cannot show twice in a row across a cycle boundary.
     * For count < 3 the identity order is returned.
     */
    fun permutation(count: Int, cycle: Long): List<Int> {
        if (count <= 0) return emptyList()
        if (count < 3) return (0 until count).toList()
        val raw = rawPermutation(count, cycle).toMutableList()
        val prevLast = rawPermutation(count, cycle - 1).last()
        if (raw[0] == prevLast) {
            val tmp = raw[0]
            raw[0] = raw[1]
            raw[1] = tmp
        }
        return raw
    }

    /** Unadjusted shuffle for one cycle; seeded so it is stable for the same inputs. */
    private fun rawPermutation(count: Int, cycle: Long): List<Int> =
        (0 until count).shuffled(Random(cycle * 31 + count))

    /** Maps a slot within a cycle to a list position, applying shuffle when enabled. */
    private fun slotToPosition(slot: Int, cycle: Long, count: Int, shuffle: Boolean): Int =
        if (shuffle) permutation(count, cycle)[slot] else slot

    /** Returns the index of the last start at or before [minute], wrapping to the last slot if none. */
    private fun slotAtMinute(starts: List<Int>, minute: Int): Int {
        var found = -1
        for (i in starts.indices) {
            if (starts[i] <= minute) found = i
        }
        return if (found == -1) starts.lastIndex else found
    }

    /** Returns the next start strictly after [now] today, or the first start tomorrow. */
    private fun nextStart(starts: List<Int>, now: ZonedDateTime): Long {
        val today = now.toLocalDate()
        val minute = minuteOfDay(now)
        val next = starts.filter { it > minute }.minOrNull()
        return if (next != null) {
            atMinute(today, next, now)
        } else {
            atMinute(today.plusDays(1), starts.minOrNull()!!, now)
        }
    }

    /**
     * Builds the epoch millis for [minute] on [date] in [now]'s zone. Uses local wall-clock
     * time, not elapsed time, so a 06:00 slot stays at 06:00 across a DST change.
     */
    private fun atMinute(date: java.time.LocalDate, minute: Int, now: ZonedDateTime): Long =
        date.atTime(minute / 60, minute % 60).atZone(now.zone).toInstant().toEpochMilli()

    /** Returns the minute of day (0..1439) for [now] in its own zone. */
    private fun minuteOfDay(now: ZonedDateTime): Int = now.hour * 60 + now.minute

    /**
     * True when every item has a start time and the times strictly increase by list position.
     * Used to decide whether CUSTOM mode can run.
     */
    fun customTimesValid(items: List<WallpaperItem>): Boolean {
        if (items.isEmpty()) return false
        val sorted = items.sortedBy { it.position }
        if (sorted.any { it.customStartMinute == null }) return false
        return sorted.zipWithNext().all { (a, b) -> a.customStartMinute!! < b.customStartMinute!! }
    }
}
