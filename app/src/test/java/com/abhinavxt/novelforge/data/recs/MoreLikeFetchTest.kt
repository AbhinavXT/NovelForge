package com.abhinavxt.novelforge.data.recs

import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.isOver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MoreLikeFetchTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun cand(id: String) = RecCandidate(id, "s", id, "a", "NOVEL", null, "", listOf("g"), listOf(RecHit("TAG", "x")))
    private fun novel(source: String = "src", status: String = "", reading: String? = null) = NovelEntity(
        id = "n", title = "t", author = "a", coverUrl = null, description = "", source = source,
        status = status, totalChapters = 1, readingStatus = reading
    )

    @Test fun cachedHitIsReturnedWithExclusionsApplied() = runBlocking {
        val cache = MoreLikeCache(tmp.newFolder())
        cache.write("n", listOf(cand("a"), cand("b")))
        val out = readCachedMoreLike(cache, "n") { items -> items.filter { it.id != "a" } }
        assertEquals(listOf(cand("b")), out)
    }

    @Test fun missIsNullAndFilterNotCalled() = runBlocking {
        val cache = MoreLikeCache(tmp.newFolder())
        var called = false
        assertNull(readCachedMoreLike(cache, "n") { called = true; it })
        assertFalse(called)
    }

    @Test fun failingFilterGivesNull() = runBlocking {
        val cache = MoreLikeCache(tmp.newFolder())
        cache.write("n", listOf(cand("a")))
        assertNull(readCachedMoreLike(cache, "n") { throw IllegalStateException("x") })
    }

    @Test fun isOverCases() {
        assertTrue(isOver(novel(source = "local")))
        assertTrue(isOver(novel(status = "Completed")))
        assertTrue(isOver(novel(status = "COMPLETE")))
        assertTrue(isOver(novel(reading = "COMPLETED"), readToEnd = true))
        assertFalse(isOver(novel(reading = "COMPLETED")))
        assertFalse(isOver(novel(status = "Ongoing")))
        assertFalse(isOver(novel(status = "", reading = "READING")))
    }

    @Test fun cardVisibility() {
        assertTrue(shouldShowWhatNext(isLastChapter = true, isOver = true))
        assertFalse(shouldShowWhatNext(isLastChapter = true, isOver = false))
        assertFalse(shouldShowWhatNext(isLastChapter = false, isOver = true))
        assertFalse(shouldShowWhatNext(isLastChapter = false, isOver = false))
    }

    @Test fun lastChapterNeedsLoadedListAndFoundChapter() {
        assertTrue(isLastChapterIndex(listSize = 5, index = 4))
        assertFalse(isLastChapterIndex(listSize = 5, index = 2))
        assertFalse(isLastChapterIndex(listSize = 0, index = -1))
        assertFalse(isLastChapterIndex(listSize = 0, index = 0))
        assertFalse(isLastChapterIndex(listSize = 5, index = -1))
        assertFalse(isLastChapterIndex(listSize = 1, index = -1))
        assertTrue(isLastChapterIndex(listSize = 1, index = 0))
    }
}
