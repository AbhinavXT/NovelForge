package com.abhinavxt.novelforge.util

import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FinishForecastTest {
    private val zone = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 20)
    private fun at(day: LocalDate, min: Long = 30) =
        PacePoint(day.atStartOfDay(zone).toInstant().toEpochMilli() + 1000, min * 60_000)
    private fun daily(n: Int, min: Long = 30) = (0 until n).map { at(today.minusDays(it.toLong()), min) }

    @Test fun noDataIsNull() = assertNull(FinishForecast.finishDate(60, emptyList(), emptyList(), today, zone))

    @Test fun nothingLeftIsNull() = assertNull(FinishForecast.finishDate(0, daily(5), daily(5), today, zone))

    @Test fun twoDaysIsNotEnough() = assertNull(FinishForecast.finishDate(60, daily(2), daily(2), today, zone))

    @Test fun dailyPace() {
        // 30 min/day over 5 days; 90 min left -> 3 days
        assertEquals(today.plusDays(3), FinishForecast.finishDate(90, daily(5), daily(5), today, zone))
    }

    @Test fun burstReadingIsSlowerThanDaily() {
        // 3 days of 60 min, the first 20 days ago: 180 / 21 calendar days; 60 left -> 7 days
        val burst = listOf(20L, 19L, 18L).map { at(today.minusDays(it), 60) }
        assertEquals(today.plusDays(7), FinishForecast.finishDate(60, burst, burst, today, zone))
    }

    @Test fun fallsBackToOverallPace() {
        assertEquals(today.plusDays(3), FinishForecast.finishDate(90, daily(1), daily(5), today, zone))
    }

    @Test fun overTwoYearsIsNull() =
        assertNull(FinishForecast.finishDate(30 * 800, daily(5), daily(5), today, zone))

    @Test fun yearOnlyWhenNotCurrent() {
        assertEquals("3 Jan 2027", FinishForecast.format(LocalDate.of(2027, 1, 3), today, Locale.UK))
        assertEquals("28 Dec", FinishForecast.format(LocalDate.of(2026, 12, 28), today, Locale.UK))
    }
}
