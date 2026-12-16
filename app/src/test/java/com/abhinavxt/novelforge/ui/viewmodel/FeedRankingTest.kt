package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.model.NovelPreview
import org.junit.Assert.assertEquals
import org.junit.Test

class FeedRankingTest {
    private fun p(id: String, title: String, author: String = "") =
        NovelPreview(id = id, title = title, author = author, coverUrl = null, description = "", source = "")

    private fun row(id: String, vararg novels: NovelPreview) =
        FeedRow(id, id.uppercase(), "Popular", SourceSearchStatus.Found(novels.toList()))

    private val novel: (String) -> String = { "NOVEL" }

    @Test fun sameBookAcrossSourcesIsOneEntryWithCount() {
        val ranked = rankAcrossSources(
            listOf(row("a", p("a1", "Solo Leveling"), p("a2", "Other")), row("b", p("b1", "solo leveling (Novel)"))),
            novel,
        )
        assertEquals(listOf("Solo Leveling", "Other"), ranked.map { it.preview.title })
        assertEquals(listOf("A", "B"), ranked[0].sourceNames)
        assertEquals(2, ranked[0].sourceCount)
    }

    @Test fun moreSourcesWinThenBestPosition() {
        val ranked = rankAcrossSources(
            listOf(
                row("a", p("a1", "First"), p("a2", "Shared")),
                row("b", p("b1", "Shared"), p("b2", "Second")),
            ),
            novel,
        )
        assertEquals(listOf("Shared", "First", "Second"), ranked.map { it.preview.title })
        assertEquals(0, ranked[0].bestPosition)
    }

    @Test fun tiesKeepAnsweringOrder() {
        val ranked = rankAcrossSources(
            listOf(row("a", p("a1", "A book")), row("b", p("b1", "B book")), row("c", p("c1", "C book"))),
            novel,
        )
        assertEquals(listOf("A book", "B book", "C book"), ranked.map { it.preview.title })
    }

    @Test fun differentAuthorsOrTypesStaySeparate() {
        val ranked = rankAcrossSources(
            listOf(row("a", p("a1", "Dup", "X")), row("b", p("b1", "Dup", "Y")), row("c", p("c1", "Dup", "X"))),
            { if (it == "c") "MANGA" else "NOVEL" },
        )
        assertEquals(3, ranked.size)
    }

    @Test fun sourceListingTwiceCountsOnceAndNonFoundRowsIgnored() {
        val ranked = rankAcrossSources(
            listOf(
                row("a", p("a1", "Twice"), p("a2", "Twice")),
                FeedRow("b", "B", "Popular", SourceSearchStatus.TimedOut),
                FeedRow("c", "C", "Popular", SourceSearchStatus.Searching),
            ),
            novel,
        )
        assertEquals(1, ranked.size)
        assertEquals(1, ranked[0].sourceCount)
    }
}
