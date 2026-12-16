package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.model.NovelPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFiltersTest {
    private fun p(
        id: String, status: String? = null, chapters: Int? = null, genres: List<String> = emptyList(),
    ) = NovelPreview(id, "T$id", "", null, "", "s", status, chapters, genres)

    private fun group(vararg previews: NovelPreview) = buildTitleGroups(
        previews.mapIndexed { i, pv -> SourceResults("S$i", "s$i", listOf(pv.copy(title = "Same"))) }
    ).single()

    private fun groups(vararg previews: NovelPreview) =
        buildTitleGroups(listOf(SourceResults("S", "s", previews.toList())))

    private fun ids(g: List<TitleGroup>) = g.map { it.entries.first().preview.id }

    @Test fun noActiveFilterPassesEverything() {
        val r = applyFilters(groups(p("1"), p("2", "Completed")), CrossFilters())
        assertEquals(listOf("1", "2"), ids(r.shown))
        assertEquals(0, r.hidden)
    }

    @Test fun completedOnlySplitsKnownFailedAndUnknown() {
        val r = applyFilters(
            groups(p("done", "Completed"), p("on", "Ongoing"), p("?", null)),
            CrossFilters(completedOnly = true),
        )
        assertEquals(listOf("done"), ids(r.shown))
        assertEquals(listOf("?"), ids(r.unknown))
        assertEquals(1, r.hidden)
    }

    @Test fun unknownToggleOffHidesUnknownButCountsIt() {
        val r = applyFilters(groups(p("done", "Completed"), p("?")), CrossFilters(completedOnly = true, showUnknown = false))
        assertEquals(listOf("done"), ids(r.shown))
        assertTrue(r.unknown.isEmpty())
        assertEquals(1, r.hidden)
    }

    @Test fun minChapters() {
        val r = applyFilters(
            groups(p("big", chapters = 300), p("small", chapters = 10), p("?")),
            CrossFilters(minChapters = 100),
        )
        assertEquals(listOf("big"), ids(r.shown))
        assertEquals(listOf("?"), ids(r.unknown))
        assertEquals(1, r.hidden)
    }

    @Test fun includeNeedsAllGenresAndMatchesByKey() {
        val f = CrossFilters(include = setOf("sci-fi", "Romance"))
        val r = applyFilters(
            groups(p("both", genres = listOf("Romance", "Sci Fi")), p("one", genres = listOf("Romance")), p("?")),
            f,
        )
        assertEquals(listOf("both"), ids(r.shown))
        assertEquals(listOf("?"), ids(r.unknown))
        assertEquals(1, r.hidden)
    }

    @Test fun excludeRemovesOnlyKnownGenres() {
        val r = applyFilters(
            groups(p("horror", genres = listOf("Horror")), p("fine", genres = listOf("Action")), p("?")),
            CrossFilters(exclude = setOf("horror")),
        )
        assertEquals(listOf("fine", "?"), ids(r.shown))
        assertEquals(1, r.hidden)
    }

    @Test fun groupPassesWhenAnyEntryPassesAndDropsFailingEntries() {
        val g = group(p("a", "Ongoing"), p("b", "Completed"), p("c", null))
        val r = applyFilters(listOf(g), CrossFilters(completedOnly = true))
        assertEquals(1, r.shown.size)
        assertEquals(listOf("b", "c"), r.shown[0].entries.map { it.preview.id })
    }

    @Test fun groupWithOnlyUnknownEntriesGoesToUnknown() {
        val g = group(p("a", "Ongoing"), p("c", null))
        val r = applyFilters(listOf(g), CrossFilters(completedOnly = true))
        assertTrue(r.shown.isEmpty())
        assertEquals(listOf("c"), r.unknown[0].entries.map { it.preview.id })
    }

    @Test fun checkedDetailsFillOnlyMissingValues() {
        val details = mapOf("?" to CheckedDetails("Completed", 50, listOf("Action")), "x" to CheckedDetails("Ongoing", 1, emptyList()))
        val r = applyFilters(
            groups(p("?"), p("x", "Completed")),
            CrossFilters(completedOnly = true, minChapters = 20), details,
        )
        // "?" now known: completed with 50 chapters. "x" keeps its own status; chapters came from details (1 < 20).
        assertEquals(listOf("?"), ids(r.shown))
        assertEquals(1, r.hidden)
    }

    @Test fun entriesToCheckSkipsKnownCheckedAndCaps() {
        val gs = groups(*(1..30).map { p("u$it") }.toTypedArray(), p("known", "Completed"))
        val f = CrossFilters(completedOnly = true)
        assertEquals(20, entriesToCheck(gs, f, emptyMap()).size)
        val checked = mapOf("u1" to CheckedDetails(null, null, emptyList()))
        assertTrue(entriesToCheck(gs, f, checked).none { it.preview.id == "u1" || it.preview.id == "known" })
        assertTrue(entriesToCheck(gs, CrossFilters(), emptyMap()).isEmpty())
    }

    @Test fun filterPreviewsKeepsUnknownOnlyWhenShown() {
        val list = listOf(p("a", "Completed"), p("b", "Ongoing"), p("c"))
        assertEquals(listOf("a", "c"), filterPreviews(list, CrossFilters(completedOnly = true)).map { it.id })
        assertEquals(listOf("a"), filterPreviews(list, CrossFilters(completedOnly = true, showUnknown = false)).map { it.id })
    }

    @Test fun genresSeenAreDistinctByKey() {
        val gs = groups(p("1", genres = listOf("Sci-Fi", "action")), p("2", genres = listOf("Sci Fi", "Action")))
        assertEquals(listOf("Sci-Fi", "Action"), genresSeen(gs))
    }

    @Test fun jsonRoundTripAndCorruptInput() {
        val f = CrossFilters(true, 40, setOf("A"), setOf("B"), false)
        assertEquals(f, decodeCrossFilters(encodeCrossFilters(f)))
        assertEquals(CrossFilters(), decodeCrossFilters("not json"))
        assertEquals(CrossFilters(), decodeCrossFilters(null))
        assertEquals(CrossFilters(completedOnly = true), decodeCrossFilters("{\"completedOnly\":true}"))
    }

    @Test fun failedChecksAreRetriedAfterUntriedOnes() {
        val gs = groups(*(1..25).map { p("u$it") }.toTypedArray())
        val f = CrossFilters(completedOnly = true)
        val all = entriesToCheck(gs, f, emptyMap(), limit = Int.MAX_VALUE)
        val failedIds = all.take(20).map { it.preview.id }.toSet()
        val next = entriesToCheck(gs, f, emptyMap(), failed = failedIds)
        assertEquals(20, next.size)
        assertTrue(next.take(5).none { it.preview.id in failedIds })
        assertTrue(next.drop(5).all { it.preview.id in failedIds })
    }
}

class SearchFiltersSavedJsonTest {
    @Test fun decodesJsonSavedByAnEarlierVersionWithUnknownAndMissingFields() {
        val f = decodeCrossFilters("{\"completedOnly\":true,\"minChapters\":50,\"include\":[\"Action\"],\"extra\":1}")
        assertEquals(CrossFilters(completedOnly = true, minChapters = 50, include = setOf("Action")), f)
    }

    @Test fun nullSetsInSavedJsonBecomeEmpty() {
        val f = decodeCrossFilters("{\"include\":null,\"exclude\":null}")
        assertEquals(CrossFilters(), f)
    }
}
