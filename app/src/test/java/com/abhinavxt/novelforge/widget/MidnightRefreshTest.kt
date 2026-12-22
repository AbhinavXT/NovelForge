package com.abhinavxt.novelforge.widget

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class MidnightRefreshTest {
    private val margin = 5_000L

    @Test fun delayToNextMidnight() {
        val now = ZonedDateTime.of(2026, 3, 1, 23, 0, 0, 0, ZoneId.of("UTC"))
        assertEquals(3_600_000L + margin, MidnightRefreshWorker.delayUntilNextMidnightMs(now))
    }

    @Test fun justAfterMidnightWaitsAlmostADay() {
        val now = ZonedDateTime.of(2026, 3, 1, 0, 0, 1, 0, ZoneId.of("UTC"))
        assertEquals(86_399_000L + margin, MidnightRefreshWorker.delayUntilNextMidnightMs(now))
    }

    @Test fun dstShortDayUsesLocalMidnight() {
        // 2026-03-08 is 23 hours long in New York (DST starts 02:00): from 00:30, midnight is 22.5h away.
        val now = ZonedDateTime.of(2026, 3, 8, 0, 30, 0, 0, ZoneId.of("America/New_York"))
        assertEquals(22 * 3_600_000L + 1_800_000L + margin, MidnightRefreshWorker.delayUntilNextMidnightMs(now))
    }

    @Test fun workerRescheduleDoesNotCancelItself() {
        assertEquals(androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, MidnightRefreshWorker.policyFor(fromWorker = true))
        assertEquals(androidx.work.ExistingWorkPolicy.REPLACE, MidnightRefreshWorker.policyFor(fromWorker = false))
    }
}
