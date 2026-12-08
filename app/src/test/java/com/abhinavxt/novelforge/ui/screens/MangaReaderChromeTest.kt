package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.data.manga.MangaPageRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaReaderChromeTest {
    private val pages = listOf(1, 1, 1, 2, 2, 5).mapIndexed { i, n -> MangaPageRef("c$n", n, i, "f$i", 10, 10) }

    @Test fun sliderMappingRoundTripsAndReversesForRtl() {
        for (rtl in listOf(false, true)) for (p in 0..9) {
            assertEquals(p, localPageFor(sliderValueFor(p, 10, rtl), 10, rtl))
        }
        assertEquals(9f, sliderValueFor(0, 10, true))
        assertEquals(0, localPageFor(9f, 10, true))
        assertEquals(0f, sliderValueFor(0, 1, true))
    }

    @Test fun chapterRangeAndNeighbours() {
        assertEquals(3..4, chapterPageRange(pages, 2))
        assertTrue(chapterPageRange(pages, 9).isEmpty())
        assertEquals(3, adjacentChapterStart(pages, 1, 1))
        assertEquals(5, adjacentChapterStart(pages, 4, 1))
        assertEquals(0, adjacentChapterStart(pages, 3, -1))
        assertNull(adjacentChapterStart(pages, 0, -1))
        assertNull(adjacentChapterStart(pages, 5, 1))
    }

    @Test fun autoHideTriggersOnPageOrEighthOfPage() {
        assertFalse(scrolledAway(3, 0.2f, 3, 0.3f))
        assertTrue(scrolledAway(3, 0.2f, 3, 0.35f))
        assertTrue(scrolledAway(3, 0.2f, 4, 0.2f))
    }

    @Test fun pageDescriptionAndAnnouncement() {
        assertEquals("Page 3 of 20, Chapter 5", mangaPageDescription(3, 20, 5))
        assertEquals("Now reading Ch. 5", mangaChapterAnnouncement(null, 5))
        assertEquals("Now reading The Fall", mangaChapterAnnouncement("The Fall", 5))
        val pages = listOf(
            MangaPageRef("a", 1, 0, "0", 1, 1), MangaPageRef("a", 1, 1, "1", 1, 1), MangaPageRef("b", 2, 0, "0", 1, 1)
        )
        assertEquals(mapOf(1 to 2, 2 to 1), pageCountsByChapter(pages))
    }

    @Test fun chapterLabelFallsBackToNumber() {
        assertEquals("Ch. 7", mangaChapterLabel(" ", 7))
        assertEquals("Ch. 7", mangaChapterLabel(null, 7))
        assertEquals("Ch. 423 [g]", mangaChapterLabel("Ch. 423 [g]", 423))
    }
}
