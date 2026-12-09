package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.database.ReadingStatus
import com.abhinavxt.novelforge.data.model.Novel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryGroupingTest {

    private fun novel(id: String, source: String = "local", type: String = "NOVEL") = Novel(
        id = id, title = id, author = "", coverUrl = null, description = "",
        source = source, status = "Ongoing", chapters = emptyList(), contentType = type
    )

    private val names = mapOf("rr" to "Royal Road", "wn" to "WebNovel")
    private val sourceName: (Novel) -> String? = { names[it.source] }

    @Test fun categoriesModeComputesNothing() {
        assertTrue(groupsFor(listOf(novel("a")), LibraryGroupBy.CATEGORIES, sourceName).isEmpty())
    }

    @Test fun sourceGroupsAreOrderedByLabelWithImportedAndUnknown() {
        val novels = listOf(
            novel("a", "wn"), novel("b", "rr"), novel("c"), novel("d", "gone"), novel("e", "rr")
        )
        val groups = groupsFor(novels, LibraryGroupBy.SOURCE, sourceName)
        assertEquals(
            listOf("Imported", "Royal Road", "Unknown source", "WebNovel"),
            groups.map { it.label }
        )
        assertEquals(listOf("b", "e"), groups.first { it.label == "Royal Road" }.novelIds)
    }

    @Test fun statusGroupsDropEmptyAndLabelUnset() {
        val status = mapOf("a" to ReadingStatus.COMPLETED, "b" to ReadingStatus.READING)
        val groups = groupsFor(
            listOf(novel("a"), novel("b"), novel("c")), LibraryGroupBy.STATUS, sourceName
        ) { status[it.id] }
        assertEquals(listOf("Completed", "No status", "Reading"), groups.map { it.label })
    }

    @Test fun typeGroupsSplitBooksAndComics() {
        val groups = groupsFor(
            listOf(novel("a"), novel("b", type = "MANGA")), LibraryGroupBy.TYPE, sourceName
        )
        assertEquals(listOf("Books", "Comics"), groups.map { it.label })
        assertEquals(listOf("b"), groups[1].novelIds)
    }

    @Test fun onlyBooksPresentMeansOneGroup() {
        val groups = groupsFor(listOf(novel("a")), LibraryGroupBy.TYPE, sourceName)
        assertEquals(1, groups.size)
    }
}
