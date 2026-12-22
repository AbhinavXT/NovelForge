package com.abhinavxt.novelforge.util

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A reading session reduced to what the forecast needs. */
data class PacePoint(val atMs: Long, val readingTimeMs: Long)

object FinishForecast {
    private const val WINDOW_DAYS = 30L
    private const val MIN_DAYS_READ = 3
    private const val MAX_DAYS_AHEAD = 730L

    /**
     * Minutes read per calendar day over the last 30 days, or null with under 3 distinct reading days.
     * Divides by calendar days since the first event (not days read) so a reader who binges one
     * weekend a month is not forecast as if they read daily.
     */
    fun minutesPerDay(points: List<PacePoint>, now: LocalDate, zone: ZoneId): Double? {
        val since = now.minusDays(WINDOW_DAYS - 1)
        val recent = points.map { Instant.ofEpochMilli(it.atMs).atZone(zone).toLocalDate() to it.readingTimeMs }
            .filter { !it.first.isBefore(since) && !it.first.isAfter(now) }
        if (recent.map { it.first }.distinct().size < MIN_DAYS_READ) return null
        val span = ChronoUnit.DAYS.between(recent.minOf { it.first }, now) + 1
        val minutes = recent.sumOf { it.second } / 60_000.0
        return (minutes / span).takeIf { it > 0 }
    }

    /** Finish date, or null when there is no usable pace, nothing is left, or it is over 2 years away. */
    fun finishDate(
        minutesLeft: Int,
        bookPoints: List<PacePoint>,
        allPoints: List<PacePoint>,
        now: LocalDate,
        zone: ZoneId,
    ): LocalDate? {
        if (minutesLeft <= 0) return null
        val perDay = minutesPerDay(bookPoints, now, zone) ?: minutesPerDay(allPoints, now, zone) ?: return null
        val days = Math.ceil(minutesLeft / perDay).toLong().coerceAtLeast(1)
        return if (days > MAX_DAYS_AHEAD) null else now.plusDays(days)
    }

    /**
     * The date as the locale writes day and short month ("3 Jan", "Jan 3"); the year is added only when it
     * differs from [today]'s.
     */
    fun format(date: LocalDate, today: LocalDate, locale: Locale): String {
        val skeleton = if (date.year == today.year) "dMMM" else "dMMMyyyy"
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton)
        return DateTimeFormatter.ofPattern(pattern, locale).format(date)
    }
}
