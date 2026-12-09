package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.database.BookmarkEntity
import com.abhinavxt.novelforge.data.model.Chapter

/** A bookmark on a whole chapter is a bookmarks row at this paragraph index. */
const val CHAPTER_BOOKMARK = -1

fun isChapterBookmark(b: BookmarkEntity): Boolean = b.paragraphIndex == CHAPTER_BOOKMARK

/** Newest first; bookmarks made at the same instant (a bulk add) follow chapter order, then paragraph, then insertion. */
fun sortBookmarks(list: List<BookmarkEntity>): List<BookmarkEntity> =
    list.sortedWith(
        compareByDescending<BookmarkEntity> { it.createdAt }
            .thenBy { it.chapterNumber }
            .thenBy { it.paragraphIndex }
            .thenBy { it.id }
    )

/**
 * What a bulk bookmark toggle does: when every selected chapter is already bookmarked
 * they all lose it, otherwise the ones missing it gain it. Returns (toAdd, toRemove).
 */
fun bookmarkTargets(
    selected: List<Chapter>,
    chapterBookmarked: Set<String>,
): Pair<List<Chapter>, List<Chapter>> {
    if (selected.isEmpty()) return emptyList<Chapter>() to emptyList()
    if (selected.all { it.id in chapterBookmarked }) return emptyList<Chapter>() to selected
    return selected.filter { it.id !in chapterBookmarked } to emptyList()
}
