package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.recs.RecCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoreLikeResultTest {
    @Test fun loadingEndsOnSuccessAndOnFailure() {
        assertTrue(MoreLikeUi(loading = true).loading)
        assertTrue(!moreLikeResult(emptyList()).loading)
        assertTrue(!moreLikeResult(null, emptyList()).loading)
    }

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

    @Test fun failedRefreshKeepsPreviousItems() {
        val prev = listOf(RecCandidate("x", "s", "X", "a", "NOVEL", null, "", emptyList(), emptyList()))
        val ui = moreLikeResult(null, prev)
        assertEquals(prev, ui.items)
        assertTrue(ui.failed)
    }

    @Test fun emptyResultIsNothingFoundNotAFailure() {
        val ui = moreLikeResult(emptyList())
        assertEquals(emptyList<Any>(), ui.items)
        assertEquals(false, ui.failed)
    }
}
