package com.abhinavxt.novelforge.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaThumbnailGridTest {
    @Test fun cellsMapRangeToChapterLocalNumbersAndStates() {
        val cells = thumbnailCells(10..13, currentIndex = 12) { it == 11 || it == 13 }
        assertEquals(listOf(1, 2, 3, 4), cells.map { it.number })
        assertEquals(listOf(10, 11, 12, 13), cells.map { it.flatIndex })
        assertEquals(listOf(true, false, true, false), cells.map { it.ready })
        assertEquals(listOf(false, false, true, false), cells.map { it.current })
    }

    @Test fun emptyRangeGivesNoCells() {
        assertTrue(thumbnailCells(IntRange.EMPTY, 0) { false }.isEmpty())
    }

    @Test fun currentOutsideTheChapterHighlightsNothing() {
        assertTrue(thumbnailCells(0..2, 9) { false }.none { it.current })
    }
}
