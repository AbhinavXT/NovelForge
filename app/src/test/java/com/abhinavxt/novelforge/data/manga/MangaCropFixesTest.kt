package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaCropFixesTest {
    @Test fun sampleKeepsOldBehaviourForNormalPages() {
        assertEquals(2, cropSampleSize(1080, 1600))
        assertEquals(1, cropSampleSize(500, 800))
    }

    @Test fun sampleBudgetsTallStrips() {
        val s = cropSampleSize(1080, 40000)
        assertTrue(s >= 4)
        assertTrue((1080L / s) * (40000L / s) <= 3_000_000L)
    }

    @Test fun splitMarkerRules() {
        assertTrue(isSecondHalfOffset(0.5f))
        assertFalse(isSecondHalfOffset(0.7f))
        assertFalse(isSecondHalfOffset(0.49f))
        assertEquals(0f, webtoonStartOffset(0.5f), 0f)
        assertEquals(0.7f, webtoonStartOffset(0.7f), 0f)
        assertFalse(isSecondHalfOffset(webtoonSavedOffset(0.5f)))
        assertEquals(0.3f, webtoonSavedOffset(0.3f), 0f)
    }

    @Test fun positionCorrectionOnlyWhenHeightsChange() {
        assertFalse(needsPositionCorrection(null, listOf(100f)))
        assertFalse(needsPositionCorrection(listOf(100f), listOf(100.2f)))
        assertTrue(needsPositionCorrection(listOf(100f), listOf(120f)))
        assertTrue(needsPositionCorrection(listOf(100f), listOf(50f, 50f)))
    }

    @Test fun pairRegionsShareVerticalRange() {
        val a = PageRegion(10, 20, 900, 1500)
        val b = PageRegion(0, 0, 1000, 1400)
        val out = alignPairRegions(listOf(a, b), listOf(1600, 1600))
        assertEquals(0, out[0].top); assertEquals(1500, out[0].bottom)
        assertEquals(0, out[1].top); assertEquals(1500, out[1].bottom)
        assertEquals(10, out[0].left); assertEquals(1000, out[1].right)
        assertEquals(listOf(a), alignPairRegions(listOf(a), listOf(1600)))
    }
}
