package com.abhinavxt.novelforge.worker

import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.database.UpdateEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class UpdateRestrictionsTest {
    private fun novel(id: String, status: String = "Ongoing") = NovelEntity(
        id = id, title = id, author = "", coverUrl = null, description = "", status = status, source = "s", totalChapters = 0
    )

    private val all = listOf(novel("a"), novel("b"), novel("c", "Completed"))

    private fun ids(flags: UpdateFlags, started: Set<String> = emptySet(), unread: Map<String, Int> = emptyMap()) =
        titlesToCheck(all, started, unread, flags).map { it.id }

    @Test
    fun defaultsOnlySkipCompleted() {
        assertEquals(listOf("a", "b"), ids(UpdateFlags()))
        assertEquals(listOf("a", "b", "c"), ids(UpdateFlags(skipCompleted = false)))
    }

    @Test
    fun skipNotStartedKeepsOnlyTitlesWithProgress() {
        assertEquals(listOf("b"), ids(UpdateFlags(skipNotStarted = true), started = setOf("b", "c")))
    }

    @Test
    fun skipUnreadDropsTitlesWithUnreadChapters() {
        assertEquals(listOf("b"), ids(UpdateFlags(skipWithUnread = true), unread = mapOf("a" to 3, "b" to 0)))
    }

    @Test
    fun flagsCombine() {
        val flags = UpdateFlags(skipNotStarted = true, skipWithUnread = true)
        assertEquals(listOf("b"), ids(flags, started = setOf("a", "b"), unread = mapOf("a" to 1)))
    }

    @Test
    fun intervalsAndLabels() {
        assertEquals(listOf(6L, 12L, 24L, 48L, 168L), UPDATE_INTERVAL_HOURS)
        assertEquals("Weekly", intervalLabel(168))
        assertEquals("48h", intervalLabel(48))
    }

    private fun row(id: Long, novel: String, n: Int, latest: Int, at: Long) = UpdateEntity(
        id = id, novelId = novel, novelTitle = novel, coverUrl = null, newChapters = n, latestChapterNumber = latest, foundAt = at
    )

    @Test
    fun groupsByDayAndMergesSameTitle() {
        val zone = ZoneOffset.UTC
        val now = ZonedDateTime.of(2026, 5, 10, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        fun at(d: Int, h: Int) = ZonedDateTime.of(2026, 5, d, h, 0, 0, 0, zone).toInstant().toEpochMilli()
        val rows = listOf(
            row(1, "a", 2, 12, at(10, 8)),
            row(2, "a", 10, 22, at(10, 11)),
            row(3, "b", 1, 5, at(10, 9)),
            row(4, "a", 1, 11, at(9, 20)),
            row(5, "a", 1, 3, at(1, 1))
        )
        val days = groupUpdates(rows, zone, now)
        assertEquals(listOf("Today", "Yesterday", "2026-05-01"), days.map { it.header })
        val today = days[0].items
        assertEquals(2, today.size)
        val a = today.first { it.novelId == "a" }
        assertEquals(12, a.newChapters)
        assertEquals(22, a.latestChapterNumber)
    }
}
