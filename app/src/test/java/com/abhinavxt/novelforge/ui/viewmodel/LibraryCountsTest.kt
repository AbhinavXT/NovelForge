package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.ReadingStatus
import com.abhinavxt.novelforge.data.model.Novel
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryCountsTest {

    private fun novel(id: String) = Novel(
        id = id, title = id, author = "", coverUrl = null, description = "",
        source = "local", status = "Ongoing", chapters = emptyList()
    )

    private val library = listOf(novel("a"), novel("b"), novel("c"), novel("d"))
    private val counts = mapOf(
        "a" to BookCounts(unread = 0, downloaded = 0, addedAt = 10, updatedAt = 50),
        "b" to BookCounts(unread = 12, downloaded = 3, addedAt = 30, updatedAt = 20),
        "c" to BookCounts(unread = 4, downloaded = 0, addedAt = 20, updatedAt = 40)
    )
    private val none = emptyMap<String, ReadingStatus>()

    @Test fun unreadFilterKeepsBooksWithUnreadChapters() {
        assertEquals(listOf("b", "c"), library.filterByCounts(LibraryFilter.UNREAD, counts, none).map { it.id })
    }

    @Test fun completedBooksCountAsFullyRead() {
        val statuses = mapOf("b" to ReadingStatus.COMPLETED)
        assertEquals(listOf("c"), library.filterByCounts(LibraryFilter.UNREAD, counts, statuses).map { it.id })
        assertEquals(0, unreadFor(counts["b"], ReadingStatus.COMPLETED))
    }

    @Test fun downloadedFilterKeepsBooksWithExplicitDownloads() {
        assertEquals(listOf("b"), library.filterByCounts(LibraryFilter.DOWNLOADED, counts, none).map { it.id })
    }

    @Test fun otherFiltersPassThrough() {
        assertEquals(library, library.filterByCounts(LibraryFilter.ALL, counts, none))
    }

    @Test fun unreadCountSortsMostFirstAndKeepsTiesInListOrder() {
        assertEquals(listOf("b", "c", "a", "d"), library.sortedByCounts(LibrarySort.UNREAD_COUNT, counts, none).map { it.id })
    }

    @Test fun latestChapterSortsByNewestUpdate() {
        assertEquals(listOf("a", "c", "b", "d"), library.sortedByCounts(LibrarySort.LATEST_CHAPTER, counts, none).map { it.id })
    }

    @Test fun ratingSortsHighestFirstWithUnratedLast() {
        val ratings = mapOf("a" to 3, "c" to 5, "d" to 3)
        assertEquals(listOf("c", "a", "d", "b"), library.sortedByCounts(LibrarySort.RATING, counts, none, ratings).map { it.id })
    }

    @Test fun recentlyAddedSortsByDateAdded() {
        assertEquals(listOf("b", "c", "a", "d"), library.sortedByCounts(LibrarySort.RECENTLY_ADDED, counts, none).map { it.id })
    }

    @Test
    fun likedFilterKeepsOnlyLikedBooks() {
        assertEquals(listOf("a", "c"), library.filterByCounts(LibraryFilter.LIKED, counts, none, setOf("a", "c", "z")).map { it.id })
    }

    @Test
    fun likedCountSkipsHiddenTitles() {
        assertEquals(1, likedCount(setOf("a", "b"), setOf("b")))
    }
}
