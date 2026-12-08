package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaCropTest {
    private val w = 200
    private val h = 300

    /** Page of [bg] with a mid-grey-ish content box [l,t,r,b) of alternating dark pixels. */
    private fun page(bg: Int, l: Int, t: Int, r: Int, b: Int, edge: Int = bg): IntArray {
        val a = IntArray(w * h) { bg }
        for (y in t until b) for (x in l until r) a[y * w + x] = if ((x + y) % 2 == 0) 90 else 160
        if (edge != bg) for (y in 0 until h) { a[y * w] = edge; a[y * w + w - 1] = edge }
        return a
    }

    @Test fun whiteBordersAreCropped() {
        val r = detectContentBounds(page(255, 20, 30, 180, 270), w, h)
        assertNotNull(r)
        // 1% margin added back: x margin 2, y margin 3
        assertArrayEquals(intArrayOf(18, 27, 182, 273), r)
    }

    @Test fun blackBordersAreCropped() {
        val a = IntArray(w * h) { 0 }
        for (y in 40 until 260) for (x in 10 until 190) a[y * w + x] = if ((x + y) % 2 == 0) 120 else 200
        val r = detectContentBounds(a, w, h)
        assertNotNull(r)
        assertTrue(r!![0] in 6..10 && r[1] in 34..40 && r[2] in 190..194 && r[3] in 260..266)
    }

    @Test fun noBorderMeansNoCrop() {
        assertNull(detectContentBounds(page(255, 0, 0, w, h), w, h))
    }

    @Test fun midGreyEdgeIsNotCropped() {
        assertNull(detectContentBounds(page(128, 20, 30, 180, 270), w, h))
    }

    @Test fun noisyEdgeWithinToleranceStillCrops() {
        val a = page(255, 20, 30, 180, 270)
        // JPEG-like noise inside the margins, within tolerance 12
        for (i in a.indices) if (a[i] == 255 && i % 7 == 0) a[i] = 248
        assertNotNull(detectContentBounds(a, w, h))
    }

    @Test fun fewStrayPixelsInMarginAreTolerated() {
        val a = page(255, 20, 30, 180, 270)
        // 1 dark pixel per column in the left margin column 5: 1/300 < 0.5%
        a[100 * w + 5] = 0
        val r = detectContentBounds(a, w, h)
        assertNotNull(r)
        assertTrue(r!![0] <= 20)
    }

    @Test fun contentTouchingOnlyOneSideCropsTheOther() {
        val r = detectContentBounds(page(255, 0, 30, 180, 270), w, h)
        assertNotNull(r)
        assertTrue(r!![0] == 0 && r[2] in 180..184)
    }

    @Test fun blankPageIsNotCroppedToNothing() {
        assertNull(detectContentBounds(IntArray(w * h) { 255 }, w, h))
        assertNull(detectContentBounds(IntArray(w * h) { 0 }, w, h))
    }

    @Test fun nearlyBlankPageIsNotCropped() {
        // content box is 10% of width and height: keeps < 40%
        assertNull(detectContentBounds(page(255, 90, 140, 110, 170), w, h))
    }

    @Test fun horizontalOnlyKeepsVerticalBands() {
        val r = detectContentBounds(page(255, 20, 30, 180, 270), w, h, horizontalOnly = true)
        assertNotNull(r)
        assertTrue(r!![1] == 0 && r[3] == h)
        assertTrue(r[0] > 0)
    }

    @Test fun tinyInputIsRejected() {
        assertNull(detectContentBounds(IntArray(16) { 255 }, 4, 4))
    }
}
