package com.abhinavxt.novelforge.worker

import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.database.UpdateEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Intervals offered for the periodic check, in hours: 6 h, 12 h, 24 h, 48 h, weekly. */
val UPDATE_INTERVAL_HOURS = listOf(6L, 12L, 24L, 48L, 168L)

fun intervalLabel(hours: Long): String = if (hours == 168L) "Weekly" else "${hours}h"

/** Which library titles an update run leaves out. */
data class UpdateFlags(
    val skipCompleted: Boolean = true,
    val skipNotStarted: Boolean = false,
    val skipWithUnread: Boolean = false
)

/**
 * Titles an update run should visit. [startedIds] are titles with a reading_progress row;
 * [unreadById] holds unread chapter counts (a missing id counts as 0).
 */
fun titlesToCheck(
    novels: List<NovelEntity>,
    startedIds: Set<String>,
    unreadById: Map<String, Int>,
    flags: UpdateFlags
): List<NovelEntity> = novelsToCheck(novels, flags.skipCompleted).filter { n ->
    (!flags.skipNotStarted || n.id in startedIds) &&
        (!flags.skipWithUnread || (unreadById[n.id] ?: 0) == 0)
}

/** One Updates feed day: a header and that day's rows, one per title. */
data class UpdateDay(val header: String, val items: List<UpdateEntity>)

/**
 * Groups feed rows under day headers (Today, Yesterday, then the date), newest first, and merges
 * rows of the same title on the same day: chapters are summed, the latest number kept.
 */
fun groupUpdates(rows: List<UpdateEntity>, zone: ZoneId, now: Long): List<UpdateDay> {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val byDay = LinkedHashMap<LocalDate, MutableList<UpdateEntity>>()
    rows.sortedByDescending { it.foundAt }.forEach { r ->
        byDay.getOrPut(Instant.ofEpochMilli(r.foundAt).atZone(zone).toLocalDate()) { mutableListOf() }.add(r)
    }
    return byDay.map { (day, list) ->
        val merged = list.groupBy { it.novelId }.values.map { group ->
            val newest = group.first()
            if (group.size == 1) newest else newest.copy(
                newChapters = group.sumOf { it.newChapters },
                latestChapterNumber = group.maxOf { it.latestChapterNumber }
            )
        }
        val header = when (day) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> day.toString()
        }
        UpdateDay(header, merged)
    }
}
