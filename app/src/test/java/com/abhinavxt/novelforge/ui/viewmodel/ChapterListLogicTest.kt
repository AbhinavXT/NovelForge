package com.abhinavxt.novelforge.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterListLogicTest {

    @Test
    fun chaptersBeforeThePositionAreRead() {
        assertTrue(isChapterRead(1, 5, true))
        assertTrue(isChapterRead(4, 5, true))
    }

    @Test
    fun theCurrentAndLaterChaptersAreNotRead() {
        assertFalse(isChapterRead(5, 5, true))
        assertFalse(isChapterRead(6, 5, true))
    }

    @Test
    fun nothingIsReadWithoutProgress() {
        assertFalse(isChapterRead(1, 0, false))
        assertFalse(isChapterRead(1, 5, false))
    }

    @Test
    fun comicResumeLabelNamesChapterAndOneBasedPage() {
        assertEquals("Continue Ch. 12 \u00B7 p. 7", readButtonLabel(true, true, 12, 6, 1))
        assertEquals("Continue Ch. 3 \u00B7 p. 1", readButtonLabel(true, true, 3, 0, 1))
    }

    @Test
    fun comicWithNoProgressStartsAtItsFirstChapter() {
        assertEquals("Start Ch. 1", readButtonLabel(true, false, 0, 0, 1))
        assertEquals("Start Ch. 0", readButtonLabel(true, false, 0, 0, 0))
        assertEquals("Read", readButtonLabel(true, false, 0, 0, null))
    }

    @Test
    fun booksKeepTheirOwnWording() {
        assertEquals("Continue", readButtonLabel(false, true, 12, 6, 1))
        assertEquals("Read", readButtonLabel(false, false, 0, 0, 1))
    }

    private fun ch(n: Int, downloaded: Boolean = false) =
        com.abhinavxt.novelforge.data.model.Chapter("c$n", n, "Chapter $n", "u$n", downloaded)

    @Test
    fun deleteReadTakesReadDownloadsAndReaderCacheOnly() {
        val chapters = listOf(ch(1, true), ch(2), ch(3, true), ch(4, true), ch(5))
        // Reading chapter 4: 1-3 are read. 1 and 3 are downloads, 2 is only cached, 4 is current, 5 is unread.
        assertEquals(listOf("c1", "c2", "c3"), readChaptersToDelete("book", chapters, setOf("c2", "c5"), 4, true))
    }

    @Test
    fun deleteReadNeverTouchesImportedBooks() {
        val chapters = listOf(ch(1, true), ch(2, true), ch(3, true))
        assertTrue(readChaptersToDelete("local_abc", chapters, emptySet(), 3, true).isEmpty())
    }

    @Test
    fun deleteReadWithoutProgressDeletesNothing() {
        assertTrue(readChaptersToDelete("book", listOf(ch(1, true)), emptySet(), 0, false).isEmpty())
    }

    @Test
    fun deleteReadSkipsReadChaptersThatHoldNothing() {
        assertTrue(readChaptersToDelete("book", listOf(ch(1), ch(2)), emptySet(), 3, true).isEmpty())
    }

    @Test
    fun chaptersNumberedFromZeroCountAsProgress() {
        // Position in chapter 0: nothing is read yet, but a saved position exists.
        assertFalse(isChapterRead(0, 0, true))
        assertTrue(isChapterRead(0, 1, true))
        assertEquals("Continue Ch. 0 \u00B7 p. 3", readButtonLabel(true, true, 0, 2, 0))
    }
}
