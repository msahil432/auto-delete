package com.msahil432.multitool.wallpaper

import com.msahil432.multitool.data.WallpaperItem
import com.msahil432.multitool.data.WallpaperMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Unit tests for [WallpaperSlotCalculator]: equal split, hourly, custom, unlock sequence,
 * shuffle and next-change times.
 */
class WallpaperSlotCalculatorTest {

    private val london = ZoneId.of("Europe/London")

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, zone: ZoneId = london): ZonedDateTime =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone)

    private fun item(position: Int, customStart: Int? = null) = WallpaperItem(
        id = position.toLong() + 1,
        fileName = "f$position.jpg",
        thumbFileName = "t$position.jpg",
        position = position,
        customStartMinute = customStart,
        rawWidthPx = 100,
        rawHeightPx = 100,
        exifOrientation = 1,
        cropLeft = 0f,
        cropTop = 0f,
        cropRight = 1f,
        cropBottom = 1f,
        sizeBytes = 1L,
        addedAt = 0L
    )

    private fun items(n: Int) = (0 until n).map { item(it) }

    @Test
    fun equalSplitStarts_fourSlotsAreSixHoursApart() {
        assertEquals(listOf(0, 360, 720, 1080), WallpaperSlotCalculator.equalSplitStarts(4))
    }

    @Test
    fun equalSplitStarts_sevenSlotsUseIntegerDivision() {
        assertEquals(listOf(0, 205, 411, 617, 822, 1028, 1234), WallpaperSlotCalculator.equalSplitStarts(7))
    }

    @Test
    fun equalSplitStarts_edgeCounts() {
        assertEquals(listOf(0), WallpaperSlotCalculator.equalSplitStarts(1))
        assertEquals(24, WallpaperSlotCalculator.equalSplitStarts(24).size)
        assertEquals(60, WallpaperSlotCalculator.equalSplitStarts(24)[1])
        assertTrue(WallpaperSlotCalculator.equalSplitStarts(0).isEmpty())
    }

    @Test
    fun equalSplit_changesAtSlotBoundaries() {
        val list = items(4)
        val mode = WallpaperMode.EQUAL_SPLIT
        assertEquals(0, WallpaperSlotCalculator.positionAt(mode, false, list, at(2026, 6, 1, 0, 0)))
        assertEquals(0, WallpaperSlotCalculator.positionAt(mode, false, list, at(2026, 6, 1, 5, 59)))
        assertEquals(1, WallpaperSlotCalculator.positionAt(mode, false, list, at(2026, 6, 1, 6, 0)))
        assertEquals(3, WallpaperSlotCalculator.positionAt(mode, false, list, at(2026, 6, 1, 23, 59)))
    }

    @Test
    fun custom_wrapsToLastSlotBeforeFirstStart() {
        val list = listOf(item(0, 480), item(1, 1200))
        assertEquals(1, WallpaperSlotCalculator.positionAt(WallpaperMode.CUSTOM, false, list, at(2026, 6, 1, 3, 0)))
        assertEquals(0, WallpaperSlotCalculator.positionAt(WallpaperMode.CUSTOM, false, list, at(2026, 6, 1, 8, 0)))
    }

    @Test
    fun custom_returnsNullWhenTimesInvalid() {
        val missing = listOf(item(0, 480), item(1, null))
        val notIncreasing = listOf(item(0, 720), item(1, 480))
        val now = at(2026, 6, 1, 9, 0)
        assertNull(WallpaperSlotCalculator.positionAt(WallpaperMode.CUSTOM, false, missing, now))
        assertNull(WallpaperSlotCalculator.positionAt(WallpaperMode.CUSTOM, false, notIncreasing, now))
    }

    @Test
    fun hourly_continuesAcrossMidnightWhenNotDivisibleByCount() {
        val list = items(5)
        val at2300 = WallpaperSlotCalculator.positionAt(WallpaperMode.HOURLY, false, list, at(2026, 6, 1, 23, 0))!!
        val at0000 = WallpaperSlotCalculator.positionAt(WallpaperMode.HOURLY, false, list, at(2026, 6, 2, 0, 0))!!
        assertEquals((at2300 + 1) % 5, at0000)
    }

    @Test
    fun unlock_sequenceCyclesInOrder() {
        assertEquals(0, WallpaperSlotCalculator.positionForUnlock(0, 3, false))
        assertEquals(1, WallpaperSlotCalculator.positionForUnlock(1, 3, false))
        assertEquals(2, WallpaperSlotCalculator.positionForUnlock(2, 3, false))
        assertEquals(0, WallpaperSlotCalculator.positionForUnlock(3, 3, false))
    }

    @Test
    fun unlock_andEmptyListHaveNoTimedPosition() {
        assertNull(WallpaperSlotCalculator.positionAt(WallpaperMode.UNLOCK, false, items(3), at(2026, 6, 1, 9, 0)))
        assertNull(WallpaperSlotCalculator.positionAt(WallpaperMode.HOURLY, false, emptyList(), at(2026, 6, 1, 9, 0)))
        assertNull(WallpaperSlotCalculator.nextChangeAt(WallpaperMode.HOURLY, emptyList(), at(2026, 6, 1, 9, 0)))
    }

    @Test
    fun shuffle_eachCycleContainsEveryPositionOnce() {
        for (cycle in 0L until 50L) {
            val perm = WallpaperSlotCalculator.permutation(6, cycle)
            assertEquals(setOf(0, 1, 2, 3, 4, 5), perm.toSet())
            assertEquals(6, perm.size)
        }
    }

    @Test
    fun shuffle_noImmediateRepeatAcrossCycles() {
        for (cycle in 1L until 50L) {
            val prevLast = WallpaperSlotCalculator.permutation(6, cycle - 1).last()
            assertTrue(WallpaperSlotCalculator.permutation(6, cycle).first() != prevLast)
        }
    }

    @Test
    fun shuffle_isDeterministicAndIdentityForTwoOrFewer() {
        assertEquals(WallpaperSlotCalculator.permutation(6, 7), WallpaperSlotCalculator.permutation(6, 7))
        assertEquals(listOf(0, 1), WallpaperSlotCalculator.permutation(2, 9))
    }

    @Test
    fun nextChange_equalSplitAcrossMidnightIsFirstStartTomorrow() {
        val list = items(4)
        val next = WallpaperSlotCalculator.nextChangeAt(WallpaperMode.EQUAL_SPLIT, list, at(2026, 6, 1, 19, 0))!!
        assertEquals(at(2026, 6, 2, 0, 0).toInstant().toEpochMilli(), next)
    }

    @Test
    fun nextChange_hourlyIsTopOfNextHour() {
        val list = items(3)
        val next = WallpaperSlotCalculator.nextChangeAt(WallpaperMode.HOURLY, list, at(2026, 6, 1, 9, 20))!!
        assertEquals(at(2026, 6, 1, 10, 0).toInstant().toEpochMilli(), next)
    }

    @Test
    fun nextChange_acrossDstStartIsCorrectLocalTime() {
        // Europe/London springs forward on 2026-03-29 at 01:00 local.
        val list = items(4)
        val now = at(2026, 3, 28, 19, 0)
        val next = WallpaperSlotCalculator.nextChangeAt(WallpaperMode.EQUAL_SPLIT, list, now)!!
        assertEquals(at(2026, 3, 29, 0, 0).toInstant().toEpochMilli(), next)
        val afterDst = WallpaperSlotCalculator.nextChangeAt(WallpaperMode.EQUAL_SPLIT, list, at(2026, 3, 29, 2, 0))!!
        assertEquals(at(2026, 3, 29, 6, 0).toInstant().toEpochMilli(), afterDst)
    }

    @Test
    fun nextChange_unlockIsNull() {
        assertNull(WallpaperSlotCalculator.nextChangeAt(WallpaperMode.UNLOCK, items(3), at(2026, 6, 1, 9, 0)))
    }
}
