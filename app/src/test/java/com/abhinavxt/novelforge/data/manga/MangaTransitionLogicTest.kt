package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaTransitionLogicTest {

    // ── gap ──
    @Test fun consecutiveChaptersHaveNoGap() = assertEquals(0, chapterGap(12, 13))
    @Test fun skippedChaptersAreCounted() {
        assertEquals(2, chapterGap(12, 15))
        assertEquals(2, chapterGap(15, 12))
    }
    @Test fun sameNumberHasNoGap() = assertEquals(0, chapterGap(5, 5))

    @Test fun nextTransitionFindsTheNextNumberAndGap() {
        val t = chapterTransition(TransitionSide.NEXT, 3, listOf(1, 2, 3, 6, 7))
        assertEquals(6, t.toNumber)
        assertEquals(2, t.gap)
    }
    @Test fun previousTransitionFindsThePreviousNumber() {
        val t = chapterTransition(TransitionSide.PREVIOUS, 6, listOf(1, 2, 3, 6, 7))
        assertEquals(3, t.toNumber)
        assertEquals(2, t.gap)
    }
    @Test fun noNeighbourMeansNoTargetAndNoGap() {
        val t = chapterTransition(TransitionSide.NEXT, 7, listOf(1, 7))
        assertNull(t.toNumber)
        assertEquals(0, t.gap)
        assertNull(chapterTransition(TransitionSide.PREVIOUS, 1, listOf(1, 7)).toNumber)
    }

    // ── strip slots ──
    @Test fun cardsWrapThePages() {
        val slots = buildStripSlots(listOf(1, 2), previousCard = true, nextCard = true)
        assertEquals(5, slots.size)
        assertEquals(TransitionSide.PREVIOUS, slots.first().transition)
        assertEquals(TransitionSide.NEXT, slots.last().transition)
        assertEquals(listOf(0, 1, 1), slots.drop(1).take(3).map { it.pageIndex })
        assertEquals(listOf(0, 0, 1), slots.drop(1).take(3).map { it.sliceIndex })
    }
    @Test fun noCardsMeansOnlyPages() {
        val slots = buildStripSlots(listOf(1, 1, 1), previousCard = false, nextCard = false)
        assertEquals(3, slots.size)
        assertTrue(slots.none { it.isTransition })
    }
    @Test fun firstSlotOfPageSkipsTheLeadingCard() {
        val slots = buildStripSlots(listOf(1, 3, 1), previousCard = true, nextCard = true)
        assertArrayEquals(intArrayOf(1, 2, 5), firstSlotOfPages(slots, 3))
    }
    @Test fun cardsCountAsEdgePagesNeverAsPagesOfTheirOwn() {
        val slots = buildStripSlots(listOf(1, 2), previousCard = true, nextCard = true)
        assertEquals(0, pageForSlot(slots, 0, 2)) // previous card
        assertEquals(0, pageForSlot(slots, 1, 2))
        assertEquals(1, pageForSlot(slots, 2, 2))
        assertEquals(1, pageForSlot(slots, 3, 2))
        assertEquals(1, pageForSlot(slots, 4, 2)) // next card
        assertEquals(-1, pageForSlot(emptyList(), 0, 0))
    }

    // ── multi-chapter strip ──
    private val two = listOf(StripSegment("a", 5, listOf(1, 2)), StripSegment("b", 6, listOf(1, 1, 3)))

    @Test fun dividerSitsBetweenSegmentsAndPageIndicesRunOn() {
        val slots = buildStripSlots(two, previousCard = false, tail = TailState.None)
        assertEquals(3 + 1 + 5, slots.size)
        val divider = slots[3]
        assertEquals(StripCardKind.DIVIDER, divider.card!!.kind)
        assertEquals("card:divider:b", divider.card!!.key)
        assertEquals(5, divider.card!!.fromNumber)
        assertEquals(6, divider.card!!.toNumber)
        assertEquals(0, divider.card!!.gap)
        assertEquals(listOf(2, 3, 4, 4, 4), slots.drop(4).map { it.pageIndex })
    }
    @Test fun dividerKeepsTheChapterGapWarning() {
        val slots = buildStripSlots(
            listOf(StripSegment("a", 5, listOf(1)), StripSegment("b", 9, listOf(1))), false, TailState.None
        )
        assertEquals(3, slots[1].card!!.gap)
    }
    @Test fun dividerCountsAsTheLastPageOfThePreviousChapter() {
        val slots = buildStripSlots(two, previousCard = true, tail = TailState.End)
        // previous, p0, p1, p1, divider, p2, p3, p4, p4, p4, end
        assertEquals(11, slots.size)
        assertEquals(0, pageForSlot(slots, 0, 5))
        assertEquals(2 - 1, pageForSlot(slots, 4, 5))
        assertEquals(4, pageForSlot(slots, 10, 5))
        assertEquals(2, pageForSlot(slots, 5, 5))
    }
    @Test fun firstSlotOfPagesSkipsDividers() {
        val slots = buildStripSlots(two, previousCard = false, tail = TailState.None)
        assertArrayEquals(intArrayOf(0, 1, 4, 5, 6), firstSlotOfPages(slots, 5))
    }
    @Test fun tailCardPerState() {
        fun tail(t: TailState) = buildStripSlots(two, false, t).last().card
        assertNull(tail(TailState.None))
        assertEquals(StripCardKind.TAIL_NEXT, tail(TailState.Next("c", 7))!!.kind)
        assertEquals("card:next:c", tail(TailState.Next("c", 7))!!.key)
        assertEquals(StripCardKind.TAIL_LOADING, tail(TailState.Loading(7))!!.kind)
        assertEquals(7, tail(TailState.Loading(7))!!.toNumber)
        val failed = tail(TailState.Failed("c", "offline"))!!
        assertEquals(StripCardKind.TAIL_FAILED, failed.kind)
        assertEquals("offline", failed.message)
        assertEquals("c", failed.chapterId)
        assertEquals(StripCardKind.TAIL_END, tail(TailState.End)!!.kind)
    }
    @Test fun nextTailWithoutKnownChapterKeysOnTheLastSegment() {
        assertEquals("card:next:b", buildStripSlots(two, false, TailState.Next()).last().card!!.key)
    }
    @Test fun tailCountsAsTheLastPage() {
        val slots = buildStripSlots(two, false, TailState.End)
        assertEquals(4, pageForSlot(slots, slots.lastIndex, 5))
    }
    @Test fun cardKeysAreUnique() {
        val keys = buildStripSlots(
            listOf(StripSegment("a", 1, listOf(1)), StripSegment("b", 2, listOf(1)), StripSegment("c", 3, listOf(1))),
            true, TailState.Next("d", 4)
        ).mapNotNull { it.card?.key }
        assertEquals(keys.size, keys.toSet().size)
    }
    @Test fun emptySegmentsMakeNoSlotsExceptCards() {
        assertTrue(buildStripSlots(emptyList(), false, TailState.None).isEmpty())
    }

    // ── pager slots ──
    @Test fun pagerSlotsSkipThePreviousCard() {
        assertEquals(5, pagerPageCount(3, previousCard = true, nextCard = true))
        assertEquals(TransitionSide.PREVIOUS, pagerSlot(0, 3, true).transition)
        assertEquals(0, pagerSlot(1, 3, true).spread)
        assertEquals(2, pagerSlot(3, 3, true).spread)
        assertEquals(TransitionSide.NEXT, pagerSlot(4, 3, true).transition)
    }
    @Test fun pagerWithoutPreviousCardStartsAtSpreadZero() {
        assertEquals(0, pagerSlot(0, 3, false).spread)
        assertNull(pagerSlot(0, 3, false).transition)
        assertEquals(TransitionSide.NEXT, pagerSlot(3, 3, false).transition)
        assertEquals(2, pagerPageOfSpread(1, true))
        assertEquals(1, pagerPageOfSpread(1, false))
    }

    // ── offset re-apply ──
    @Test fun offsetIsReappliedOnceWhenTheOpeningPageTurnsReady() {
        assertTrue(shouldReapplyOffset(wasReady = false, isReady = true, offset = 0.4f, userMoved = false))
    }
    @Test fun noReapplyWhenAlreadyReadyStillLoadingOrUserMoved() {
        assertFalse(shouldReapplyOffset(true, true, 0.4f, false))
        assertFalse(shouldReapplyOffset(false, false, 0.4f, false))
        assertFalse(shouldReapplyOffset(false, true, 0.4f, true))
    }
    @Test fun noReapplyAtTheTopOfThePage() {
        assertFalse(shouldReapplyOffset(false, true, 0f, false))
    }

    // ── fit width ──
    @Test fun tallPageOverflowsAtFitWidth() {
        assertTrue(fitWidthOverflows(1000, 3000, 1080, 2000))
        assertFalse(fitWidthOverflows(1000, 1200, 1080, 2000))
    }
    @Test fun fitWidthDecodeKeepsProportions() {
        assertEquals(2160 to 3240, fitWidthDecodeSize(1000, 1500, 1080))
    }
    @Test fun fitWidthDecodeIsClampedToMaxSide() {
        val (w, h) = fitWidthDecodeSize(1000, 3000, 1080)
        assertEquals(4096, h)
        assertEquals(1365, w)
        val (w2, h2) = fitWidthDecodeSize(1000, 20000, 1080)
        assertTrue(w2 <= MAX_DECODE_SIDE && h2 <= MAX_DECODE_SIDE && w2 >= 1 && h2 >= 1)
        val (w3, h3) = fitWidthDecodeSize(8000, 1000, 3000)
        assertEquals(4096, w3)
        assertTrue(h3 in 1..4096)
    }
    @Test fun scrollTapScrollsUntilTheEdge() {
        assertEquals(ScrollTapAction.SCROLL, scrollTapAction(true, 0, 5000))
        assertEquals(ScrollTapAction.TURN, scrollTapAction(true, 5000, 5000))
        assertEquals(ScrollTapAction.SCROLL, scrollTapAction(false, 100, 5000))
        assertEquals(ScrollTapAction.TURN, scrollTapAction(false, 0, 5000))
        assertEquals(ScrollTapAction.TURN, scrollTapAction(true, 0, 0))
    }
    @Test fun transitionIsUnknownWithoutChapterNumbers() {
        assertTrue(chapterTransition(TransitionSide.NEXT, 3, emptyList()).unknown)
        assertFalse(chapterTransition(TransitionSide.NEXT, 3, listOf(1, 2, 3)).unknown)
        assertNull(chapterTransition(TransitionSide.NEXT, 3, listOf(1, 2, 3)).toNumber)
    }

    // ── vertical paged mode ──
    @Test fun verticalPagedTapsUseTopAndBottomThirds() {
        val l = MangaTapLayout.THIRDS
        assertEquals(MangaTap.PREVIOUS, mangaTapAction(0.5f, 0.1f, MangaReaderMode.PAGED_VERTICAL, l))
        assertEquals(MangaTap.NEXT, mangaTapAction(0.5f, 0.9f, MangaReaderMode.PAGED_VERTICAL, l))
        assertEquals(MangaTap.MENU, mangaTapAction(0.1f, 0.5f, MangaReaderMode.PAGED_VERTICAL, l))
    }
    @Test fun verticalModeParsesAndIsNotASpread() {
        assertEquals(MangaReaderMode.PAGED_VERTICAL, MangaReaderMode.parse("PAGED_VERTICAL"))
        assertFalse(MangaReaderMode.PAGED_VERTICAL.isSpread)
    }
}

