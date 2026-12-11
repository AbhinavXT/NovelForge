package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.model.Chapter

/** How a book's chapter list is ordered on the detail page. */
enum class ChapterSortMode { SOURCE, NUMBER, DATE }

/** What a chapter row shows: the number badge plus the title, the number only, or the title only. */
enum class ChapterTitleMode { TITLE_AND_NUMBER, NUMBER_ONLY, TITLE_ONLY }

/** The number a chapter row shows: the source's declared number ("1.5", whole values without ".0") or the ordinal. */
fun Chapter.displayNumber(): String = formatChapterNumber(chapterNumber) ?: number.toString()

/** 1.0 -> "1", 1.5 -> "1.5"; null (or a non-finite value) -> null. */
fun formatChapterNumber(value: Double?): String? {
    if (value == null || value.isNaN() || value.isInfinite()) return null
    return if (value == Math.rint(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()
}

/**
 * [chapters] as the list shows them. SOURCE keeps the stored order; NUMBER sorts by the declared (possibly
 * decimal) chapter number, else the ordinal; DATE sorts by upload date with unknown dates first. Both break
 * ties by source position, so zero, repeated and missing values stay stable. [descending] reverses the result.
 * Display only: Continue, reader next/prev and downloads follow chapter numbers.
 */
fun orderChapters(chapters: List<Chapter>, mode: ChapterSortMode, descending: Boolean): List<Chapter> {
    val ascending = when (mode) {
        ChapterSortMode.SOURCE -> chapters
        ChapterSortMode.NUMBER -> chapters.withIndex()
            .sortedWith(compareBy({ it.value.chapterNumber ?: it.value.number.toDouble() }, { it.index }))
            .map { it.value }
        ChapterSortMode.DATE -> chapters.withIndex()
            .sortedWith(compareBy({ it.value.uploadDate ?: Long.MIN_VALUE }, { it.index }))
            .map { it.value }
    }
    return if (descending) ascending.asReversed() else ascending
}
