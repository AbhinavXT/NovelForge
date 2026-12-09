package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.model.Chapter

/** How a book's chapter list is ordered on the detail page. */
enum class ChapterSortMode { SOURCE, NUMBER }

/**
 * [chapters] as the list shows them. SOURCE keeps the stored order; NUMBER sorts by chapter number with the
 * source position as tie-break, so zero and repeated numbers stay stable. [descending] reverses the result.
 * Display only: Continue, reader next/prev and downloads follow chapter numbers.
 */
fun orderChapters(chapters: List<Chapter>, mode: ChapterSortMode, descending: Boolean): List<Chapter> {
    val ascending = when (mode) {
        ChapterSortMode.SOURCE -> chapters
        ChapterSortMode.NUMBER -> chapters.withIndex()
            .sortedWith(compareBy({ it.value.number }, { it.index }))
            .map { it.value }
    }
    return if (descending) ascending.asReversed() else ascending
}
