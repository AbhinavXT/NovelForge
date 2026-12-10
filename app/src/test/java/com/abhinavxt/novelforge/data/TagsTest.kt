package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.recs.TagSearch
import com.abhinavxt.novelforge.data.recs.TagSearchResult
import com.abhinavxt.novelforge.data.source.BrowseFilters
import com.abhinavxt.novelforge.data.source.BrowseSource
import com.abhinavxt.novelforge.data.source.FilterOption
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.ui.viewmodel.TagSourceState
import com.abhinavxt.novelforge.ui.viewmodel.filterByTag
import com.abhinavxt.novelforge.ui.viewmodel.libraryForTag
import com.abhinavxt.novelforge.ui.viewmodel.tagSourceState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagsTest {
    @Test fun distinctDedupsByKeyKeepsFirstSpellingAndDropsBlanks() {
        assertEquals(listOf("Sci-fi", "Slice of life"), Tags.distinct(listOf(" sci-fi ", "Sci Fi", "", "  ", "slice  of life", "Slice of Life")))
    }

    @Test fun parseAndJoinRoundTrip() {
        assertEquals(listOf("Action", "Comedy"), Tags.parse("action\nComedy\n\nACTION"))
        assertEquals(emptyList<String>(), Tags.parse(null))
        assertEquals("Action\nComedy", Tags.join(listOf("action", "Comedy", "Action")))
        assertNull(Tags.join(listOf(" ")))
    }

    @Test fun countsAreByKeyMostUsedFirst() {
        val c = Tags.counts(listOf(listOf("Action", "Comedy"), listOf("action"), listOf("Comedy", "Drama", "Drama")))
        assertEquals(listOf("Action" to 2, "Comedy" to 2, "Drama" to 1), c.map { it.name to it.count })
    }

    private fun novel(id: String, vararg g: String) = Novel(id, id, "", null, "", "local", "Ongoing", emptyList(), genres = g.toList())

    @Test fun libraryTagFilter() {
        val lib = listOf(novel("a", "Action"), novel("b", "Comedy"), novel("c", "action", "Drama"), novel("d"))
        assertEquals(listOf("a", "c"), lib.filterByTag(Tags.key("ACTION")).map { it.id })
        assertEquals(lib, lib.filterByTag(null))
        assertEquals(emptyList<Novel>(), lib.filterByTag("horror"))
    }

    // --- tag search across sources ---
    private class Fake(
        override val id: String,
        val tags: List<FilterOption> = emptyList(),
        val fail: Boolean = false
    ) : BrowseSource {
        val log = mutableListOf<String>()
        override val name = id
        override val baseUrl = "https://$id"
        override val canBrowse = tags.isNotEmpty()
        override val filters = BrowseFilters(tags = tags)
        private fun r(kind: String): List<NovelPreview> {
            if (fail) error("down")
            log += kind
            return listOf(NovelPreview("$id-$kind", kind, "", null, "", id))
        }
        override suspend fun search(query: String) = r("search:$query")
        override suspend fun getPopular(page: Int) = r("popular")
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? = null
        override suspend fun browse(page: Int, category: String?, orderBy: String?, tag: String?) = r("browse:$tag")
    }

    private fun search(sources: List<Source>) = runBlocking {
        TagSearch(sources, usable = { true }, typeOf = { ContentType.NOVEL }).search("Fantasy", ContentType.NOVEL)
    }

    @Test fun usesTheSourceTagFilterElseTextSearch() {
        val withTag = Fake("a", listOf(FilterOption("fantasy", "f1")))
        val without = Fake("b")
        val r = search(listOf(withTag, without))
        assertEquals(listOf("browse:f1"), withTag.log)
        assertEquals(listOf("search:Fantasy"), without.log)
        assertEquals(2, r.items.size)
        assertEquals(0, r.failed)
    }

    @Test fun otherContentTypesAreSkippedAndFailuresCounted() {
        val r = runBlocking {
            TagSearch(listOf(Fake("a"), Fake("b", fail = true)), usable = { true }, typeOf = { if (it.id == "a") ContentType.NOVEL else ContentType.MANGA })
                .search("x", ContentType.NOVEL)
        }
        assertEquals(1, r.asked)
        val bad = runBlocking { TagSearch(listOf(Fake("b", fail = true)), usable = { true }, typeOf = { ContentType.NOVEL }).search("x", ContentType.NOVEL) }
        assertEquals(1, bad.failed)
    }

    @Test fun screenStates() {
        assertTrue(tagSourceState(TagSearchResult(emptyList(), 0, 0)) is TagSourceState.Failed)
        assertTrue(tagSourceState(TagSearchResult(emptyList(), 2, 2)) is TagSourceState.Failed)
        assertEquals(TagSourceState.Done(emptyList()), tagSourceState(TagSearchResult(emptyList(), 2, 1)))
    }

    @Test fun libraryForTagLimitsToContentType() {
        val b = novel("b", "Fantasy"); val m = novel("m", "Fantasy").copy(contentType = "MANGA"); val o = novel("o", "Romance")
        assertEquals(listOf("b"), listOf(b, m, o).libraryForTag(Tags.key("fantasy"), "NOVEL").map { it.id })
        assertEquals(listOf("m"), listOf(b, m, o).libraryForTag(Tags.key("fantasy"), "MANGA").map { it.id })
        assertEquals(listOf("b", "m"), listOf(b, m, o).libraryForTag(Tags.key("fantasy"), "").map { it.id })
    }
}
