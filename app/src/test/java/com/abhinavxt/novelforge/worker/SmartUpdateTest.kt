package com.abhinavxt.novelforge.worker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartUpdateTest {
    private val day = 24L * 60 * 60 * 1000
    private fun days(vararg d: Int) = d.map { it * day + 1000 }

    @Test fun fewerThanThreeDaysHasNoInterval() {
        assertNull(releaseIntervalDays(emptyList()))
        assertNull(releaseIntervalDays(days(1, 8)))
        assertNull(releaseIntervalDays(listOf(5 * day, 5 * day + 10, 5 * day + 20)))
    }

    @Test fun regularInterval() {
        assertEquals(7, releaseIntervalDays(days(30, 23, 16, 9)))
    }

    @Test fun irregularGapsUseMedian() {
        // gaps 1, 1, 10 -> median 1
        assertEquals(1, releaseIntervalDays(days(0, 1, 2, 12)))
        // gaps 2, 4 -> median 3
        assertEquals(3, releaseIntervalDays(days(0, 2, 6)))
    }

    @Test fun clamped() {
        assertEquals(28, releaseIntervalDays(days(0, 100, 200)))
        assertEquals(1, releaseIntervalDays(days(5, 5, 6, 7)))
    }

    @Test fun neverFetchedIsAlwaysDue() {
        assertTrue(isDue(1_000 * day, emptyList(), null, day))
        assertTrue(isDue(1_000 * day, days(1, 8), null, day))
        assertNull(nextExpected(days(1, 8)))
    }

    private val weekly = days(0, 7, 14)
    private val last = weekly.max()

    @Test fun earlyIsNotDue() {
        assertFalse(isDue(last + 2 * day, weekly, null, day))
        assertEquals(last + 7 * day, nextExpected(weekly))
    }

    @Test fun graceWindowIsDue() {
        // grace = max(1d, 7d/4=1.75d)
        assertFalse(isDue(last + 5 * day, weekly, null, day))
        assertTrue(isDue(last + 6 * day, weekly, null, day))
        assertTrue(isDue(last + 7 * day, weekly, null, day))
    }

    @Test fun overdueBacksOff() {
        val now = last + 20 * day
        assertTrue(isDue(now, weekly, null, day))
        assertFalse(isDue(now, weekly, now - 2 * day, day))
        assertTrue(isDue(now, weekly, now - 7 * day, day))
    }

    @Test fun feedRow() {
        val e = updateEntityFor("n1", "T", "c", 3, 40, 99L)
        assertEquals(3, e.newChapters)
        assertEquals(40, e.latestChapterNumber)
        assertEquals(99L, e.foundAt)
        assertEquals("T", e.novelTitle)
    }
}
