package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.model.NovelPreview
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchGroupingTest {
    private fun p(id: String, title: String, author: String = "", cover: String? = null) =
        NovelPreview(id, title, author, cover, "", "src")

    private fun src(id: String, vararg novels: NovelPreview) = SourceResults(id.uppercase(), id, novels.toList())

    @Test fun sameBookFromSeveralSourcesIsOneGroup() {
        val groups = buildTitleGroups(
            listOf(
                src("a", p("a1", "The Beginning After The End", "TurtleMe")),
                src("b", p("b1", "the beginning after the end", "turtleme")),
                src("c", p("c1", "The Beginning After The End!", "")),
            )
        )
        assertEquals(1, groups.size)
        assertEquals(3, groups[0].sourceCount)
        assertEquals("TurtleMe", groups[0].author)
    }

    @Test fun differentAuthorsStayApart() {
        val groups = buildTitleGroups(
            listOf(src("a", p("a1", "Mist", "Alice")), src("b", p("b1", "Mist", "Bob")))
        )
        assertEquals(2, groups.size)
    }

    @Test fun blankAuthorJoinsTheFirstMatchingGroup() {
        val groups = buildTitleGroups(
            listOf(src("a", p("a1", "Mist", "Alice")), src("b", p("b1", "Mist", "Bob")), src("c", p("c1", "Mist", "")))
        )
        assertEquals(2, groups.size)
        assertEquals(listOf("a", "c"), groups[0].entries.map { it.sourceId })
    }

    @Test fun novelAndComicWithSameTitleStayApart() {
        val groups = buildTitleGroups(
            listOf(src("a", p("a1", "Solo", "X")), src("b", p("b1", "Solo", "X"))),
        ) { if (it == "b") "MANGA" else "NOVEL" }
        assertEquals(2, groups.size)
    }

    @Test fun twoResultsFromOneSourceAreNotMerged() {
        val groups = buildTitleGroups(listOf(src("a", p("a1", "Mist"), p("a2", "Mist"))))
        assertEquals(2, groups.size)
    }

    @Test fun laterSourcesNeverMoveEarlierGroups() {
        val first = listOf(src("a", p("a1", "One"), p("a2", "Two")))
        val before = buildTitleGroups(first).map { it.title }
        val after = buildTitleGroups(first + src("b", p("b1", "Three"), p("b2", "Two"), p("b3", "One")))
        assertEquals(before, after.take(2).map { it.title })
        assertEquals(listOf("One", "Two", "Three"), after.map { it.title })
        assertEquals(listOf("a", "b"), after[0].entries.map { it.sourceId })
    }

    @Test fun coverFallsBackToALaterEntry() {
        val groups = buildTitleGroups(listOf(src("a", p("a1", "Mist")), src("b", p("b1", "Mist", cover = "http://c"))))
        assertEquals("http://c", groups[0].cover)
    }

    @Test fun buildGlobalStateFillsTitleGroups() {
        val results = listOf(
            SourceSearchResult("a", "A", SourceSearchStatus.Found(listOf(p("a1", "Mist")))),
            SourceSearchResult("b", "B", SourceSearchStatus.Found(listOf(p("b1", "Mist")))),
        )
        val state = buildGlobalState(results, emptySet())
        assertEquals(1, state.titleGroups.size)
        assertEquals(2, state.groups.size)
    }
}
