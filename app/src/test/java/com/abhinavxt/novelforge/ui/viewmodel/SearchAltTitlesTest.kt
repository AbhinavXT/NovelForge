package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.model.NovelPreview
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchAltTitlesTest {
    private fun p(id: String, title: String, author: String = "") = NovelPreview(id, title, author, null, "", "")

    @Test
    fun noLookupWhenCatalogsAreOff() = runBlocking {
        var calls = 0
        val lookup = AltTitleLookup(enabled = { false }, lookup = { _, _ -> calls++; listOf("x") })
        assertTrue(lookup.titles("Solo Leveling", comic = true).isEmpty())
        assertEquals(0, calls)
    }

    @Test
    fun lookupWhenOnIsCappedAndFailureIsEmpty() = runBlocking {
        val on = AltTitleLookup(enabled = { true }, lookup = { _, _ -> listOf("a", "b", "c", "d") })
        assertEquals(listOf("a", "b", "c"), on.titles("q", false))
        val bad = AltTitleLookup(enabled = { true }, lookup = { _, _ -> throw java.io.IOException("x") })
        assertTrue(bad.titles("q", false).isEmpty())
    }

    @Test
    fun alternativeTitleResultsJoinTheMainGroup() {
        val main = SourceResults("A", "a", listOf(p("a1", "Ore dake Level Up na Ken")))
        val alt = SourceResults("B", "b", listOf(p("b1", "Solo Leveling")))
        val aliases = aliasMap("Ore dake Level Up na Ken", listOf("Solo Leveling"))
        val merged = buildTitleGroups(listOf(main, alt), aliases)
        assertEquals(1, merged.size)
        assertEquals(2, merged[0].sourceCount)
        assertEquals("Ore dake Level Up na Ken", merged[0].title)
        // Without the alias they stay two books.
        assertEquals(2, buildTitleGroups(listOf(main, alt)).size)
    }

    @Test
    fun aliasesDoNotMergeUnrelatedTitles() {
        val aliases = aliasMap("Q", listOf("Other Name"))
        val groups = buildTitleGroups(
            listOf(SourceResults("A", "a", listOf(p("1", "Q"))), SourceResults("B", "b", listOf(p("2", "Different")))),
            aliases,
        )
        assertEquals(2, groups.size)
    }

    @Test
    fun mergeAltResultsAddsBooksPerSourceWithoutDuplicates() {
        val main = listOf(
            SourceSearchResult("a", "A", SourceSearchStatus.Found(listOf(p("a1", "X")))),
            SourceSearchResult("b", "B", SourceSearchStatus.Empty),
            SourceSearchResult("c", "C", SourceSearchStatus.TimedOut),
        )
        val extra = mapOf("a" to listOf(p("a1", "X"), p("a2", "Y")), "b" to listOf(p("b1", "Y")), "c" to listOf(p("c1", "Y")))
        val out = mergeAltResults(main, extra)
        assertEquals(listOf("a1", "a2"), (out[0].status as SourceSearchStatus.Found).novels.map { it.id })
        assertEquals(listOf("b1"), (out[1].status as SourceSearchStatus.Found).novels.map { it.id })
        assertTrue(out[2].status === SourceSearchStatus.TimedOut)
    }
}

class SearchAltGroupTitleTest {
    private fun p(id: String, title: String) = NovelPreview(id, title, "", null, "", "")

    @Test
    fun groupKeepsThePrimaryTitleEvenWhenTheAliasResultCameFirst() {
        val aliases = aliasMap("Main Title", listOf("Other Name"))
        val groups = buildTitleGroups(
            listOf(SourceResults("A", "a", listOf(p("1", "Other Name"))), SourceResults("B", "b", listOf(p("2", "Main Title")))),
            aliases,
        )
        assertEquals(1, groups.size)
        assertEquals("Main Title", groups[0].title)
    }
}
