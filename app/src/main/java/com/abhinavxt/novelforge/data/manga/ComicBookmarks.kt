package com.abhinavxt.novelforge.data.manga

/**
 * Page bookmarks for comics reuse the bookmarks table: paragraphIndex holds the 0-based page
 * index and textSnippet holds "Page N" (1-based).
 */
fun comicBookmarkSnippet(pageIndex: Int): String = "Page ${pageIndex + 1}"

/** Detail-screen label, for example "Ch. 12 · Page 5". */
fun comicBookmarkLabel(chapterNumber: Int, pageIndex: Int): String =
    "Ch. $chapterNumber · ${comicBookmarkSnippet(pageIndex)}"
