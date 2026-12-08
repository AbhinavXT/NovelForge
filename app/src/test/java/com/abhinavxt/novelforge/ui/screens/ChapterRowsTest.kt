package com.abhinavxt.novelforge.ui.screens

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
        val rows = buildChapterRows(shown(setOf("c2")), false, true, "", setOf("c2"))
        assertEquals(listOf("c1", "c2", "c3"), rows.map { it.chapter.id })
        assertEquals(listOf(false, true, false), rows.map { it.pendingDelete })
    }

    @Test
    fun pendingChapterLeavesOnceCommitted() {
        val rows = buildChapterRows(listOf(ch(1, true), ch(2, false), ch(3, true)), false, true, "", emptySet())
        assertEquals(listOf("c1", "c3"), rows.map { it.chapter.id })
        assertEquals(listOf(false, false), rows.map { it.pendingDelete })
    }

    @Test
    fun undoRestoresFlags() {
        val rows = buildChapterRows(real, false, true, "", emptySet())
        assertEquals(listOf("c1", "c2", "c3"), rows.map { it.chapter.id })
        assertEquals(false, rows.any { it.pendingDelete })
        assertEquals(true, rows.all { it.chapter.isDownloaded })
    }

    @Test
    fun indexIsStableInDescendingOrderWithoutFilter() {
        val rows = buildChapterRows(shown(setOf("c3")), true, false, "", setOf("c3"))
        assertEquals(listOf("c4", "c3", "c2", "c1"), rows.map { it.chapter.id })
        assertEquals(1, rows.indexOfFirst { it.pendingDelete })
    }
}
