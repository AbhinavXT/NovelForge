package com.abhinavxt.novelforge.worker

import com.abhinavxt.novelforge.data.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoDownloadPolicyTest {
    private fun ch(n: Int) = Chapter("c$n", n, "t$n", "u$n")
    private val chapters = listOf(ch(5), ch(3), ch(4))
    private fun s(
        enabled: Boolean = true, include: Set<Long> = emptySet(), exclude: Set<Long> = emptySet(),
        max: Int = 0, unread: Int = 0
    ) = AutoDownloadSettings(enabled, include, exclude, max, unread)

    private fun nums(l: List<Chapter>) = l.map { it.number }

    @Test fun disabledGivesNothing() = assertTrue(autoDownloadChapters(s(enabled = false), emptySet(), 0, chapters).isEmpty())

    @Test fun emptyIncludeMeansAllAndOrdersOldestFirst() =
        assertEquals(listOf(3, 4, 5), nums(autoDownloadChapters(s(), setOf(1), 0, chapters)))

    @Test fun uncategorizedMatchesOnlyWhenIncludeEmpty() {
        assertEquals(3, autoDownloadChapters(s(), emptySet(), 0, chapters).size)
        assertTrue(autoDownloadChapters(s(include = setOf(1)), emptySet(), 0, chapters).isEmpty())
    }

    @Test fun includeFilters() {
        assertEquals(3, autoDownloadChapters(s(include = setOf(1)), setOf(1, 2), 0, chapters).size)
        assertTrue(autoDownloadChapters(s(include = setOf(1)), setOf(2), 0, chapters).isEmpty())
    }

    @Test fun excludeWins() {
        assertTrue(autoDownloadChapters(s(include = setOf(1), exclude = setOf(2)), setOf(1, 2), 0, chapters).isEmpty())
        assertTrue(autoDownloadChapters(s(exclude = setOf(2)), setOf(2), 0, chapters).isEmpty())
    }

    @Test fun capTakesOldest() =
        assertEquals(listOf(3, 4), nums(autoDownloadChapters(s(max = 2), emptySet(), 0, chapters)))

    @Test fun unreadLimit() {
        assertTrue(autoDownloadChapters(s(unread = 5), emptySet(), 6, chapters).isEmpty())
        assertEquals(3, autoDownloadChapters(s(unread = 5), emptySet(), 5, chapters).size)
        assertEquals(3, autoDownloadChapters(s(unread = 0), emptySet(), 99, chapters).size)
    }
}
