package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.data.manga.PageLoad
import com.abhinavxt.novelforge.data.manga.webtoonScrollTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    // ── Pause model ──

    private fun run(vararg events: AutoEvent, from: AutoScrollMachine = AutoScrollMachine()) =
        events.fold(from) { m, e -> reduceAutoScroll(m, e) }

    @Test fun startedMachineMovesUntilAReasonHolds() {
        val running = run(AutoEvent.Start)
        assertTrue(running.active)
        for (e in listOf(AutoEvent.BarsShown, AutoEvent.SheetOpened, AutoEvent.Touch(true), AutoEvent.LifecyclePaused)) {
            val held = run(e, from = running)
            assertFalse("$e", held.active)
            assertTrue("$e keeps running", held.running)
            assertTrue(held.paused)
        }
    }

    @Test fun eachReasonReleasesOnItsOwnAndAllMustClear() {
        val m = run(AutoEvent.Start, AutoEvent.BarsShown, AutoEvent.Touch(true))
        assertFalse(run(AutoEvent.BarsHidden, from = m).active)
        assertTrue(run(AutoEvent.BarsHidden, AutoEvent.Touch(false), from = m).active)
        val paused = run(AutoEvent.Start, AutoEvent.LifecyclePaused)
        assertTrue(paused.running)
        assertFalse(paused.active)
        assertTrue(run(AutoEvent.LifecycleResumed, from = paused).active)
        // Lifecycle events alone never start auto-scroll.
        assertFalse(run(AutoEvent.LifecyclePaused, AutoEvent.LifecycleResumed).running)
    }

    @Test fun pageMenuStopsAndOffMachineNeverMoves() {
        val m = run(AutoEvent.Start, AutoEvent.PageMenuOpened)
        assertFalse(m.running)
        assertFalse(run(AutoEvent.BarsHidden, AutoEvent.PageMenuClosed, from = m).active)
        assertFalse(run(AutoEvent.BarsHidden).active)
    }

    @Test fun closingSettingsSheetHidesBarsAndResumesAfterTheDelay() {
        val m = run(AutoEvent.Start, AutoEvent.BarsShown, AutoEvent.SheetOpened)
        val closed = run(AutoEvent.SheetClosed(resume = true, nowMs = 1_000L), from = m)
        assertTrue(closed.running)
        assertFalse(PauseReason.BARS in closed.reasons)
        assertFalse(closed.active)
        assertEquals(1_000L + AUTO_RESUME_DELAY_MS, closed.resumeAtMs)
        assertFalse(run(AutoEvent.Tick(1_000L + AUTO_RESUME_DELAY_MS - 1), from = closed).active)
        assertTrue(run(AutoEvent.Tick(1_000L + AUTO_RESUME_DELAY_MS), from = closed).active)
    }

    @Test fun resumeAfterSheetIsDueOnlyTheDelayAfterTheCloseWhateverOpenedItAndHowLongItStayedOpen() {
        // Opened long before, bars shown on top: the delay counts from the close, not the open.
        val m = run(AutoEvent.Start, AutoEvent.BarsShown, AutoEvent.SheetOpened, AutoEvent.Tick(50_000L))
        val closed = run(AutoEvent.SheetClosed(resume = true, nowMs = 60_000L), from = m)
        assertEquals(setOf<PauseReason>(), closed.reasons)
        assertTrue(run(AutoEvent.Tick(60_000L + AUTO_RESUME_DELAY_MS), from = closed).active)
    }

    @Test fun closingASheetWithoutResumeJustReleasesIt() {
        val m = run(AutoEvent.Start, AutoEvent.BarsShown, AutoEvent.SheetOpened)
        val closed = run(AutoEvent.SheetClosed(resume = false, nowMs = 0L), from = m)
        assertEquals(setOf(PauseReason.BARS), closed.reasons)
        assertNull(closed.resumeAtMs)
        // Settings closed while off: nothing starts.
        assertFalse(run(AutoEvent.SheetOpened, AutoEvent.SheetClosed(true, 0L)).running)
    }

    @Test fun configChangeKeepsRunningButBackgroundingStops() {
        val m = run(AutoEvent.Start)
        assertTrue(run(AutoEvent.Stopped(changingConfigurations = true), from = m).running)
        assertFalse(run(AutoEvent.Stopped(changingConfigurations = false), from = m).running)
    }

    @Test fun readerLeftClearsReasonsButKeepsRunning() {
        val m = run(AutoEvent.Start, AutoEvent.BarsShown, AutoEvent.Touch(true), AutoEvent.ReaderLeft)
        assertTrue(m.running)
        assertTrue(m.reasons.isEmpty())
    }

    @Test fun buttonStateIsStartResumeOrStop() {
        assertEquals(AutoButtonState.START, autoButtonState(AutoScrollMachine()))
        assertEquals(AutoButtonState.RESUME, autoButtonState(run(AutoEvent.Start, AutoEvent.BarsShown)))
        assertEquals(AutoButtonState.STOP, autoButtonState(run(AutoEvent.Start)))
        assertEquals(AutoButtonState.START, autoButtonState(run(AutoEvent.Start, AutoEvent.Stop)))
    }

    // ── Ticks ──

    @Test fun pagedElapsedIsKeptAcrossAPause() {
        // 3 s of dwell at level 4 (8 s), a pause, then the next ticks carry on from 3 s.
        var elapsed = 0L
        repeat(30) { elapsed = pagedTick(elapsed, 100, false, 4, PagedAutoStep.TURN).elapsedMs }
        assertEquals(3_000L, elapsed)
        val resumed = pagedTick(elapsed, 100, false, 4, PagedAutoStep.TURN)
        assertEquals(3_100L, resumed.elapsedMs)
        assertEquals(AutoDecision.CONTINUE, resumed.decision)
    }

    @Test fun pagedTurnsOnceTheIntervalHasPassed() {
        val interval = autoScrollPageIntervalMs(4)
        assertEquals(AutoDecision.CONTINUE, pagedTick(interval - 200, 100, false, 4, PagedAutoStep.TURN).decision)
        assertEquals(AutoDecision.TURN, pagedTick(interval - 100, 100, false, 4, PagedAutoStep.TURN).decision)
        assertEquals(AutoDecision.WAIT, pagedTick(interval, 100, false, 4, PagedAutoStep.WAIT).decision)
        assertEquals(AutoDecision.END, pagedTick(interval, 100, false, 4, PagedAutoStep.END).decision)
        assertEquals(AutoDecision.STOP, pagedTick(interval, 100, false, 4, PagedAutoStep.STOP).decision)
    }

    @Test fun pagedKeepsTurningAfterAnInterruptedTurn() {
        val interval = autoScrollPageIntervalMs(4)
        val first = pagedTick(interval - 100, 100, false, 4, PagedAutoStep.TURN)
        assertEquals(AutoDecision.TURN, first.decision)
        // The turn was cancelled and the page did not change: the clock is still full, so the next tick turns again.
        val again = pagedTick(first.elapsedMs, 100, false, 4, PagedAutoStep.TURN)
        assertEquals(AutoDecision.TURN, again.decision)
        assertEquals(interval, again.elapsedMs)
    }

    @Test fun pagedHoldsWhileATallPageScrolls() {
        assertEquals(0L, pagedTick(5_000L, 100, true, 4, PagedAutoStep.TURN).elapsedMs)
    }

    @Test fun webtoonTickAccumulatesWholePixelsAndCarriesTheRest() {
        val t = webtoonTick(0.5f, 16_666_667L, 4, 2000, WebtoonAutoStep.SCROLL, true)
        assertEquals(AutoDecision.CONTINUE, t.decision)
        // 200 px/s over one 60 Hz frame is 3.33 px, plus the 0.5 carried
        assertEquals(3, t.scrollPx)
        assertEquals(0.83f, t.carry, 0.01f)
    }

    @Test fun webtoonTickDecisionsAtTheEdges() {
        assertEquals(AutoDecision.STOP, webtoonTick(1f, 1_000_000L, 4, 2000, WebtoonAutoStep.STOP, true).decision)
        assertEquals(AutoDecision.WAIT, webtoonTick(1f, 1_000_000L, 4, 2000, WebtoonAutoStep.WAIT, true).decision)
        assertEquals(0f, webtoonTick(1f, 1_000_000L, 4, 2000, WebtoonAutoStep.WAIT, true).carry, 0f)
        assertEquals(AutoDecision.END, webtoonTick(1f, 1_000_000L, 4, 2000, WebtoonAutoStep.SCROLL, false).decision)
        // a failed page wins over reaching the end
        assertEquals(AutoDecision.STOP, webtoonTick(0f, 1L, 4, 2000, WebtoonAutoStep.STOP, false).decision)
    }

    @Test fun captionsFollowMode() {
        assertEquals("8 s per page", autoScrollCaption(4, paged = true))
        assertEquals("\u2248 1 screen / 10 s", autoScrollCaption(4, paged = false))
    }

    @Test fun tickWithoutAPendingResumeChangesNothing() {
        val m = run(AutoEvent.Start, AutoEvent.BarsShown)
        assertEquals(m, run(AutoEvent.Tick(99_999L), from = m))
        val live = run(AutoEvent.Start)
        assertEquals(live, run(AutoEvent.Tick(1L), from = live))
    }

    @Test fun closingTheSheetWhileTouchedKeepsTheTouchReason() {
        val m = run(AutoEvent.Start, AutoEvent.SheetOpened, AutoEvent.Touch(true))
        val closed = run(AutoEvent.SheetClosed(resume = true, nowMs = 0L), from = m)
        assertTrue(PauseReason.TOUCH in closed.reasons)
        assertFalse(PauseReason.SHEET in closed.reasons)
        val later = run(AutoEvent.Tick(AUTO_RESUME_DELAY_MS), from = closed)
        assertFalse(later.active)
        assertTrue(run(AutoEvent.Touch(false), from = later).active)
    }

    private fun autoState() = MangaAutoScrollState(5, true, {}, {})

    @Test fun startAndChapterChangeResetThePagedDwellClock() {
        val a = autoState()
        a.dwellPage = 3; a.dwellMs = 7_900L
        a.start()
        assertEquals(-1, a.dwellPage); assertEquals(0L, a.dwellMs)
        a.dwellPage = 0; a.dwellMs = 5_000L
        a.chapterShown()
        assertEquals(-1, a.dwellPage); assertEquals(0L, a.dwellMs)
        a.dwellPage = 0; a.dwellMs = 5_000L
        a.resetDwell()
        assertEquals(0L, a.dwellMs)
    }

    @Test fun chapterEndRetriesDoNotCountAsEmptyHopsWhileAnAdvanceIsInFlight() {
        val a = autoState()
        assertEquals(AutoEndAction.ADVANCE, a.onChapterEnd(hasNext = true, chapterEmpty = true))
        assertEquals(1, a.emptyHops)
        // The 1 s retries while the next chapter is still opening are ignored: no hop counted, no stop.
        assertNull(a.onChapterEnd(hasNext = true, chapterEmpty = true))
        assertNull(a.onChapterEnd(hasNext = true, chapterEmpty = true))
        assertEquals(1, a.emptyHops)
        a.chapterShown()
        // The next chapter is empty as well: a second hop in a row stops.
        assertEquals(AutoEndAction.STOP, a.onChapterEnd(hasNext = true, chapterEmpty = true))
        assertEquals(0, a.emptyHops)
    }

    @Test fun chapterEndStopsWithoutNextOrAdvance() {
        val a = autoState()
        assertEquals(AutoEndAction.STOP, a.onChapterEnd(hasNext = false, chapterEmpty = false))
        a.changeAdvance(false)
        assertEquals(AutoEndAction.STOP, a.onChapterEnd(hasNext = true, chapterEmpty = false))
    }

    @Test fun tailCardsDecideWhetherTheStripWaitsStopsOrScrolls() {
        val k = com.abhinavxt.novelforge.data.manga.StripCardKind.values().associateBy { it.name }
        fun act(kind: String?, advance: Boolean = true, ends: Boolean = true) = autoCardAction(kind?.let { k.getValue(it) }, advance, ends)
        // A loading or not yet appended tail waits; a failed one stops; the end card is left to the end handler.
        assertEquals(AutoCardAction.WAIT, act("TAIL_LOADING"))
        assertEquals(AutoCardAction.WAIT, act("TAIL_NEXT"))
        assertEquals(AutoCardAction.STOP_TAIL_FAILED, act("TAIL_FAILED"))
        assertEquals(AutoCardAction.NONE, act("TAIL_END"))
        assertEquals(AutoCardAction.NONE, act("PREVIOUS"))
        assertEquals(AutoCardAction.NONE, act(null))
        // Only once the card has fully come into view; before that the drift carries on.
        assertEquals(AutoCardAction.NONE, act("TAIL_LOADING", ends = false))
        assertEquals(AutoCardAction.NONE, act("TAIL_FAILED", ends = false))
    }

    @Test fun dividerStopsOnlyWhenContinuingIntoTheNextChapterIsOff() {
        val divider = com.abhinavxt.novelforge.data.manga.StripCardKind.DIVIDER
        assertEquals(AutoCardAction.NONE, autoCardAction(divider, advance = true, cardEndsInViewport = true))
        assertEquals(AutoCardAction.STOP_CHAPTER_END, autoCardAction(divider, advance = false, cardEndsInViewport = true))
        assertEquals(AutoCardAction.NONE, autoCardAction(divider, advance = false, cardEndsInViewport = false))
    }

    @Test fun waitingOnATailCardFreezesTheTickAndAStoppedStepEndsIt() {
        // WAIT from the card action is the step the drift sees; a WAIT tick scrolls nothing and keeps no carry.
        val wait = webtoonTick(0.5f, 16_000_000L, 5, 2000, WebtoonAutoStep.WAIT, canScrollForward = false)
        assertEquals(AutoDecision.WAIT, wait.decision)
        assertEquals(0, wait.scrollPx)
        // Cannot scroll further with nothing to wait for (the end card): END.
        assertEquals(AutoDecision.END, webtoonTick(0f, 16_000_000L, 5, 2000, WebtoonAutoStep.SCROLL, canScrollForward = false).decision)
    }

    /** Drifts a divider up the screen with [step] px per frame and returns (frames, final bottom - viewport end). */
    private fun driftToDivider(step: Int, startBottom: Int, viewportEnd: Int): Pair<Int, Int> {
        var bottom = startBottom
        var frames = 0
        while (frames < 10_000) {
            frames++
            val b = dividerBrake(bottom, viewportEnd, step)
            assertTrue("never scrolls past the divider", bottom - b.scrollPx >= viewportEnd)
            bottom -= b.scrollPx
            if (b.stop) return frames to bottom - viewportEnd
        }
        throw AssertionError("did not stop")
    }

    @Test fun dividerBrakeStopsExactlyAtTheEdgeForRealisticSteps() {
        for (step in listOf(1, 4, 13, 37)) {
            for (start in listOf(2203, 2200, 2201, 3001)) {
                val (_, over) = driftToDivider(step, start, 2200)
                assertEquals("step $step start $start", 0, over)
            }
        }
    }

    @Test fun dividerBrakeIsUnaffectedByAPageGapBakedIntoThePageAbove() {
        // The gap is padding inside the last page item above the divider, so it only moves the divider's offset.
        for (gap in listOf(0, 4, 16, 32)) {
            val (_, over) = driftToDivider(13, 2200 + gap + 500, 2200)
            assertEquals("gap $gap", 0, over)
        }
        assertEquals(webtoonSidePx(1000, 20), 200)
        assertEquals(webtoonSidePx(1000, 0), 0)
    }

    @Test fun dividerBrakeStopsAtOnceWhenTheDividerIsAlreadyPast() {
        assertEquals(DividerBrake(0, true), dividerBrake(2199, 2200, 13))
        assertEquals(DividerBrake(0, true), dividerBrake(2200, 2200, 13))
        assertEquals(DividerBrake(13, false), dividerBrake(2300, 2200, 13))
    }
}

class WebtoonTargetTest {
    private val first = intArrayOf(1, 3, 5)
    private val heights = listOf(listOf(100f, 100f), listOf(100f, 100f), listOf(100f))

    @org.junit.Test fun aPageIndexPastTheStripIsClampedNotThrown() {
        // 3 pages, index 3 (the stale-position crash shape: index == size).
        val t = safeWebtoonTarget(first, heights, 3, 0.5f)
        org.junit.Assert.assertEquals(5, t.first)
        org.junit.Assert.assertEquals(0, t.second)
        org.junit.Assert.assertEquals(1 to 0, safeWebtoonTarget(first, heights, -4, 0.5f))
    }

    @org.junit.Test fun anEmptyStripOpensAtTheTop() {
        org.junit.Assert.assertEquals(0 to 0, safeWebtoonTarget(IntArray(0), emptyList(), 40, 0.3f))
    }

    @org.junit.Test fun aPageInRangeKeepsItsOffset() {
        org.junit.Assert.assertEquals(safeWebtoonTarget(first, heights, 1, 0.5f), webtoonScrollTarget(3, heights[1], 0.5f))
    }
}
