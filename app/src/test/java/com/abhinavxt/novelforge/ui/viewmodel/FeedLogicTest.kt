package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.BrowseFilters
import com.abhinavxt.novelforge.data.source.FilterOption
import com.abhinavxt.novelforge.data.source.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedLogicTest {

    private class Fake(override val id: String) : Source {
        override val name = id
        override val baseUrl = "https://$id.example"
        override suspend fun search(query: String): List<NovelPreview> = emptyList()
        override suspend fun getPopular(page: Int): List<NovelPreview> = emptyList()
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? = null
    }

    private fun novel(id: String) = NovelPreview(id, "T$id", "", null, "", "s")
    private fun opt(l: String, v: String = l.lowercase()) = FilterOption(l, v)
    private fun row(id: String, status: SourceSearchStatus = SourceSearchStatus.Empty) =
        FeedRow(id, id, "Latest", status)

    @Test
    fun latestOrderByMatchesLabelOrValue() {
        assertEquals("a", latestOrderBy(BrowseFilters(orderBys = listOf(opt("Popular"), opt("Latest Updates", "a"))))?.value)
        assertEquals("x-recent", latestOrderBy(BrowseFilters(orderBys = listOf(opt("Popular"), FilterOption("Sort 2", "x-recent"))))?.value)
        assertEquals("n", latestOrderBy(BrowseFilters(orderBys = listOf(FilterOption("NEW", "n"))))?.value)
    }

    @Test
    fun latestOrderByNullWhenNoneMatch() {
        assertNull(latestOrderBy(BrowseFilters(orderBys = listOf(opt("Popular"), opt("Rating")))))
        assertNull(latestOrderBy(BrowseFilters()))
    }

    @Test
    fun feedSourcesUsesPinnedAndSkipsExcluded() {
        val all = listOf("a", "b", "c", "d").map(::Fake)
        val r = feedSources(all, pinned = setOf("b", "c", "gone"), recent = listOf("a"), excluded = setOf("c"))
        assertEquals(listOf("b"), r.map { it.id })
    }

    @Test
    fun feedSourcesFallsBackToRecentsThenFirstSources() {
        val all = (1..12).map { Fake("s$it") }
        val recent = listOf("s5", "gone", "s2", "s5", "s9")
        assertEquals(listOf("s5", "s2", "s9"), feedSources(all, emptySet(), recent, emptySet()).map { it.id })
        assertEquals(listOf("s2", "s9"), feedSources(all, emptySet(), recent, setOf("s5")).map { it.id })
        assertEquals(8, feedSources(all, emptySet(), emptyList(), emptySet()).size)
        assertEquals(emptyList<String>(), feedSources(all, setOf("s1"), emptyList(), all.map { it.id }.toSet()).map { it.id })
    }

    @Test
    fun feedSourcesPinnedAllExcludedFallsBackToRecents() {
        val all = listOf("a", "b").map(::Fake)
        assertEquals(listOf("b"), feedSources(all, setOf("a"), listOf("b"), setOf("a")).map { it.id })
    }

    @Test
    fun dedupeKeepsFirstAndCaps() {
        val list = listOf(novel("1"), novel("2"), novel("1"), novel("3"))
        assertEquals(listOf("1", "2", "3"), dedupeFeedRow(list).map { it.id })
        assertEquals(listOf("1", "2"), dedupeFeedRow(list, limit = 2).map { it.id })
    }

    @Test
    fun mergeReplacesInPlaceAndAppendsNew() {
        val rows = listOf(row("a", SourceSearchStatus.Searching), row("b", SourceSearchStatus.Searching))
        val merged = mergeFeedRow(rows, row("a", SourceSearchStatus.Failed("x")))
        assertEquals(listOf("a", "b"), merged.map { it.sourceId })
        assertEquals(SourceSearchStatus.Failed("x"), merged[0].status)
        assertEquals(SourceSearchStatus.Searching, merged[1].status)
        assertEquals(listOf("a", "b", "c"), mergeFeedRow(merged, row("c")).map { it.sourceId })
    }
}
