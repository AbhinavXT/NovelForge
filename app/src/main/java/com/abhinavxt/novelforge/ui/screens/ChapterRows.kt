package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.data.ChapterFilters
import com.abhinavxt.novelforge.data.GroupPrefs
import com.abhinavxt.novelforge.data.displayNumber
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.visibleChapters
import com.abhinavxt.novelforge.ui.viewmodel.orderChapters

/** One row of the chapter list; [pendingDelete] while its download delete waits out the Undo window. */
internal data class ChapterRow(val chapter: Chapter, val pendingDelete: Boolean)

/**
 * The rows the chapter list shows. A chapter whose download delete is pending stays in place, even under
 * the downloaded-only filter, so rows never move under the finger; it leaves once the delete commits
 * (it is no longer in [pending] and no longer downloaded). Pending chapters arrive with isDownloaded = false.
 */
internal fun buildChapterRows(
    chapters: List<Chapter>,
    descending: Boolean,
    filters: ChapterFilters,
    query: String,
    pending: Set<String>,
    groupPrefs: GroupPrefs = GroupPrefs(),
    bookmarked: Set<String> = emptySet(),
    isRead: (Chapter) -> Boolean = { false }
): List<ChapterRow> {
    var result = orderChapters(visibleChapters(chapters, groupPrefs), descending)
    if (filters.downloaded) result = result.filter { it.isDownloaded || it.id in pending }
    if (filters.unread) result = result.filter { !isRead(it) }
    if (filters.bookmarked) result = result.filter { it.id in bookmarked }
    if (query.isNotBlank()) {
        val q = query.trim()
        val chapterNumber = q.toIntOrNull()
        result = result.filter { chapter ->
            if (chapterNumber != null) {
                chapter.number == chapterNumber || chapter.number.toString().contains(q) || chapter.displayNumber().contains(q)
            } else {
                chapter.title.contains(q, ignoreCase = true) || chapter.number.toString().contains(q) ||
                    chapter.displayNumber().contains(q)
            }
        }
    }
    return result.map { ChapterRow(it, it.id in pending) }
}
