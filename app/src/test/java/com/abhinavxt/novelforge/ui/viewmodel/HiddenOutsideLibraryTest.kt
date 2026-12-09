package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.ChapterSearchResult
import com.abhinavxt.novelforge.data.database.ReadingProgressEntity
import com.abhinavxt.novelforge.widget.pickWidgetProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HiddenOutsideLibraryTest {

    private fun progress(id: String, at: Long) =
        ReadingProgressEntity(novelId = id, currentChapterId = "${id}_c1", lastReadAt = at)

    private fun hit(id: String) = ChapterSearchResult(
        chapterId = "${id}_c1", novelId = id, chapterNumber = 1, chapterTitle = "C", chapterUrl = "u",
        novelTitle = "T $id", coverUrl = null, snippet = "s"
    )

    @Test
    fun widgetSkipsHiddenAndFallsBackToNextMostRecent() {
        val rows = listOf(progress("a", 300), progress("b", 200), progress("c", 100))
        assertEquals("b", pickWidgetProgress(rows, setOf("a"))?.novelId)
        assertEquals("a", pickWidgetProgress(rows, emptySet())?.novelId)
    }

    @Test
    fun widgetEmptyWhenEverythingHiddenOrNeverOpened() {
        val rows = listOf(progress("a", 300), progress("b", 0))
        assertNull(pickWidgetProgress(rows, setOf("a")))
        assertNull(pickWidgetProgress(emptyList(), emptySet()))
    }

    @Test
    fun searchHitsFilteredUnlessRevealed() {
        val hits = listOf(hit("a"), hit("b"), hit("a"))
        assertEquals(listOf("b"), filterSearchHits(hits, setOf("a"), false).map { it.novelId })
        assertEquals(3, filterSearchHits(hits, setOf("a"), true).size)
        assertEquals(3, filterSearchHits(hits, emptySet(), false).size)
    }
}
