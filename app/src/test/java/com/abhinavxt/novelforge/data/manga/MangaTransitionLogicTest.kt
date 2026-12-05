package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.model.TapZoneLayout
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
        val l = TapZoneLayout.entries.first { it != TapZoneLayout.DISABLED }
        assertEquals(MangaTap.PREVIOUS, mangaTapAction(0.5f, 0.1f, MangaReaderMode.PAGED_VERTICAL, l))
        assertEquals(MangaTap.NEXT, mangaTapAction(0.5f, 0.9f, MangaReaderMode.PAGED_VERTICAL, l))
        assertEquals(MangaTap.MENU, mangaTapAction(0.1f, 0.5f, MangaReaderMode.PAGED_VERTICAL, l))
    }
    @Test fun verticalModeParsesAndIsNotASpread() {
        assertEquals(MangaReaderMode.PAGED_VERTICAL, MangaReaderMode.parse("PAGED_VERTICAL"))
        assertFalse(MangaReaderMode.PAGED_VERTICAL.isSpread)
    }
}
