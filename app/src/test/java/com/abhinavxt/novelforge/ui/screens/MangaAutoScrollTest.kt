package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.data.manga.PageLoad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaAutoScrollTest {
    @Test fun speedScalesWithLevelAndViewport() {
        // level 4 = 6 screens a minute = 0.1 screen a second
        assertEquals(200f, autoScrollPxPerSecond(4, 2000), 0.01f)
        assertTrue(autoScrollPxPerSecond(10, 2000) > autoScrollPxPerSecond(1, 2000))
        assertEquals(autoScrollPxPerSecond(10, 1000), autoScrollPxPerSecond(99, 1000), 0.001f)
        assertEquals(autoScrollPxPerSecond(1, 1000), autoScrollPxPerSecond(-5, 1000), 0.001f)
        assertEquals(0f, autoScrollPxPerSecond(5, -3), 0f)
    }

    @Test fun pageIntervalShrinksWithLevel() {
        assertEquals(11_000L, autoScrollPageIntervalMs(1))
        assertEquals(2_000L, autoScrollPageIntervalMs(10))
        assertEquals(2_000L, autoScrollPageIntervalMs(50))
        assertEquals(11_000L, autoScrollPageIntervalMs(0))
    }

    @Test fun accumulateCarriesFractionsAndCapsHitches() {
        assertEquals(1.5f, autoScrollAccumulate(0.5f, 60f, 16_666_667L), 0.01f)
        // a 2 second hitch counts as 100 ms
        assertEquals(10f, autoScrollAccumulate(0f, 100f, 2_000_000_000L), 0.001f)
        assertEquals(3f, autoScrollAccumulate(3f, 100f, -5L), 0f)
    }

    @Test fun pausedByTouchBarsOrSheet() {
        assertFalse(autoScrollPaused(false, false, false))
        assertTrue(autoScrollPaused(true, false, false))
        assertTrue(autoScrollPaused(false, true, false))
        assertTrue(autoScrollPaused(false, false, true))
    }

    @Test fun webtoonStepSeparatesLoadingFromFailed() {
        val r = AutoPageState.READY; val l = AutoPageState.LOADING; val f = AutoPageState.FAILED
        assertEquals(WebtoonAutoStep.SCROLL, webtoonAutoStep(r, r, true))
        assertEquals(WebtoonAutoStep.WAIT, webtoonAutoStep(l, r, false))
        assertEquals(WebtoonAutoStep.WAIT, webtoonAutoStep(r, l, true))
        assertEquals(WebtoonAutoStep.SCROLL, webtoonAutoStep(r, l, false))
        assertEquals(WebtoonAutoStep.STOP, webtoonAutoStep(f, r, false))
        assertEquals(WebtoonAutoStep.STOP, webtoonAutoStep(r, f, true))
        assertEquals(WebtoonAutoStep.SCROLL, webtoonAutoStep(r, f, false))
    }

    @Test fun pageStatesFromLoads() {
        assertEquals(AutoPageState.READY, autoPageState(null))
        assertEquals(AutoPageState.READY, autoPageState(PageLoad.Ready("a", 1, 1)))
        assertEquals(AutoPageState.LOADING, autoPageState(PageLoad.Queued))
        assertEquals(AutoPageState.LOADING, autoPageState(PageLoad.Loading(null)))
        assertEquals(AutoPageState.FAILED, autoPageState(PageLoad.Failed("x", true)))
        assertEquals(AutoPageState.FAILED, autoSpreadState(listOf(AutoPageState.LOADING, AutoPageState.FAILED)))
        assertEquals(AutoPageState.LOADING, autoSpreadState(listOf(AutoPageState.READY, AutoPageState.LOADING)))
        assertEquals(AutoPageState.READY, autoSpreadState(emptyList()))
    }

    @Test fun tallPageDwellRestartsAtTheBottom() {
        assertEquals(100L, autoDwellElapsed(0L, false, 100))
        assertEquals(0L, autoDwellElapsed(5_000L, true, 100))
        assertEquals(100L, autoDwellElapsed(autoDwellElapsed(5_000L, true, 100), false, 100))
    }

    @Test fun emptyChapterAdvanceIsLimited() {
        assertEquals(AutoEndAction.ADVANCE, autoEndAction(true, true, false, 0))
        assertEquals(AutoEndAction.ADVANCE, autoEndAction(true, true, false, 5))
        assertEquals(AutoEndAction.ADVANCE, autoEndAction(true, true, true, 0))
        assertEquals(AutoEndAction.STOP, autoEndAction(true, true, true, 1))
        assertEquals(AutoEndAction.STOP, autoEndAction(false, true, false, 0))
        assertEquals(AutoEndAction.STOP, autoEndAction(true, false, false, 0))
    }

    @Test fun dragIsPastSlopTapIsNot() {
        assertFalse(touchIsDrag(2f, 2f, 8f))
        assertTrue(touchIsDrag(0f, 9f, 8f))
        assertTrue(touchIsDrag(-9f, 0f, 8f))
    }

    @Test fun pagedStepDecision() {
        assertEquals(PagedAutoStep.TURN, pagedAutoStep(2, 10, AutoPageState.READY))
        assertEquals(PagedAutoStep.WAIT, pagedAutoStep(2, 10, AutoPageState.LOADING))
        assertEquals(PagedAutoStep.STOP, pagedAutoStep(2, 10, AutoPageState.FAILED))
        assertEquals(PagedAutoStep.END, pagedAutoStep(9, 10, AutoPageState.READY))
        assertEquals(PagedAutoStep.END, pagedAutoStep(9, 10, AutoPageState.FAILED))
    }
}
