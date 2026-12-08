package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterWindowTest {

    private fun ch(id: String, n: Int, status: WindowStatus = WindowStatus.Ready) = WindowChapter(id, n, true, status)
    private val window3 = ChapterWindow(listOf(ch("a", 1), ch("b", 2), ch("c", 3)))

    // ── append trigger ──
    @Test fun appendsWhenVisiblePageIsWithinThresholdOfTheEnd() {
        assertFalse(shouldAppend(14, 20, 5, true, false, false))
        assertTrue(shouldAppend(15, 20, 5, true, false, false))
        assertTrue(shouldAppend(19, 20, 5, true, false, false))
    }
    @Test fun neverAppendsWithoutANextChapter() {
        assertFalse(shouldAppend(19, 20, 5, false, false, true))
    }
    @Test fun shortChapterAppendsImmediately() {
        assertTrue(shouldAppend(0, 3, 5, true, false, false))
    }
    @Test fun defaultThresholdIsFivePages() {
        assertTrue(shouldAppend(visiblePage = 5, lastSegmentSize = 10, hasNext = true, wifiOnlyAndMetered = false, tailCardVisible = false))
        assertFalse(shouldAppend(visiblePage = 4, lastSegmentSize = 10, hasNext = true, wifiOnlyAndMetered = false, tailCardVisible = false))
    }
    @Test fun customThresholds() {
        assertFalse(shouldAppend(26, 30, 3, true, false, false))
        assertTrue(shouldAppend(27, 30, 3, true, false, false))
        assertTrue(shouldAppend(10, 30, 20, true, false, false))
        assertFalse(shouldAppend(9, 30, 20, true, false, false))
    }
    @Test fun tailCardVisibleAppends() {
        assertTrue(shouldAppend(0, 100, 5, true, false, true))
    }

    // ── Wi-Fi gate ──
    @Test fun meteredWifiOnlyWaitsForTheTailCard() {
        assertFalse(shouldAppend(19, 20, 5, true, true, false))
        assertTrue(shouldAppend(19, 20, 5, true, true, true))
    }

    // ── window ops ──
    @Test fun appendKeepsAtMostThreeDroppingTheEarliest() {
        val w = window3.append(ch("d", 4))
        assertEquals(listOf("b", "c", "d"), w.ids)
    }
    @Test fun appendNeverDropsTheKeptChapter() {
        val w = window3.append(ch("d", 4), keepId = "a")
        assertEquals(listOf("a", "b", "c", "d"), w.ids)
    }
    @Test fun appendExistingReplacesInPlace() {
        val w = window3.append(ch("b", 2, WindowStatus.Failed("x")))
        assertEquals(listOf("a", "b", "c"), w.ids)
        assertEquals(WindowStatus.Failed("x"), w.chapters[1].status)
    }
    @Test fun replaceAbsentIsNoOp() {
        assertEquals(window3, window3.replace(ch("z", 9)))
    }
    @Test fun resetLeavesOnlyTheTarget() {
        assertEquals(listOf("z"), window3.reset(ch("z", 9)).ids)
    }
    @Test fun removeDropsIds() {
        assertEquals(listOf("c"), window3.remove(listOf("a", "b")).ids)
    }

    // ── unload set ──
    @Test fun unloadsChaptersBelowTheOneBeforeVisible() {
        assertEquals(emptyList<String>(), unloadSet(window3, "a"))
        assertEquals(emptyList<String>(), unloadSet(window3, "b"))
        assertEquals(listOf("a"), unloadSet(window3, "c"))
        assertEquals(emptyList<String>(), unloadSet(window3, "missing"))
    }

    // ── segments ──
    private val segs = layoutSegments(listOf(Triple("a", 1, 3), Triple("b", 2, 2), Triple("c", 3, 4)))

    @Test fun layoutComputesFirstIndex() {
        assertEquals(listOf(0, 3, 5), segs.map { it.firstIndex })
        assertEquals(9, segs.last().endIndex)
    }
    @Test fun flattenAndKeyLookup() {
        val flat = flattenPages(segs)
        assertEquals(9, flat.size)
        assertEquals(PageKey("b", 1), flat[4])
        assertEquals(4, flatIndexOf(segs, "b", 1))
        assertEquals(PageKey("b", 1), keyAtFlatIndex(segs, 4))
        assertEquals(-1, flatIndexOf(segs, "b", 2))
        assertEquals(-1, flatIndexOf(segs, "zz", 0))
        assertNull(keyAtFlatIndex(segs, 9))
        assertNull(keyAtFlatIndex(segs, -1))
        assertEquals("c", segmentAtFlatIndex(segs, 5)!!.chapterId)
    }
    @Test fun keysStayValidAfterUnloadingEarlierChapters() {
        val after = layoutSegments(listOf(Triple("b", 2, 2), Triple("c", 3, 4)))
        assertEquals(PageKey("c", 2), keyAtFlatIndex(segs, flatIndexOf(segs, "c", 2)))
        assertEquals(2, flatIndexOf(after, "c", 0))
        assertEquals(PageKey("c", 2), keyAtFlatIndex(after, flatIndexOf(after, "c", 2)))
        assertEquals(-1, flatIndexOf(after, "a", 0))
    }
}
