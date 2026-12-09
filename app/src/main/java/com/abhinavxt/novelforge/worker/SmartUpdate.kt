package com.abhinavxt.novelforge.worker

import com.abhinavxt.novelforge.data.database.UpdateEntity

private const val DAY_MS = 24L * 60 * 60 * 1000
private const val MIN_DAYS = 3
private const val MAX_GAPS = 10
private const val MIN_INTERVAL = 1
private const val MAX_INTERVAL = 28

private fun discoveryDays(fetchTimes: List<Long>): List<Long> =
    fetchTimes.map { it / DAY_MS }.distinct().sorted()

/**
 * Median gap, in days, between the days new chapters were discovered (last 10 gaps, clamped 1..28).
 * Null when there are fewer than three distinct discovery days: not enough data to predict.
 */
fun releaseIntervalDays(fetchTimes: List<Long>): Int? {
    val days = discoveryDays(fetchTimes)
    if (days.size < MIN_DAYS) return null
    val gaps = days.zipWithNext { a, b -> b - a }.takeLast(MAX_GAPS).sorted()
    val mid = gaps.size / 2
    val median = if (gaps.size % 2 == 1) gaps[mid].toDouble() else (gaps[mid - 1] + gaps[mid]) / 2.0
    return Math.round(median).toInt().coerceIn(MIN_INTERVAL, MAX_INTERVAL)
}

/** Epoch millis of the next expected chapter, or null without enough data. */
fun nextExpected(fetchTimes: List<Long>): Long? {
    val interval = releaseIntervalDays(fetchTimes) ?: return null
    return fetchTimes.max() + interval * DAY_MS
}

/**
 * Whether a title should be checked now. Not enough data -> always. Otherwise due once the expected
 * release is near (a grace of a quarter interval, at least a day, before it). A title well overdue
 * (past two intervals) is only re-checked once per interval, so a stalled series stops costing requests.
 */
fun isDue(now: Long, fetchTimes: List<Long>, lastCheckedAt: Long?, checkEveryMs: Long): Boolean {
    val interval = releaseIntervalDays(fetchTimes) ?: return true
    val intervalMs = interval * DAY_MS
    val last = fetchTimes.max()
    val grace = maxOf(DAY_MS, intervalMs / 4)
    if (now >= last + 2 * intervalMs) {
        return lastCheckedAt == null || now - lastCheckedAt >= maxOf(intervalMs, checkEveryMs)
    }
    return now >= last + intervalMs - grace
}

/** The Updates feed row for a title that just gained chapters. */
fun updateEntityFor(
    novelId: String,
    title: String,
    cover: String?,
    newChapters: Int,
    latestChapterNumber: Int,
    now: Long
) = UpdateEntity(
    novelId = novelId,
    novelTitle = title,
    coverUrl = cover,
    newChapters = newChapters,
    latestChapterNumber = latestChapterNumber,
    foundAt = now
)