class EdgeSwipeTargetTest {
    private val n = TransitionSide.NEXT
    private val p = TransitionSide.PREVIOUS

    @Test fun ltrLeftDragOnEndCardGoesNext() =
        org.junit.Assert.assertEquals(n, edgeSwipeTarget(n, -250f, 0f, 1000f, rtl = false, vertical = false))

    @Test fun ltrRightDragOnEndCardDoesNothing() =
        org.junit.Assert.assertNull(edgeSwipeTarget(n, 250f, 0f, 1000f, rtl = false, vertical = false))

    @Test fun rtlRightDragOnEndCardGoesNext() =
        org.junit.Assert.assertEquals(n, edgeSwipeTarget(n, 250f, 0f, 1000f, rtl = true, vertical = false))

    @Test fun rtlLeftDragOnEndCardDoesNothing() =
        org.junit.Assert.assertNull(edgeSwipeTarget(n, -250f, 0f, 1000f, rtl = true, vertical = false))

    @Test fun verticalIgnoresRtlFlag() =
        org.junit.Assert.assertEquals(n, edgeSwipeTarget(n, -250f, 0f, 1000f, rtl = true, vertical = true))

    @Test fun tinyDragIgnored() =
        org.junit.Assert.assertNull(edgeSwipeTarget(n, -50f, 0f, 1000f, rtl = false, vertical = false))

    @Test fun fastFlingWithSmallDragCounts() =
        org.junit.Assert.assertEquals(n, edgeSwipeTarget(n, -40f, -3000f, 1000f, rtl = false, vertical = false))

    @Test fun flingWithoutAnyDragIgnored() =
        org.junit.Assert.assertNull(edgeSwipeTarget(n, 0f, -3000f, 1000f, rtl = false, vertical = false))

    @Test fun previousCardGoesBackOnRightDragLtr() =
        org.junit.Assert.assertEquals(p, edgeSwipeTarget(p, 250f, 0f, 1000f, rtl = false, vertical = false))

    @Test fun previousCardForwardDragDoesNothing() =
        org.junit.Assert.assertNull(edgeSwipeTarget(p, -250f, 0f, 1000f, rtl = false, vertical = false))

    @Test fun previousCardRtlGoesBackOnLeftDrag() =
        org.junit.Assert.assertEquals(p, edgeSwipeTarget(p, -250f, 0f, 1000f, rtl = true, vertical = false))

    @Test fun noCardNoTarget() =
        org.junit.Assert.assertNull(edgeSwipeTarget(null, -900f, -5000f, 1000f, rtl = false, vertical = false))
}
