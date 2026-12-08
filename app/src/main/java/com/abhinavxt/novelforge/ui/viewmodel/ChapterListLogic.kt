package com.abhinavxt.novelforge.ui.viewmodel

/**
 * A chapter is read once the saved position has moved on to a later one. [currentChapterNumber] is the
 * number of the chapter the position is in (0 when there is none); the chapter being read is not read yet.
 */
internal fun isChapterRead(chapterNumber: Int, currentChapterNumber: Int): Boolean =
    currentChapterNumber > 0 && chapterNumber < currentChapterNumber

/** [chapters] as the list shows them: by number, lowest first or, when [descending], highest first. */
internal fun <T> orderChapters(chapters: List<T>, descending: Boolean, number: (T) -> Int): List<T> =
    if (descending) chapters.sortedByDescending(number) else chapters.sortedBy(number)
