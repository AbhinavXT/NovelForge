package com.abhinavxt.novelforge.ui.viewmodel

/**
 * A chapter is read once the saved position has moved on to a later one. [currentChapterNumber] is the
 * number of the chapter the position is in; the chapter being read is not read yet (the Library's unread
 * count agrees). [hasProgress] says a position is saved at all: chapters can be numbered from 0, so the
 * number alone cannot tell.
 */
internal fun isChapterRead(chapterNumber: Int, currentChapterNumber: Int, hasProgress: Boolean): Boolean =
    hasProgress && chapterNumber < currentChapterNumber

/**
 * [chapters] as the list shows them: in the source's order (as stored), or reversed when [descending].
 * Not sorted by number: sources with zero or repeated numbers would be shuffled.
 */
internal fun <T> orderChapters(chapters: List<T>, descending: Boolean): List<T> =
    if (descending) chapters.asReversed() else chapters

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
    hasProgress -> "Continue Ch. $currentChapterNumber \u00B7 p. ${pageIndex.coerceAtLeast(0) + 1}"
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
    currentChapterNumber: Int,
    hasProgress: Boolean
): List<String> {
    if (novelId.startsWith("local_")) return emptyList()
    return chapters
        .filter { isChapterRead(it.number, currentChapterNumber, hasProgress) && (it.isDownloaded || it.id in cachedIds) }
        .map { it.id }
}

/**
 * [chapters] with each downloaded flag set from [downloadedIds] (the database's answer), or null when none differ.
 */
internal fun withDownloadedFlags(
    chapters: List<com.abhinavxt.novelforge.data.model.Chapter>,
    downloadedIds: Set<String>
): List<com.abhinavxt.novelforge.data.model.Chapter>? {
    if (chapters.none { (it.id in downloadedIds) != it.isDownloaded }) return null
    return chapters.map { it.copy(isDownloaded = it.id in downloadedIds) }
}

/** What "Mark read up to here" does to the saved position. */
internal sealed interface MarkResult {
    /** Move the position to the start of [chapter]. */
    data class MovePointer(val chapter: com.abhinavxt.novelforge.data.model.Chapter) : MarkResult

    /** The target is the last chapter: everything is read, so the position goes to it and the shelf says Completed. */
    data object LastChapter : MarkResult
}

/**
 * Where the position goes so [target] counts as read: the first chapter after it (in stored order) with a
 * greater number, or [MarkResult.LastChapter] when there is none. Null when [target] is not in [chapters].
 */
internal fun markReadTarget(
    chapters: List<com.abhinavxt.novelforge.data.model.Chapter>,
    target: com.abhinavxt.novelforge.data.model.Chapter
): MarkResult? {
    val index = chapters.indexOfFirst { it.id == target.id }
    if (index < 0) return null
    val next = chapters.drop(index + 1).firstOrNull { it.number > target.number }
    return if (next == null) MarkResult.LastChapter else MarkResult.MovePointer(next)
}

/** "Mark unread from here" puts the position at the start of [target]. */
internal fun markUnreadTarget(target: com.abhinavxt.novelforge.data.model.Chapter): MarkResult =
    MarkResult.MovePointer(target)

internal fun canMarkRead(targetNumber: Int, currentChapterNumber: Int, hasProgress: Boolean): Boolean =
    !isChapterRead(targetNumber, currentChapterNumber, hasProgress)

internal fun canMarkUnread(targetNumber: Int, currentChapterNumber: Int, hasProgress: Boolean): Boolean =
    hasProgress && targetNumber <= currentChapterNumber
