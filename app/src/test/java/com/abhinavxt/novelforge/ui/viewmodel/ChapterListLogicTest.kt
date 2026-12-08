package com.abhinavxt.novelforge.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterListLogicTest {

    @Test
    fun chaptersBeforeThePositionAreRead() {
        assertTrue(isChapterRead(1, 5))
        assertTrue(isChapterRead(4, 5))
    }

    @Test
    fun theCurrentAndLaterChaptersAreNotRead() {
        assertFalse(isChapterRead(5, 5))
        assertFalse(isChapterRead(6, 5))
    }

    @Test
    fun nothingIsReadWithoutProgress() {
        assertFalse(isChapterRead(1, 0))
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
}
