package com.abhinavxt.novelforge.ui.screens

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

    @Test fun webtoonWaitsOnlyForLoadingPages() {
        assertFalse(autoScrollShouldWait(false, false, true))
        assertTrue(autoScrollShouldWait(true, false, false))
        assertTrue(autoScrollShouldWait(false, true, true))
        assertFalse(autoScrollShouldWait(false, true, false))
    }

    @Test fun pagedStepDecision() {
        assertEquals(PagedAutoStep.TURN, pagedAutoStep(2, 10, false, false))
        assertEquals(PagedAutoStep.WAIT, pagedAutoStep(2, 10, true, false))
        assertEquals(PagedAutoStep.WAIT, pagedAutoStep(2, 10, false, true))
        assertEquals(PagedAutoStep.END, pagedAutoStep(9, 10, false, false))
        assertEquals(PagedAutoStep.WAIT, pagedAutoStep(9, 10, false, true))
    }
}
