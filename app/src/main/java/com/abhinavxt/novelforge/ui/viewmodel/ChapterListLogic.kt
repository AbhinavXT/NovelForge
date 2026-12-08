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

/**
 * Text of the detail page's read button. Books say "Continue" or "Read". A comic names where it will open:
 * "Continue Ch. 12 · p. 7" (the page is 1-based; [pageIndex] is the saved 0-based one) or "Start Ch. 1".
 */
internal fun readButtonLabel(
    isComic: Boolean,
    hasProgress: Boolean,
    currentChapterNumber: Int,
    pageIndex: Int,
    firstChapterNumber: Int?
): String = when {
    !isComic -> if (hasProgress) "Continue" else "Read"
    hasProgress && currentChapterNumber > 0 -> "Continue Ch. $currentChapterNumber \u00B7 p. ${pageIndex.coerceAtLeast(0) + 1}"
    hasProgress -> "Continue"
    firstChapterNumber != null -> "Start Ch. $firstChapterNumber"
    else -> "Read"
}

/**
 * Ids of the chapters "Delete read chapters" clears: read ones that hold a download or a reader cache.
 * Imported books ("local_" ids) are never touched, since their stored pages and text are the only copy
 * (the same rule as delete-after-reading).
 */
internal fun readChaptersToDelete(
    novelId: String,
    chapters: List<com.abhinavxt.novelforge.data.model.Chapter>,
    cachedIds: Set<String>,
    currentChapterNumber: Int
): List<String> {
    if (novelId.startsWith("local_")) return emptyList()
    return chapters
        .filter { isChapterRead(it.number, currentChapterNumber) && (it.isDownloaded || it.id in cachedIds) }
        .map { it.id }
}
