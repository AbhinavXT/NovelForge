package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertEquals
import org.junit.Test

class MangaReaderLogicSplitTest {

    private fun ref(i: Int, w: Int = 800, h: Int = 1200, ch: Int = 1) =
        MangaPageRef("c$ch", ch, i, "%04d.jpg".format(i), w, h)

    private val pages = listOf(ref(0), ref(1, 2000, 1200), ref(2), ref(3, 1600, 1000))

    @Test fun narrowPagesAreNotSplit() {
        val u = buildSplitUnits(pages.filter { !isWidePage(it) }, true, false) { false }
        assertEquals(listOf(Spread(0, 1), Spread(1, 1)), u)
    }

    @Test fun splitOffKeepsOneUnitPerPage() {
        val u = buildSplitUnits(pages, false, false) { false }
        assertEquals(pages.indices.map { Spread(it, 1) }, u)
    }

    @Test fun widePagesBecomeTwoUnits() {
        val u = buildSplitUnits(pages, true, true) { false }
        assertEquals(
            listOf(
                Spread(0, 1), Spread(1, 1, PagePart.FIRST), Spread(1, 1, PagePart.SECOND),
                Spread(2, 1), Spread(3, 1, PagePart.FIRST), Spread(3, 1, PagePart.SECOND)
            ),
            u
        )
    }

    @Test fun placeholderIsNeverSplit() {
        val u = buildSplitUnits(pages, true, false) { it == 1 }
        assertEquals(Spread(1, 1), u[1])
        assertEquals(5, u.size)
    }

    @Test fun rtlFirstHalfIsRight() {
        val p = ref(0, 2000, 1000)
        assertEquals(PageRegion(1000, 0, 2000, 1000), regionFor(p, PagePart.FIRST, true, null, false))
        assertEquals(PageRegion(0, 0, 1000, 1000), regionFor(p, PagePart.SECOND, true, null, false))
    }

    @Test fun ltrAndVerticalFirstHalfIsLeft() {
        val p = ref(0, 2000, 1000)
        assertEquals(PageRegion(0, 0, 1000, 1000), regionFor(p, PagePart.FIRST, false, null, false))
        assertEquals(PageRegion(1000, 0, 2000, 1000), regionFor(p, PagePart.SECOND, false, null, false))
    }

    @Test fun halfIntersectsCropAroundUncroppedCentre() {
        val p = ref(0, 2000, 1000)
        val crop = PageRegion(100, 50, 1700, 950)
        assertEquals(PageRegion(100, 50, 1000, 950), regionFor(p, PagePart.FIRST, false, crop, false))
        assertEquals(PageRegion(1000, 50, 1700, 950), regionFor(p, PagePart.SECOND, false, crop, false))
    }

    @Test fun horizontalOnlyKeepsFullHeight() {
        val p = ref(0, 800, 1200)
        assertEquals(PageRegion(40, 0, 760, 1200), regionFor(p, PagePart.WHOLE, false, PageRegion(40, 90, 760, 1100), true))
    }

    @Test fun wholeWithoutCropIsFullPage() =
        assertEquals(PageRegion(0, 0, 800, 1200), regionFor(ref(0), PagePart.WHOLE, false, null, false))

    @Test fun cropInsideOtherHalfFallsBackToHalf() {
        val p = ref(0, 2000, 1000)
        assertEquals(PageRegion(0, 10, 1000, 990), regionFor(p, PagePart.FIRST, false, PageRegion(1200, 10, 1900, 990), false))
    }

    private val units = buildSplitUnits(pages, true, false) { false }

    @Test fun unitIndexFindsHalves() {
        assertEquals(0, unitIndexOf(units, 0, false))
        assertEquals(1, unitIndexOf(units, 1, false))
        assertEquals(2, unitIndexOf(units, 1, true))
        assertEquals(3, unitIndexOf(units, 2, false))
        assertEquals(5, unitIndexOf(units, 3, true))
    }

    @Test fun secondHalfOfUnsplitPageResolvesToWhole() = assertEquals(0, unitIndexOf(units, 0, true))

    @Test fun unitIndexClamps() {
        assertEquals(units.lastIndex, unitIndexOf(units, 99, false))
        assertEquals(0, unitIndexOf(emptyList(), 3, false))
    }

    @Test fun offsetIsHalfOnlyForSecond() {
        assertEquals(0f, unitOffset(units[0]), 0f)
        assertEquals(0f, unitOffset(units[1]), 0f)
        assertEquals(0.5f, unitOffset(units[2]), 0f)
        assertEquals(true, isSecondHalfOffset(0.5f))
        assertEquals(false, isSecondHalfOffset(0.2f))
    }

    @Test fun pageTurningWideKeepsAnchorOnSamePage() {
        // Reading page 2 while page 1 is still a placeholder and then turns wide: the anchor re-finds page 2.
        val before = buildSplitUnits(pages, true, false) { it == 1 }
        val anchor = before[unitIndexOf(before, 2, false)]
        assertEquals(2, unitIndexOf(before, 2, false))
        val after = buildSplitUnits(pages, true, false) { false }
        val idx = unitIndexOf(after, anchor.first, unitOffset(anchor) >= 0.5f)
        assertEquals(Spread(2, 1), after[idx])
        assertEquals(3, idx)
    }

    @Test fun secondHalfAnchorSurvivesAnEarlierPageTurningWide() {
        val wide = listOf(ref(0, 2000, 1000), ref(1, 2000, 1000))
        val before = buildSplitUnits(wide, true, false) { it == 0 }
        val anchor = before[unitIndexOf(before, 1, true)]
        val after = buildSplitUnits(wide, true, false) { false }
        assertEquals(3, unitIndexOf(after, anchor.first, unitOffset(anchor) >= 0.5f))
    }

    @Test fun currentPageTurningWideLandsOnFirstHalf() {
        val after = buildSplitUnits(pages, true, false) { false }
        assertEquals(1, unitIndexOf(after, 1, false))
    }

    @Test fun endOfChapterIsTheLastUnitNotTheLastPage() {
        // Last page is wide: its first half (index 4) is not the end, its second half (5) is.
        assertEquals(5, units.lastIndex)
        assertEquals(PagePart.FIRST, units[4].part)
    }
}
