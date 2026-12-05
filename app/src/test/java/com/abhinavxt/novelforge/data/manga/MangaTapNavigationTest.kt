package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MangaTapNavigationTest {
    private val P = MangaTap.PREVIOUS
    private val N = MangaTap.NEXT
    private val M = MangaTap.MENU
    private val ltr = MangaReaderMode.PAGED_LTR
    private val rtl = MangaReaderMode.PAGED_RTL

    private fun tap(x: Float, y: Float, mode: MangaReaderMode, l: MangaTapLayout, i: MangaTapInvert = MangaTapInvert.NONE) =
        mangaTapAction(x, y, mode, l, i)

    @Test fun thirdsLtr() {
        assertEquals(P, tap(0.1f, 0.5f, ltr, MangaTapLayout.THIRDS))
        assertEquals(M, tap(0.5f, 0.1f, ltr, MangaTapLayout.THIRDS))
        assertEquals(N, tap(0.9f, 0.9f, ltr, MangaTapLayout.THIRDS))
    }

    @Test fun lShapedLtr() {
        val l = MangaTapLayout.L_SHAPED
        assertEquals(P, tap(0.5f, 0.1f, ltr, l))   // top band
        assertEquals(P, tap(0.1f, 0.5f, ltr, l))   // left column
        assertEquals(N, tap(0.5f, 0.9f, ltr, l))   // bottom band
        assertEquals(N, tap(0.9f, 0.5f, ltr, l))   // right column
        assertEquals(M, tap(0.5f, 0.5f, ltr, l))
    }

    @Test fun kindleLtr() {
        val l = MangaTapLayout.KINDLE
        assertEquals(M, tap(0.9f, 0.1f, ltr, l))
        assertEquals(P, tap(0.1f, 0.6f, ltr, l))
        assertEquals(N, tap(0.5f, 0.6f, ltr, l))
        assertEquals(N, tap(0.9f, 0.9f, ltr, l))
    }

    @Test fun edgeLtr() {
        val l = MangaTapLayout.EDGE
        assertEquals(P, tap(0.1f, 0.5f, ltr, l))
        assertEquals(N, tap(0.9f, 0.5f, ltr, l))
        assertEquals(M, tap(0.3f, 0.5f, ltr, l))
        assertEquals(M, tap(0.7f, 0.9f, ltr, l))
    }

    @Test fun offIsAlwaysMenu() {
        for (m in MangaReaderMode.entries) for (i in MangaTapInvert.entries)
            assertEquals(M, tap(0.05f, 0.95f, m, MangaTapLayout.OFF, i))
    }

    @Test fun rtlMirrorsEveryLayoutHorizontally() {
        for (l in MangaTapLayout.entries) for (x in listOf(0.05f, 0.25f, 0.5f, 0.75f, 0.95f)) for (y in listOf(0.1f, 0.5f, 0.9f)) {
            assertEquals("$l $x $y", tap(1f - x, y, rtl, l), tap(x, y, ltr, l))
        }
        assertEquals(N, tap(0.1f, 0.5f, rtl, MangaTapLayout.THIRDS))
        assertEquals(P, tap(0.9f, 0.5f, rtl, MangaTapLayout.THIRDS))
    }

    @Test fun invertHorizontalSwapsSides() {
        assertEquals(N, tap(0.1f, 0.5f, ltr, MangaTapLayout.THIRDS, MangaTapInvert.HORIZONTAL))
        assertEquals(P, tap(0.9f, 0.5f, ltr, MangaTapLayout.THIRDS, MangaTapInvert.HORIZONTAL))
        // Invert plus RTL cancels out.
        assertEquals(P, tap(0.1f, 0.5f, rtl, MangaTapLayout.THIRDS, MangaTapInvert.HORIZONTAL))
    }

    @Test fun invertVerticalSwapsTopAndBottomOfLShape() {
        val l = MangaTapLayout.L_SHAPED
        assertEquals(N, tap(0.5f, 0.1f, ltr, l, MangaTapInvert.VERTICAL))
        assertEquals(P, tap(0.5f, 0.9f, ltr, l, MangaTapInvert.VERTICAL))
        // Vertical invert leaves a left/right-only layout alone.
        assertEquals(P, tap(0.1f, 0.5f, ltr, MangaTapLayout.THIRDS, MangaTapInvert.VERTICAL))
    }

    @Test fun invertBothEqualsRotation() {
        for (l in MangaTapLayout.entries) for (x in listOf(0.1f, 0.5f, 0.9f)) for (y in listOf(0.1f, 0.5f, 0.9f)) {
            assertEquals(tap(1f - x, 1f - y, ltr, l), tap(x, y, ltr, l, MangaTapInvert.BOTH))
        }
    }

    @Test fun verticalModesTransposeTheLayout() {
        for (m in listOf(MangaReaderMode.WEBTOON, MangaReaderMode.PAGED_VERTICAL)) {
            assertEquals(P, tap(0.5f, 0.1f, m, MangaTapLayout.THIRDS))
            assertEquals(N, tap(0.5f, 0.9f, m, MangaTapLayout.THIRDS))
            assertEquals(M, tap(0.1f, 0.5f, m, MangaTapLayout.THIRDS))
            assertEquals(P, tap(0.5f, 0.1f, m, MangaTapLayout.EDGE))
            assertEquals(M, tap(0.1f, 0.5f, m, MangaTapLayout.EDGE))
        }
        // Vertical invert flips a webtoon's top and bottom.
        assertEquals(N, tap(0.5f, 0.1f, MangaReaderMode.WEBTOON, MangaTapLayout.THIRDS, MangaTapInvert.VERTICAL))
    }

    @Test fun spreadRtlFollowsRtl() {
        assertEquals(N, tap(0.1f, 0.5f, MangaReaderMode.SPREAD_RTL, MangaTapLayout.THIRDS))
        assertEquals(N, tap(0.9f, 0.5f, MangaReaderMode.SPREAD_LTR, MangaTapLayout.THIRDS))
    }

    @Test fun volumeKeys() {
        assertEquals(true, volumeKeyForward(down = true, invert = false))
        assertEquals(false, volumeKeyForward(down = false, invert = false))
        assertEquals(false, volumeKeyForward(down = true, invert = true))
        assertEquals(true, volumeKeyForward(down = false, invert = true))
    }

    // ── webtoon auto-detect ──

    private fun page(w: Int, h: Int) = MangaPageRef("c", 1, 0, "0.jpg", w, h)
    private fun tall(n: Int) = List(n) { page(800, 3000) }
    private fun flat(n: Int) = List(n) { page(1000, 1500) }

    @Test fun medianOddAndEven() {
        assertEquals(2f, medianAspect(listOf(page(100, 100), page(100, 200), page(100, 900)))!!, 0.001f)
        assertEquals(2.5f, medianAspect(listOf(page(100, 100), page(100, 200), page(100, 300), page(100, 900)))!!, 0.001f)
        assertNull(medianAspect(emptyList()))
    }

    private fun decide(pages: List<MangaPageRef>, chose: Boolean = false, done: Boolean = false, stored: String? = null, all: Boolean = false) =
        autoDetectMode(chose, done, stored, pages, all)

    @Test fun waitsForThreePagesUnlessChapterIsComplete() {
        assertEquals(AutoDetect.WAIT, decide(tall(2)))
        assertEquals(AutoDetect.WAIT, decide(emptyList(), all = true))
        assertEquals(AutoDetect.WEBTOON, decide(tall(2), all = true))
        assertEquals(AutoDetect.WEBTOON, decide(tall(3)))
    }

    @Test fun medianNotMeanDecides() {
        // One huge strip among normal pages does not tip it; mostly tall pages with one cover do.
        assertEquals(AutoDetect.KEEP, decide(flat(4) + page(500, 20000)))
        assertEquals(AutoDetect.WEBTOON, decide(tall(4) + page(1000, 1000)))
    }

    @Test fun thresholdIsStrict() {
        assertEquals(AutoDetect.KEEP, decide(List(3) { page(1000, 1800) }))
        assertEquals(AutoDetect.WEBTOON, decide(List(3) { page(1000, 1801) }))
    }

    @Test fun userChoiceStoredModeAndPriorRunAllWin() {
        assertEquals(AutoDetect.KEEP, decide(tall(5), chose = true))
        assertEquals(AutoDetect.KEEP, decide(tall(5), stored = "PAGED_LTR"))
        assertEquals(AutoDetect.KEEP, decide(tall(5), done = true))
    }
}
