package com.abhinavxt.novelforge.data.recs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MoreLikeCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private var t = 1_000_000L

    private fun cand(id: String, title: String = id) =
        RecCandidate(id, "s", title, "a", "NOVEL", null, "", listOf("g"), listOf(RecHit("TAG", "x")))

    private fun cache() = MoreLikeCache(tmp.newFolder(), { t })

    @Test fun roundTripsAndMissIsNull() {
        val c = cache()
        assertNull(c.read("a"))
        c.write("a", listOf(cand("x")))
        assertEquals(listOf(cand("x")), c.read("a"))
    }

    @Test fun emptyResultIsCached() {
        val c = cache()
        c.write("a", emptyList())
        assertEquals(emptyList<RecCandidate>(), c.read("a"))
    }

    @Test fun staleEntryIgnored() {
        val c = cache()
        c.write("a", listOf(cand("x")))
        t += MoreLikeCache.TTL_MS + 1
        assertNull(c.read("a"))
    }

    @Test fun capDeletesOldest() {
        val dir = tmp.newFolder()
        val c = MoreLikeCache(dir, { t })
        for (i in 0 until MoreLikeCache.MAX_FILES + 5) { t += 1000; c.write("n$i", emptyList()) }
        assertEquals(MoreLikeCache.MAX_FILES, dir.listFiles()!!.size)
        assertNull(c.read("n0"))
        assertEquals(emptyList<RecCandidate>(), c.read("n204"))
    }

    @Test fun excludeKnownDropsOwnedLikedDismissedAndSelf() {
        fun book(id: String, title: String) = RecBook(id, emptyList(), title, "a", "NOVEL", null, false, 0, 0, 0, emptyList())
        val input = RecInput(
            books = listOf(book("own", "Owned"), book("lk", "Liked")), members = listOf(RecMember("mem", "Member", "NOVEL")),
            dismissedKeys = setOf(Recommender.dismissalKey("NOVEL", "Gone")), candidates = emptyList(),
            sources = emptyMap(), adultSources = false, now = 0
        )
        val items = listOf("own", "lk", "mem", "self", "keep").map { cand(it) } + cand("d1", "Gone") + cand("d2", "owned")
        assertEquals(listOf("keep"), excludeKnown(items, input, "self").map { it.id })
    }

    @Test fun excludeKnownDropsItemsFailingCurrentRules() {
        fun input(adult: Boolean = false, blocked: Set<String> = emptySet(), langs: Set<String> = emptySet()) = RecInput(
            books = emptyList(), members = emptyList(), dismissedKeys = emptySet(), candidates = emptyList(),
            sources = mapOf("nsfw" to RecSource("nsfw", "N", "en", true), "fr" to RecSource("fr", "F", "fr")),
            adultSources = adult, now = 0, blockedGenres = blocked, allowedLanguages = langs
        )
        val items = listOf(cand("ok"), cand("a").copy(sourceId = "nsfw"), cand("b").copy(genres = listOf("Horror")), cand("c").copy(sourceId = "fr"))
        assertEquals(listOf("ok", "b", "c"), excludeKnown(items, input(), "self").map { it.id })
        assertEquals(listOf("ok", "a", "b", "c"), excludeKnown(items, input(adult = true), "self").map { it.id })
        assertEquals(listOf("ok", "c"), excludeKnown(items, input(blocked = setOf(Recommender.genreKey("Horror"))), "self").map { it.id })
        assertEquals(listOf("ok", "a", "b"), excludeKnown(items, input(adult = true, langs = setOf("en")), "self").map { it.id })
    }
}
