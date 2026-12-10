package com.abhinavxt.novelforge.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoreLikeResultTest {
    @Test fun failureResetsToIdleSoTheButtonReturns() {
        val ui = moreLikeResult(null)
        assertNull(ui.items)
        assertTrue(ui.failed)
        assertEquals(false, ui.loading)
    }

    @Test fun cachedNullStaysIdleAndCachedItemsShow() {
        assertEquals(MoreLikeUi(), moreLikeCached(null))
        assertEquals(emptyList<Any>(), moreLikeCached(emptyList()).items)
    }

    @Test fun emptyResultIsNothingFoundNotAFailure() {
        val ui = moreLikeResult(emptyList())
        assertEquals(emptyList<Any>(), ui.items)
        assertEquals(false, ui.failed)
    }
}
