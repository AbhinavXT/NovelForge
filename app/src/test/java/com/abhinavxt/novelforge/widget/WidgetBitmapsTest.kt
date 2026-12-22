package com.abhinavxt.novelforge.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetBitmapsTest {
    @Test fun sampleSizeKeepsLongSideAtLeastMax() {
        assertEquals(1, WidgetBitmaps.sampleSize(200, 300))
        assertEquals(1, WidgetBitmaps.sampleSize(500, 599))
        assertEquals(2, WidgetBitmaps.sampleSize(500, 600))
        assertEquals(8, WidgetBitmaps.sampleSize(2000, 3000))
        assertEquals(1, WidgetBitmaps.sampleSize(0, 0))
    }

    @Test fun scaledSizeBoundsLongSideAndKeepsRatio() {
        assertEquals(200 to 300, WidgetBitmaps.scaledSize(200, 300))
        assertEquals(200 to 300, WidgetBitmaps.scaledSize(400, 600))
        assertEquals(300 to 200, WidgetBitmaps.scaledSize(750, 500))
        assertEquals(1 to 300, WidgetBitmaps.scaledSize(1, 5000))
    }

    @Test fun severalHugeCoversStayUnderRemoteViewsLimit() {
        // 3 size variants x several books, each from a 4000x6000 source.
        val perCover = WidgetBitmaps.estimatedBytes(4000, 6000)
        assertEquals(200L * 300 * 4, perCover)
        assertTrue(perCover * 3 * 5 < 15_552_000L)
    }
}
