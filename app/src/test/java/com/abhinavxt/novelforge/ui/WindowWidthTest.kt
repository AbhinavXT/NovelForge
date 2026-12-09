package com.abhinavxt.novelforge.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowWidthTest {
    @Test fun classBoundaries() {
        assertEquals(WidthClass.COMPACT, widthClassFor(599))
        assertEquals(WidthClass.MEDIUM, widthClassFor(600))
        assertEquals(WidthClass.MEDIUM, widthClassFor(839))
        assertEquals(WidthClass.EXPANDED, widthClassFor(840))
    }

    @Test fun railOnlyWhenWide() {
        assertFalse(useNavigationRail(411))
        assertTrue(useNavigationRail(600))
    }

    @Test fun readerInsetZeroOnPhones() {
        assertEquals(0f, readerSideInsetDp(411f), 0f)
        assertEquals(0f, readerSideInsetDp(599f), 0f)
    }

    @Test fun readerColumnCentredOnWide() {
        assertEquals(0f, readerSideInsetDp(660f), 0f)
        assertEquals(160f, readerSideInsetDp(1000f), 0.001f)
    }
}
