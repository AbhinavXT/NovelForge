package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.AudiobookEntity
import com.abhinavxt.novelforge.data.database.CompletedReadRow
import com.abhinavxt.novelforge.data.model.Novel

const val REREAD_AFTER_MS = 60L * 24 * 60 * 60 * 1000
const val REREAD_MAX = 10

/** An audiobook as a Continue card; the book id doubles as the Novel id so hidden filtering and list keys keep working. */
internal fun AudiobookEntity.toContinueData() = ContinueReadingData(
    novel = Novel(
        id = id, title = title, author = author.orEmpty(), coverUrl = null, description = "",
        source = "audiobook", status = "", chapters = emptyList()
    ),
    currentChapter = 0, totalChapters = 0, chapterId = "", chapterUrl = "",
    lastReadAt = lastPlayedAt ?: addedAt,
    audiobookId = id
)

/** Books and in-progress audiobooks, most recently touched first. */
internal fun mergeContinue(books: List<ContinueReadingData>, audiobooks: List<AudiobookEntity>): List<ContinueReadingData> =
    (books + audiobooks.filter { it.positionMs > 0 }.map { it.toContinueData() }).sortedByDescending { it.lastReadAt }

/** Ids for "Read it again": completed, last read over 60 days ago; liked first, then oldest read first; at most 10. */
internal fun selectReread(rows: List<CompletedReadRow>, now: Long): List<String> =
    rows.filter { it.lastReadAt < now - REREAD_AFTER_MS }
        .sortedWith(compareByDescending<CompletedReadRow> { it.liked }.thenBy { it.lastReadAt })
        .take(REREAD_MAX)
        .map { it.novelId }
