package com.abhinavxt.novelforge.data.source.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserBinaryTest {
    @Test fun slicesCoverTheBodyInOrderAndStayUnderHalfAMegabyteOfBase64() {
        val len = 10 * 1024 * 1024
        val plan = BrowserBinary.plan(len)
        assertEquals(0, plan.first().first)
        assertEquals(len, plan.sumOf { it.second })
        plan.zipWithNext { a, b -> assertEquals(a.first + a.second, b.first) }
        assertTrue(plan.all { it.second <= BrowserBinary.SLICE_BYTES })
        assertEquals(0, BrowserBinary.SLICE_BYTES % 3) // slices concatenate without padding
        assertTrue((BrowserBinary.SLICE_BYTES + 2) / 3 * 4 <= 512 * 1024)
    }

    @Test fun emptyAndSmallBodies() {
        assertTrue(BrowserBinary.plan(0).isEmpty())
        assertEquals(listOf(0 to 5), BrowserBinary.plan(5))
    }

    @Test fun capIsInclusive() {
        assertTrue(BrowserBinary.withinCap(10, 10))
        assertFalse(BrowserBinary.withinCap(11, 10))
        assertFalse(BrowserBinary.withinCap(-1, 10))
    }

    @Test fun binaryScriptStreamsAndChecksTheCap() {
        val js = WebViewPluginHttp.buildBinaryFetchScript("r1", "https://a/b.jpg", 1000)
        assertTrue(js.contains("getReader()"))
        assertTrue(js.contains("content-length"))
        assertTrue(js.contains(">1000"))
        assertFalse(js.contains("btoa")) // the body is not turned into one big string
        assertTrue(WebViewPluginHttp.buildSliceScript("r1", 0, 100).contains("btoa"))
    }

    @Test fun lateBinaryFetchDropsItsBytesWhenCleanedUpFirst() {
        val js = WebViewPluginHttp.buildBinaryFetchScript("r1", "https://a/b.jpg", 1000)
        assertTrue(js.contains("function park(u){if(w.__nft&&w.__nft[\"r1\"]){delete w.__nft[\"r1\"];return}w.__nfb[\"r1\"]=u;"))
    }

    @Test fun imageReadsLeaveOneViewForPages() {
        fun pick(image: Boolean, exists: Boolean = false, views: Int, imageViews: Int, idleImage: Boolean = false, idle: Boolean = false) =
            ViewPolicy.choose(image, exists, views, 2, imageViews, idleImage, idle)
        // one image view already: a second image origin waits (or takes over the idle image view), even if a slot is free
        assertEquals(ViewChoice.Wait, pick(true, views = 1, imageViews = 1))
        assertEquals(ViewChoice.EvictIdleImage, pick(true, views = 1, imageViews = 1, idleImage = true))
        // a page fetch can still take the other slot, or evict an idle one when full
        assertEquals(ViewChoice.Create, pick(false, views = 1, imageViews = 1))
        assertEquals(ViewChoice.EvictIdle, pick(false, views = 2, imageViews = 1, idle = true))
        assertEquals(ViewChoice.Wait, pick(false, views = 2, imageViews = 1))
        // first image view is fine; reusing an existing origin never needs room
        assertEquals(ViewChoice.Create, pick(true, views = 0, imageViews = 0))
        assertEquals(ViewChoice.Reuse, pick(true, exists = true, views = 2, imageViews = 1))
    }
}
