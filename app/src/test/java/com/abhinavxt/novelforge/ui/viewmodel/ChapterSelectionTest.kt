package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.ChapterFilters
import com.abhinavxt.novelforge.data.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterSelectionTest {
    private val d = listOf("a", "b", "c", "d", "e")

    @Test fun rangeIsInclusiveEitherDirection() {
        assertEquals(setOf("b", "c", "d"), rangeSelect(d, "b", "d"))
        assertEquals(setOf("b", "c", "d"), rangeSelect(d, "d", "b"))
        assertEquals(setOf("c"), rangeSelect(d, "c", "c"))
    }

    @Test fun rangeWithHiddenRowIsEmpty() {
        assertEquals(emptySet<String>(), rangeSelect(d, "b", "zzz"))
    }

    @Test fun invertOnlyDisplayed() {
        assertEquals(setOf("a", "c", "d", "e"), invertSelection(d, setOf("b", "hidden")))
        assertEquals(d.toSet(), invertSelection(d, emptySet()))
    }

    @Test fun fillRangeBridgesGaps() {
        assertEquals(setOf("b", "c", "d"), fillRange(d, setOf("b", "d")))
        assertEquals(setOf("b"), fillRange(d, setOf("b")))
        assertEquals(emptySet<String>(), fillRange(d, emptySet()))
    }

    private fun ch(id: String, n: Int) = Chapter(id, n, "T$n", "u$id", false)

    @Test fun bulkTargetsHighestAndLowest() {
        val cs = listOf(ch("a", 1), ch("b", 2), ch("c", 3))
        val (hi, lo) = bulkMarkTargets(cs, setOf("c", "a"))
        assertEquals("c", hi?.id)
        assertEquals("a", lo?.id)
    }

    @Test fun bulkTargetsTieUsesStoredOrder() {
        val cs = listOf(ch("a", 0), ch("b", 0), ch("c", 0))
        val (hi, lo) = bulkMarkTargets(cs, setOf("a", "b", "c"))
        assertEquals("c", hi?.id)
        assertEquals("a", lo?.id)
    }

    @Test fun bulkTargetsEmpty() {
        val (hi, lo) = bulkMarkTargets(listOf(ch("a", 1)), setOf("zzz"))
        assertNull(hi); assertNull(lo)
    }

    @Test fun bookmarkLabel() {
        assertEquals("Ch. 5 (whole chapter)", bookmarkChapterLabel(5, -1))
        assertEquals("Ch. 5", bookmarkChapterLabel(5, 3))
    }

    @Test fun filtersActiveFlag() {
        assertEquals(false, ChapterFilters().isActive)
        assertEquals(true, ChapterFilters(bookmarked = true).isActive)
    }
}
