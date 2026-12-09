package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelDetectorTest {
    private val W = 200
    private val H = 300

    /** White page; each rect (x0,y0,x1,y1) filled with mid-gray content with some texture. */
    private fun page(vararg rects: IntArray): IntArray {
        val g = IntArray(W * H) { 255 }
        for (r in rects) for (y in r[1] until r[3]) for (x in r[0] until r[2]) g[y * W + x] = if ((x + y) % 3 == 0) 40 else 120
        return g
    }

    private fun grid2x2() = page(
        intArrayOf(10, 10, 95, 145), intArrayOf(105, 10, 190, 145),
        intArrayOf(10, 155, 95, 290), intArrayOf(105, 155, 190, 290)
    )

    @Test fun twoByTwoLtrOrder() {
        val p = detectPanels(grid2x2(), W, H, rtl = false)
        assertEquals(4, p.size)
        assertTrue(p[0].left < 0.2f && p[0].top < 0.2f)
        assertTrue(p[1].left > 0.4f && p[1].top < 0.2f)
        assertTrue(p[2].left < 0.2f && p[2].top > 0.4f)
        assertTrue(p[3].left > 0.4f && p[3].top > 0.4f)
    }

    @Test fun twoByTwoRtlOrder() {
        val p = detectPanels(grid2x2(), W, H, rtl = true)
        assertEquals(4, p.size)
        assertTrue(p[0].left > 0.4f && p[0].top < 0.2f)
        assertTrue(p[1].left < 0.2f && p[1].top < 0.2f)
        assertTrue(p[2].left > 0.4f && p[2].top > 0.4f)
        assertTrue(p[3].left < 0.2f && p[3].top > 0.4f)
    }

    @Test fun tallLeftPanelThenStackedRight() {
        val g = page(intArrayOf(10, 10, 95, 290), intArrayOf(105, 10, 190, 145), intArrayOf(105, 155, 190, 290))
        val p = detectPanels(g, W, H, rtl = false)
        assertEquals(3, p.size)
        assertTrue(p[0].left < 0.2f && p[0].height > 0.9f)
        assertTrue(p[1].left > 0.4f && p[1].top < 0.2f)
        assertTrue(p[2].top > 0.4f)
        val r = detectPanels(g, W, H, rtl = true)
        assertTrue(r[0].left > 0.4f && r[0].top < 0.2f)
        assertTrue(r[2].left < 0.2f)
    }

    @Test fun singlePanelFallsBack() {
        assertTrue(detectPanels(page(intArrayOf(10, 10, 190, 290)), W, H, false).isEmpty())
    }

    @Test fun fullBleedPageFallsBack() {
        assertTrue(detectPanels(IntArray(W * H) { 100 }, W, H, false).isEmpty())
    }

    @Test fun noisyGutterStillSplits() {
        val g = grid2x2()
        // 2 % of the pixels on gutter lines are dark specks.
        for (y in 0 until H) if (y % 50 == 0) g[y * W + 100] = 0
        for (x in 0 until W step 60) g[148 * W + x] = 0
        assertEquals(4, detectPanels(g, W, H, false).size)
    }

    @Test fun contentCrossingGutterDoesNotSplit() {
        // A balloon bridging the vertical gutter across most of the height: no column split in that row band.
        val g = grid2x2()
        for (y in 20 until 140) for (x in 95 until 105) g[y * W + x] = 60
        val p = detectPanels(g, W, H, false)
        assertEquals(3, p.size)
    }

    @Test fun tooManyPanelsFallBack() {
        val rects = ArrayList<IntArray>()
        for (r in 0 until 5) for (c in 0 until 3) rects.add(intArrayOf(5 + c * 65, 5 + r * 58, 60 + c * 65, 55 + r * 58))
        assertTrue(detectPanels(page(*rects.toTypedArray()), W, H, false).isEmpty())
    }

    @Test fun darkBackgroundGutters() {
        val g = IntArray(W * H) { 0 }
        for (r in listOf(intArrayOf(10, 10, 190, 140), intArrayOf(10, 160, 190, 290)))
            for (y in r[1] until r[3]) for (x in r[0] until r[2]) g[y * W + x] = if ((x + y) % 2 == 0) 200 else 120
        assertEquals(2, detectPanels(g, W, H, false).size)
    }

    @Test fun panelsInRegionClipsAndRenormalises() {
        val panels = listOf(PanelRect(0f, 0f, 0.5f, 1f), PanelRect(0.5f, 0f, 1f, 1f))
        // Right half of a 1000 wide page: only the second panel remains, so fewer than 2 -> empty.
        assertTrue(panelsInRegion(panels, 1000, 1000, PageRegion(500, 0, 1000, 1000)).isEmpty())
        val full = panelsInRegion(panels, 1000, 1000, PageRegion(0, 0, 1000, 1000))
        assertEquals(2, full.size)
        // Cropped 100 px off the left: the first panel starts at 0 and spans 400/900.
        val cropped = panelsInRegion(panels, 1000, 1000, PageRegion(100, 0, 1000, 1000))
        assertEquals(0f, cropped[0].left, 0.001f)
        assertEquals(400f / 900f, cropped[0].right, 0.001f)
    }

    @Test fun nextPanelIndexFallsThroughAtEnds() {
        assertEquals(0, nextPanelIndex(-1, 3, true))
        assertEquals(2, nextPanelIndex(1, 3, true))
        assertEquals(null, nextPanelIndex(2, 3, true))
        assertEquals(null, nextPanelIndex(0, 3, false))
        assertEquals(1, nextPanelIndex(2, 3, false))
    }
}
