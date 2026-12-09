package com.abhinavxt.novelforge.data.source.plugin

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Numbers below this are epoch seconds, not milliseconds (100_000_000_000 ms is March 1973). */
private const val SECONDS_CEILING = 100_000_000_000L
private const val MIN_DATE_MS = 631_152_000_000L // 1990-01-01T00:00:00Z
private const val DAY_MS = 86_400_000L

/**
 * Converts a chapter `date` returned by a plugin into epoch milliseconds (UTC), or null.
 *
 * Accepts a number (ms, or seconds when small), a numeric string, or an ISO-8601 string
 * (`yyyy-MM-dd`, or `yyyy-MM-ddTHH:mm[:ss[.SSS]]` with `Z`, an offset, or no zone = UTC).
 * Anything else, and dates before 1990 or more than a day ahead of [now], gives null.
 * Relative or locale dates ("2 days ago", "May 3, 2024") are deliberately not parsed.
 */
internal fun parseChapterDate(raw: Any?, now: Long = System.currentTimeMillis()): Long? {
    val ms = when (raw) {
        is Number -> numberToMillis(raw.toDouble())
        is String -> {
            val s = raw.trim()
            when {
                s.isEmpty() -> null
                s.all { it.isDigit() || it == '.' } -> s.toDoubleOrNull()?.let { numberToMillis(it) }
                else -> parseIso(s)
            }
        }
        else -> null
    } ?: return null
    return ms.takeIf { it >= MIN_DATE_MS && it <= now + DAY_MS }
}

private fun numberToMillis(v: Double): Long? {
    if (!v.isFinite() || v <= 0.0) return null
    val l = v.toLong()
    return if (l < SECONDS_CEILING) l * 1000 else l
}

private fun parseIso(s: String): Long? {
    runCatching { return OffsetDateTime.parse(s).toInstant().toEpochMilli() }
    runCatching { return Instant.parse(s).toEpochMilli() }
    runCatching { return LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli() }
    runCatching { return LocalDate.parse(s).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }
    return null
}

/** Parses a plugin chapter `number`: a finite, non-negative number or numeric string; else null. */
internal fun parseChapterNumber(raw: Any?): Double? {
    val v = when (raw) {
        is Number -> raw.toDouble()
        is String -> raw.trim().toDoubleOrNull()
        else -> null
    } ?: return null
    return v.takeIf { it.isFinite() && it >= 0.0 }
}
