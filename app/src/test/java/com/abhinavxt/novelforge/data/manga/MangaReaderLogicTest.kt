package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.database.MangaPageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaReaderLogicTest {

    private fun page(chapterId: String, index: Int, w: Int = 800, h: Int = 1200) =
        MangaPageEntity(chapterId, index, "n", "%04d.jpg".format(index + 1), w, h)

    private val refs = buildPageRefs(
        listOf(page("c2", 1), page("c1", 0), page("c2", 0), page("c1", 1), page("c1", 2), page("ghost", 0)),
        mapOf("c1" to 1, "c2" to 2)
    )

    // ── mode resolution ──

    @Test fun bookModeWins() =
        assertEquals(MangaReaderMode.PAGED_RTL, MangaReaderMode.resolve("PAGED_RTL", "PAGED_LTR"))

    @Test fun globalDefaultWhenBookHasNone() =
        assertEquals(MangaReaderMode.PAGED_LTR, MangaReaderMode.resolve(null, "PAGED_LTR"))

    @Test fun webtoonWhenNothingSet() = assertEquals(MangaReaderMode.WEBTOON, MangaReaderMode.resolve(null, null))

    @Test fun unknownNamesAreIgnored() =
        assertEquals(MangaReaderMode.PAGED_LTR, MangaReaderMode.resolve("bogus", "PAGED_LTR"))

    // ── flat page list and index mapping ──

    @Test fun refsAreOrderedAndGhostPagesDropped() {
        assertEquals(listOf(1 to 0, 1 to 1, 1 to 2, 2 to 0, 2 to 1), refs.map { it.chapterNumber to it.pageIndex })
    }

    @Test fun flatIndexExactAndClamped() {
        assertEquals(0, flatIndexOf(refs, 1, 0))
        assertEquals(3, flatIndexOf(refs, 2, 0))
        assertEquals(4, flatIndexOf(refs, 2, 1))
        assertEquals(2, flatIndexOf(refs, 1, 99)) // past the end clamps to the chapter's last page
        assertEquals(0, flatIndexOf(refs, 7, 0)) // unknown chapter
        assertEquals(-1, flatIndexOf(emptyList(), 1, 0))
    }

    // ── start position ──

    @Test fun lastPageTargetOpensTheChaptersFinalPage() {
        val last = refs.indexOfLast { it.chapterNumber == 2 }
        assertEquals(MangaStart(last, 0f), resolveStart(refs, 2, TARGET_LAST_PAGE, 2, 0, 0.5f))
        assertEquals(MangaStart(2, 0f), resolveStart(refs, 1, TARGET_LAST_PAGE, null, 0, 0f))
    }

    @Test fun targetPageBeatsSavedPosition() {
        assertEquals(MangaStart(1, 0f), resolveStart(refs, 1, 1, 1, 2, 0.5f))
    }

    @Test fun savedPositionUsedForSameChapter() {
        assertEquals(MangaStart(4, 0.25f), resolveStart(refs, 2, -1, 2, 1, 0.25f))
    }

    @Test fun savedPositionIgnoredForOtherChapter() {
        assertEquals(MangaStart(3, 0f), resolveStart(refs, 2, -1, 1, 2, 0.4f))
    }

    @Test fun savedOffsetIsClamped() {
        assertEquals(1f, resolveStart(refs, 1, -1, 1, 0, 7f).offset, 0f)
    }

    // ── slicing ──

    @Test fun normalPageIsOneSlice() {
        assertEquals(listOf(SliceRange(0, 1200)), computeSlices(800, 1200, 1080, 2400))
    }

    @Test fun exactlyThreeTimesWidthIsNotSliced() {
        assertEquals(1, computeSlices(800, 2400, 1080, 2400).size)
    }

    @Test fun tallStripIsSlicedContiguously() {
        val slices = computeSlices(800, 20_000, 1080, 2400)
        assertTrue(slices.size > 1)
        assertEquals(0, slices.first().top)
        assertEquals(20_000, slices.last().bottom)
        slices.zipWithNext { a, b -> assertEquals(a.bottom, b.top) }
        // ~1.5 screens: 1.5 * 2400 * 800 / 1080 = 2666 source px per slice.
        slices.forEach { assertTrue(it.height in 2000..3200) }
    }

    @Test fun degenerateInputGivesOneSlice() {
        assertEquals(1, computeSlices(0, 5000, 1080, 2400).size)
        assertEquals(1, computeSlices(800, 5000, 0, 0).size)
    }

    // ── offset maths ──

    @Test fun offsetRoundTripsThroughSlices() {
        val heights = listOf(1000f, 1000f, 500f)
        val (slice, px) = sliceForOffset(heights, 0.6f) // 1500px down: slice 1, 500px in
        assertEquals(1, slice)
        assertEquals(500, px)
        assertEquals(0.6f, offsetForSlice(heights, slice, px), 0.001f)
    }

    @Test fun offsetZeroAndOneStayInRange() {
        val heights = listOf(1000f, 1000f)
        assertEquals(0 to 0, sliceForOffset(heights, 0f))
        val (slice, px) = sliceForOffset(heights, 1f)
        assertEquals(1, slice)
        assertTrue(px < 1000)
        assertEquals(0 to 0, sliceForOffset(emptyList(), 0.5f))
        assertEquals(0f, offsetForSlice(emptyList(), 0, 0), 0f)
    }

    @Test fun restoreIsWithinOneScreenForSinglePage() {
        val heights = listOf(3200f)
        val saved = offsetForSlice(heights, 0, 1234)
        val (_, px) = sliceForOffset(heights, saved)
        assertTrue(kotlin.math.abs(px - 1234) <= 1)
    }

    // ── tap zones ──

    @Test fun pagedLtrTaps() {
        val m = MangaReaderMode.PAGED_LTR
        val l = MangaTapLayout.THIRDS
        assertEquals(MangaTap.PREVIOUS, mangaTapAction(0.1f, 0.5f, m, l))
        assertEquals(MangaTap.MENU, mangaTapAction(0.5f, 0.5f, m, l))
        assertEquals(MangaTap.NEXT, mangaTapAction(0.9f, 0.5f, m, l))
    }

    @Test fun pagedRtlTapsAreReversed() {
        val m = MangaReaderMode.PAGED_RTL
        val l = MangaTapLayout.THIRDS
        assertEquals(MangaTap.NEXT, mangaTapAction(0.1f, 0.5f, m, l))
        assertEquals(MangaTap.PREVIOUS, mangaTapAction(0.9f, 0.5f, m, l))
    }

    @Test fun webtoonUsesTopAndBottomThirds() {
        val m = MangaReaderMode.WEBTOON
        val l = MangaTapLayout.THIRDS
        assertEquals(MangaTap.PREVIOUS, mangaTapAction(0.5f, 0.1f, m, l))
        assertEquals(MangaTap.MENU, mangaTapAction(0.1f, 0.5f, m, l))
        assertEquals(MangaTap.NEXT, mangaTapAction(0.5f, 0.9f, m, l))
    }

    @Test fun disabledLayoutOnlyTogglesMenu() {
        assertEquals(MangaTap.MENU, mangaTapAction(0.9f, 0.9f, MangaReaderMode.PAGED_LTR, MangaTapLayout.OFF))
    }

    @Test fun pageFileIsRelativeToBookDirWithoutExtraChapterSegment() {
        val f = mangaPageFile(java.io.File("/data/files"), "local_ab", "3/0001.jpg")
        assertEquals("/data/files/manga/local_ab/3/0001.jpg", f.path)
    }

    // ── decode caps ──

    @Test fun hugePngIsSampledDown() {
        // 4000x6000 on a 1080x2400 screen: 24M px > 3 screens (7.8M), so at least 2.
        val s = decodeSampleSize(4000, 6000, 2160, 1080, 2400)
        assertEquals(2, s)
        assertTrue((4000L / s) * (6000L / s) <= 3L * 1080 * 2400)
    }

    @Test fun stripSliceRespectsSideCap() {
        // A whole 1080x20000 strip decoded at once must have sides <= 4096.
        val s = decodeSampleSize(1080, 20_000, 1080, 1080, 2400)
        assertEquals(8, s)
        assertTrue(20_000 / s <= MAX_DECODE_SIDE)
    }

    @Test fun smallPageIsUnchanged() = assertEquals(1, decodeSampleSize(800, 1200, 800, 1080, 2400))

    @Test fun slicesStayWithinDecodedHeightCap() {
        for (w in listOf(800, 1080, 3000)) {
            val sample = widthSampleSize(w, 1080)
            for (sl in computeSlices(w, 60_000, 1080, 2400)) assertTrue(sl.height / sample <= MAX_DECODE_SIDE)
        }
        // Tall tablet screen: 1.5 screens would be 5400 source px; the 4096 cap wins.
        for (sl in computeSlices(1000, 40_000, 1000, 3600)) assertTrue(sl.height <= MAX_DECODE_SIDE)
    }

    // ── webtoon position mapping ──

    @Test fun scrollTargetMapsFractionToSlice() {
        assertEquals(12 to 100, webtoonScrollTarget(10, listOf(1000f, 1000f, 1000f), 2100f / 3000f))
        assertEquals(0 to 0, webtoonScrollTarget(-1, listOf(1000f), 0.5f))
    }

    @Test fun scrollTargetKeepsPositionAcrossWidthChange() {
        val offset = 0.5f
        val portrait = webtoonScrollTarget(4, listOf(900f, 900f), offset)
        val landscape = webtoonScrollTarget(4, listOf(2000f, 2000f, 2000f), offset)
        assertEquals(5 to 0, portrait)
        assertEquals(5 to 1000, landscape)
        val back = offsetForSlice(listOf(2000f, 2000f, 2000f), landscape.first - 4, landscape.second)
        assertEquals(offset, back, 0.001f)
    }

    // ── Read / Continue ──

    @Test fun readButtonUsesSavedChapterElseFirst() {
        val ids = listOf("c1", "c2", "c3")
        assertEquals("c2", readButtonChapterId(ids, "c2"))
        assertEquals("c1", readButtonChapterId(ids, null))
        assertEquals("c1", readButtonChapterId(ids, "gone"))
        assertEquals(null, readButtonChapterId(emptyList(), "c2"))
    }

    @Test fun savedChapterRouteResumesPageAndOffset() {
        val s = resolveStart(refs, 2, -1, 2, 1, 0.4f)
        assertEquals(MangaStart(flatIndexOf(refs, 2, 1), 0.4f), s)
    }

    @Test fun otherChapterRouteStartsAtPageZero() {
        assertEquals(MangaStart(flatIndexOf(refs, 1, 0), 0f), resolveStart(refs, 1, -1, 2, 1, 0.4f))
    }

    @Test fun openingPositionIsNotMovement() {
        assertTrue(isOpeningPosition(3, 0.4f, 3, 0.405f))
        assertTrue(!isOpeningPosition(3, 0.4f, 4, 0.4f))
        assertTrue(!isOpeningPosition(3, 0.4f, 3, 0.7f))
    }

    // ── spreads ──

    private fun refsOf(vararg wide: Boolean, chapter: (Int) -> Int = { 1 }) = wide.mapIndexed { i, w ->
        MangaPageRef("c${chapter(i)}", chapter(i), i, "$i.jpg", if (w) 1600 else 800, 1200)
    }

    private fun shape(s: List<Spread>) = s.map { it.first to it.count }

    @Test fun spreadsPairWithCoverAlone() =
        assertEquals(listOf(0 to 1, 1 to 2, 3 to 2), shape(buildSpreads(refsOf(false, false, false, false, false), true, false)))

    @Test fun spreadsPairWithoutCover() =
        assertEquals(listOf(0 to 2, 2 to 2, 4 to 1), shape(buildSpreads(refsOf(false, false, false, false, false), false, false)))

    @Test fun shiftFlipsPairing() {
        val p = refsOf(false, false, false, false, false)
        assertEquals(listOf(0 to 1, 1 to 1, 2 to 2, 4 to 1), shape(buildSpreads(p, true, true)))
        assertEquals(listOf(0 to 1, 1 to 2, 3 to 2), shape(buildSpreads(p, false, true)))
    }

    @Test fun widePagesStandAlone() =
        assertEquals(listOf(0 to 1, 1 to 1, 2 to 2), shape(buildSpreads(refsOf(false, true, false, false), true, false)))

    @Test fun widePageBreaksAPair() =
        assertEquals(listOf(0 to 2, 2 to 1, 3 to 2), shape(buildSpreads(refsOf(false, false, true, false, false), false, false)))

    @Test fun oddCountLeavesLastAlone() =
        assertEquals(listOf(0 to 2, 2 to 1), shape(buildSpreads(refsOf(false, false, false), false, false)))

    @Test fun pairsNeverCrossChapters() =
        assertEquals(
            listOf(0 to 2, 2 to 1, 3 to 1),
            shape(buildSpreads(refsOf(false, false, false, false, chapter = { if (it < 3) 1 else 2 }), false, false))
        )

    @Test fun emptyBookHasNoSpreads() = assertTrue(buildSpreads(emptyList(), true, false).isEmpty())

    @Test fun pageToSpreadAndBack() {
        val s = buildSpreads(refsOf(false, false, false, false, false), true, false) // [0] [1,2] [3,4]
        assertEquals(0, spreadIndexOf(s, 0))
        assertEquals(1, spreadIndexOf(s, 1))
        assertEquals(1, spreadIndexOf(s, 2))
        assertEquals(2, spreadIndexOf(s, 4))
        assertEquals(2, spreadIndexOf(s, 99))
        assertEquals(1, spreadFirstPage(s, 1))
        assertEquals(3, spreadFirstPage(s, 2))
        assertEquals(0, spreadFirstPage(emptyList(), 0))
    }

    // ── mode switching ──

    @Test fun switchToSpreadLandsOnFirstPageOfSpread() {
        val s = buildSpreads(refsOf(false, false, false, false, false), true, false)
        assertEquals(3 to 0f, positionForMode(4, 0.5f, MangaReaderMode.WEBTOON, MangaReaderMode.SPREAD, s))
    }

    @Test fun switchBetweenPagedModesKeepsPage() =
        assertEquals(7 to 0f, positionForMode(7, 0f, MangaReaderMode.PAGED_RTL, MangaReaderMode.PAGED_LTR, emptyList()))

    @Test fun switchToWebtoonStartsPageAtTop() =
        assertEquals(7 to 0f, positionForMode(7, 0f, MangaReaderMode.SPREAD, MangaReaderMode.WEBTOON, emptyList()))

    @Test fun webtoonToWebtoonKeepsOffset() =
        assertEquals(7 to 0.4f, positionForMode(7, 0.4f, MangaReaderMode.WEBTOON, MangaReaderMode.WEBTOON, emptyList()))

    @Test fun spreadFallsBackToPagedWhenNarrow() {
        assertEquals(MangaReaderMode.PAGED_RTL, effectiveMangaMode(MangaReaderMode.SPREAD, 400f, 800f, true))
        assertEquals(MangaReaderMode.PAGED_LTR, effectiveMangaMode(MangaReaderMode.SPREAD, 400f, 800f, false))
        assertEquals(MangaReaderMode.SPREAD, effectiveMangaMode(MangaReaderMode.SPREAD, 800f, 400f, false))
        assertEquals(MangaReaderMode.SPREAD, effectiveMangaMode(MangaReaderMode.SPREAD, 700f, 900f, false))
        assertEquals(MangaReaderMode.WEBTOON, effectiveMangaMode(MangaReaderMode.WEBTOON, 400f, 800f, false))
    }

    // ── zoom math ──

    @Test fun doubleTapTogglesBetween1xAnd2x() {
        assertEquals(2f, doubleTapScale(1f), 0f)
        assertEquals(1f, doubleTapScale(2f), 0f)
    }

    @Test fun panIsClampedToContent() {
        assertEquals(200f, clampPan(500f, 2f, 400f, 400f), 0.001f)
        assertEquals(-200f, clampPan(-500f, 2f, 400f, 400f), 0.001f)
        assertEquals(0f, clampPan(50f, 1f, 400f, 400f), 0.001f)
        // Content narrower than the box: it may only move once it outgrows the box.
        assertEquals(0f, clampPan(50f, 1.5f, 400f, 200f), 0.001f)
    }

    @Test fun zoomKeepsFocalPointFixed() {
        assertEquals(-100f, zoomTranslation(0f, 1f, 2f, 100f), 0.001f)
        assertEquals(0f, zoomTranslation(0f, 1f, 2f, 0f), 0.001f)
    }

    @Test fun fitSizeKeepsAspect() {
        assertEquals(400f to 800f, fitSize(400f, 1000f, 0.5f))
        assertEquals(500f to 1000f, fitSize(1000f, 1000f, 0.5f))
    }

    // ── per-book spread direction ──

    @Test fun parseAcceptsEveryModeIncludingLegacySpread() {
        for (m in MangaReaderMode.entries) assertEquals(m, MangaReaderMode.parse(m.name))
        assertEquals(MangaReaderMode.SPREAD, MangaReaderMode.parse("SPREAD"))
        assertEquals(MangaReaderMode.SPREAD_RTL, MangaReaderMode.parse("SPREAD_RTL"))
        assertEquals(MangaReaderMode.SPREAD_LTR, MangaReaderMode.parse("SPREAD_LTR"))
        assertEquals(null, MangaReaderMode.parse("spread_rtl"))
    }

    @Test fun isSpreadCoversAllSpreadVariantsOnly() {
        assertEquals(
            setOf(MangaReaderMode.SPREAD, MangaReaderMode.SPREAD_RTL, MangaReaderMode.SPREAD_LTR),
            MangaReaderMode.entries.filter { it.isSpread }.toSet()
        )
    }

    @Test fun spreadDirectionResolution() {
        assertEquals(true, spreadRtlFor(MangaReaderMode.SPREAD_RTL, false))
        assertEquals(false, spreadRtlFor(MangaReaderMode.SPREAD_LTR, true))
        assertEquals(true, spreadRtlFor(MangaReaderMode.SPREAD, true))
        assertEquals(false, spreadRtlFor(MangaReaderMode.SPREAD, false))
        assertEquals(false, spreadRtlFor(MangaReaderMode.SPREAD, null))
    }

    @Test fun switchingToSpreadKeepsThePagedDirection() {
        assertEquals(MangaReaderMode.SPREAD_RTL, pickSpreadMode(MangaReaderMode.SPREAD, MangaReaderMode.PAGED_RTL, false))
        assertEquals(MangaReaderMode.SPREAD_LTR, pickSpreadMode(MangaReaderMode.SPREAD, MangaReaderMode.PAGED_LTR, true))
        assertEquals(MangaReaderMode.SPREAD_RTL, pickSpreadMode(MangaReaderMode.SPREAD, MangaReaderMode.WEBTOON, true))
        assertEquals(MangaReaderMode.SPREAD_LTR, pickSpreadMode(MangaReaderMode.SPREAD, MangaReaderMode.WEBTOON, null))
        assertEquals(MangaReaderMode.SPREAD_LTR, pickSpreadMode(MangaReaderMode.SPREAD_LTR, MangaReaderMode.PAGED_RTL, true))
        assertEquals(MangaReaderMode.PAGED_RTL, pickSpreadMode(MangaReaderMode.PAGED_RTL, MangaReaderMode.SPREAD_LTR, false))
    }

    @Test fun booksKeepTheirOwnSpreadDirection() {
        val global: Boolean? = null
        val bookA = pickSpreadMode(MangaReaderMode.SPREAD, MangaReaderMode.PAGED_RTL, global)
        val bookB = pickSpreadMode(MangaReaderMode.SPREAD, MangaReaderMode.PAGED_LTR, global)
        assertEquals(true, spreadRtlFor(bookA, global))
        assertEquals(false, spreadRtlFor(bookB, global))
    }

    @Test fun spreadRtlModeReversesSideTaps() {
        assertEquals(MangaTap.NEXT, mangaTapAction(0.1f, 0.5f, MangaReaderMode.SPREAD_RTL, MangaTapLayout.THIRDS))
        assertEquals(MangaTap.NEXT, mangaTapAction(0.9f, 0.5f, MangaReaderMode.SPREAD_LTR, MangaTapLayout.THIRDS))
    }

    @Test fun narrowScreenFallbackUsesSpreadDirection() {
        assertEquals(MangaReaderMode.PAGED_RTL, effectiveMangaMode(MangaReaderMode.SPREAD_RTL, 400f, 800f, true))
        assertEquals(MangaReaderMode.PAGED_LTR, effectiveMangaMode(MangaReaderMode.SPREAD_LTR, 400f, 800f, false))
        assertEquals(MangaReaderMode.SPREAD_RTL, effectiveMangaMode(MangaReaderMode.SPREAD_RTL, 800f, 400f, true))
    }

    @Test fun spreadProgressIsTheLastPageShown() {
        val s = buildSpreads(refsOf(false, false, false, false, false, false), true, false) // [0] [1,2] [3,4] [5]
        assertEquals(listOf(0, 2, 4, 5), s.indices.map { spreadProgressPage(s, it) })
        assertEquals(0, spreadProgressPage(emptyList(), 0))
    }

    @Test fun finishedBookInSpreadModeResumesOnItsLastSpread() {
        // Even pairing (cover not alone): [0,1] [2,3] [4,5]; reaching the end saves page 5, not 4.
        val s = buildSpreads(refsOf(false, false, false, false, false, false), false, false)
        val saved = spreadProgressPage(s, s.lastIndex)
        assertEquals(5, saved)
        assertEquals(s.lastIndex, spreadIndexOf(s, saved))
    }

    @Test fun rotationRoundTripNeverStepsTheSavedPageBack() {
        val pages = refsOf(false, false, false, false, false, false)
        val spreads = buildSpreads(pages, true, false) // [0] [1,2] [3,4] [5]
        val singles = pages.indices.map { Spread(it, 1) }
        var saved = spreadProgressPage(spreads, 3) // reached 6/6 in landscape
        repeat(3) {
            // portrait shows the saved page itself, reports it unchanged
            assertEquals(saved, spreadProgressPage(singles, spreadIndexOf(singles, saved)))
            // back to landscape: the containing spread reports its last page
            saved = spreadProgressPage(spreads, spreadIndexOf(spreads, saved))
        }
        assertEquals(5, saved)
        // a mid-book pair is stable too
        val mid = spreadProgressPage(spreads, 2)
        assertEquals(mid, spreadProgressPage(spreads, spreadIndexOf(spreads, mid)))
    }

    @Test fun fallbackKeepsTheShownPageWhenSpreadsDoNotFit() {
        val s = listOf(Spread(0, 1), Spread(1, 2), Spread(3, 2))
        assertEquals(4 to 0f, positionForMode(4, 0f, MangaReaderMode.PAGED_LTR, MangaReaderMode.SPREAD_LTR, s, spreadsActive = false))
        assertEquals(3 to 0f, positionForMode(4, 0f, MangaReaderMode.PAGED_LTR, MangaReaderMode.SPREAD_LTR, s, spreadsActive = true))
        assertTrue(spreadFits(800f, 400f))
        assertTrue(spreadFits(500f, 900f).not())
        assertTrue(spreadFits(600f, 900f))
    }

    // ── tap decisions ──

    @Test fun sideTapsActImmediatelyOnlyWhenNotZoomed() {
        assertTrue(tapActsImmediately(MangaTap.NEXT, false))
        assertTrue(tapActsImmediately(MangaTap.PREVIOUS, false))
        assertTrue(!tapActsImmediately(MangaTap.MENU, false))
        assertTrue(!tapActsImmediately(MangaTap.NEXT, true))
        assertTrue(!tapActsImmediately(MangaTap.PREVIOUS, true))
    }

    @Test fun onlyMenuTapActsAfterDoubleTapTimeout() {
        assertTrue(deferredTapActs(MangaTap.MENU))
        assertTrue(!deferredTapActs(MangaTap.NEXT))
        assertTrue(!deferredTapActs(MangaTap.PREVIOUS))
    }

    @Test fun doubleTapZoomsInCentreOnlyAndResetsAnywhereWhenZoomed() {
        assertTrue(doubleTapActs(MangaTap.MENU, false))
        assertTrue(!doubleTapActs(MangaTap.NEXT, false))
        assertTrue(!doubleTapActs(MangaTap.PREVIOUS, false))
        assertTrue(doubleTapActs(MangaTap.NEXT, true))
        assertTrue(doubleTapActs(MangaTap.PREVIOUS, true))
        assertTrue(doubleTapActs(MangaTap.MENU, true))
    }

    @Test fun disabledTapZonesMakeEverywhereTheZoomZone() {
        val a = mangaTapAction(0.05f, 0.5f, MangaReaderMode.PAGED_RTL, MangaTapLayout.OFF)
        assertTrue(doubleTapActs(a, false))
        assertTrue(!tapActsImmediately(a, false))
    }

    @Test fun webtoonZoomLayerLeavesVerticalAndDiagonalDragsToTheList() {
        assertTrue(!webtoonZoomConsumes(1, 0f, 30f))
        assertTrue(!webtoonZoomConsumes(1, 10f, 12f))
        assertTrue(!webtoonZoomConsumes(1, 15f, 10f))
        assertTrue(webtoonZoomConsumes(1, 30f, 5f))
        assertTrue(webtoonZoomConsumes(2, 0f, 30f))
    }

    @Test
    fun failedPagesRetryOnlyWhenConnectivityComesBack() {
        val failed = listOf(PageLoad.Ready("a", 1, 1), PageLoad.Failed("offline", true))
        val allReady = listOf(PageLoad.Ready("a", 1, 1))
        assertTrue(shouldRetryOnReconnect(false, true, failed))
        assertTrue(!shouldRetryOnReconnect(null, true, failed))   // first value is not a reconnect
        assertTrue(!shouldRetryOnReconnect(true, true, failed))   // still online
        assertTrue(!shouldRetryOnReconnect(true, false, failed))  // going offline
        assertTrue(!shouldRetryOnReconnect(false, true, allReady)) // nothing to retry
        assertTrue(!shouldRetryOnReconnect(false, true, listOf(PageLoad.Loading(null), PageLoad.Queued)))
    }
}
