package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.data.ChapterFilters
import com.abhinavxt.novelforge.data.GroupPrefs
import com.abhinavxt.novelforge.data.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterRowsTest {
    private fun ch(n: Int, downloaded: Boolean) = Chapter("c$n", n, "Chapter $n", "u$n", downloaded)

    private val real = listOf(ch(1, true), ch(2, true), ch(3, true), ch(4, false))

    // The screen hands over pending chapters with isDownloaded = false.
    private fun shown(pending: Set<String>) = real.map { if (it.id in pending) it.copy(isDownloaded = false) else it }

    @Test
    fun pendingChapterStaysInPlaceUnderOfflineFilter() {
        val rows = buildChapterRows(shown(setOf("c2")), false, ChapterFilters(downloaded = true), "", setOf("c2"))
        assertEquals(listOf("c1", "c2", "c3"), rows.map { it.chapter.id })
        assertEquals(listOf(false, true, false), rows.map { it.pendingDelete })
    }

    @Test
    fun pendingChapterLeavesOnceCommitted() {
        val rows = buildChapterRows(listOf(ch(1, true), ch(2, false), ch(3, true)), false, ChapterFilters(downloaded = true), "", emptySet())
        assertEquals(listOf("c1", "c3"), rows.map { it.chapter.id })
        assertEquals(listOf(false, false), rows.map { it.pendingDelete })
    }

    @Test
    fun undoRestoresFlags() {
        val rows = buildChapterRows(real, false, ChapterFilters(downloaded = true), "", emptySet())
        assertEquals(listOf("c1", "c2", "c3"), rows.map { it.chapter.id })
        assertEquals(false, rows.any { it.pendingDelete })
        assertEquals(true, rows.all { it.chapter.isDownloaded })
    }

    @Test
    fun indexIsStableInDescendingOrderWithoutFilter() {
        val rows = buildChapterRows(shown(setOf("c3")), true, ChapterFilters(), "", setOf("c3"))
        assertEquals(listOf("c4", "c3", "c2", "c1"), rows.map { it.chapter.id })
        assertEquals(1, rows.indexOfFirst { it.pendingDelete })
    }

    private val none = emptySet<String>()

    @Test
    fun unreadFilterUsesIsRead() {
        val rows = buildChapterRows(real, false, ChapterFilters(unread = true), "", none, isRead = { it.number < 3 })
        assertEquals(listOf("c3", "c4"), rows.map { it.chapter.id })
    }

    @Test
    fun bookmarkedFilterUsesSet() {
        val rows = buildChapterRows(real, false, ChapterFilters(bookmarked = true), "", none, bookmarked = setOf("c2", "c4"))
        assertEquals(listOf("c2", "c4"), rows.map { it.chapter.id })
    }

    @Test
    fun filtersCombineWithAnd() {
        val f = ChapterFilters(unread = true, downloaded = true, bookmarked = true)
        val rows = buildChapterRows(real, false, f, "", none, bookmarked = setOf("c2", "c3", "c4"), isRead = { it.number < 3 })
        assertEquals(listOf("c3"), rows.map { it.chapter.id })
    }

    @Test
    fun filtersCombineWithSearchAndOrder() {
        val rows = buildChapterRows(real, true, ChapterFilters(downloaded = true), "2", none)
        assertEquals(listOf("c2"), rows.map { it.chapter.id })
    }

    @Test
    fun filtersCombineWithGroups() {
        val grouped = listOf(
            Chapter("a", 1, "One [A]", "u", true), Chapter("b", 2, "Two [B]", "u", true), Chapter("c", 3, "Three [A]", "u", true)
        )
        val rows = buildChapterRows(grouped, false, ChapterFilters(downloaded = true), "", none, GroupPrefs(hidden = setOf("B")))
        assertEquals(listOf("a", "c"), rows.map { it.chapter.id })
    }

    @Test
    fun noMatchGivesEmptyList() {
        assertEquals(0, buildChapterRows(real, false, ChapterFilters(bookmarked = true), "", none).size)
    }
}

class ChapterRowsDecimalSearchTest {
    private val list = listOf(
        Chapter("a", 12, "Twelve", "u1", chapterNumber = 12.0),
        Chapter("b", 13, "Interlude", "u2", chapterNumber = 12.5),
        Chapter("c", 14, "Thirteen", "u3", chapterNumber = 13.0)
    )

    @Test
    fun searchMatchesDecimalNumber() {
        val rows = buildChapterRows(list, false, ChapterFilters(), "12.5", emptySet())
        assertEquals(listOf("b"), rows.map { it.chapter.id })
    }
}

class FormatChapterDateTest {
    @Test
    fun nullIsNullAndDateIsFormatted() {
        assertEquals(null, formatChapterDate(null))
        assertEquals("12/9/26", formatChapterDate(1_796_774_400_000L, java.util.Locale.US))
    }
}
