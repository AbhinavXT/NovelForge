package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.model.Novel
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryTypeFilterTest {

    private fun novel(id: String, type: String, title: String = id) = Novel(
        id = id, title = title, author = "", coverUrl = null, description = "",
        source = "local", status = "Ongoing", chapters = emptyList(), contentType = type
    )

    private val library = listOf(
        novel("a", "NOVEL", "Alpha"),
        novel("b", "MANGA", "Berserk"),
        novel("c", "NOVEL", "Cradle"),
        novel("d", "MANGA", "Dandadan")
    )

    @Test fun allKeepsEverything() {
        assertEquals(library, library.filterByType(LibraryTypeFilter.ALL))
    }

    @Test fun booksDropComics() {
        assertEquals(listOf("a", "c"), library.filterByType(LibraryTypeFilter.BOOKS).map { it.id })
    }

    @Test fun comicsKeepOnlyComics() {
        assertEquals(listOf("b", "d"), library.filterByType(LibraryTypeFilter.COMICS).map { it.id })
    }

    @Test fun composesWithAnotherFilter() {
        val reading = setOf("a", "b")
        val result = library.filterByType(LibraryTypeFilter.COMICS).filter { it.id in reading }
        assertEquals(listOf("b"), result.map { it.id })
    }

    @Test fun isComicFollowsContentType() {
        assertEquals(true, novel("x", "MANGA").isComic)
        assertEquals(false, novel("x", "NOVEL").isComic)
    }
}
