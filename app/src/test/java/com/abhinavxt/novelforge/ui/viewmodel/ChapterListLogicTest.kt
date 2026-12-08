package com.abhinavxt.novelforge.ui.viewmodel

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
}
