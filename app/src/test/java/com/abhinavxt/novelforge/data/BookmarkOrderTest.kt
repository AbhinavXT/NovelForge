package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.database.BookmarkEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class BookmarkOrderTest {
    private fun b(id: Long, ch: Int, para: Int, at: Long) = BookmarkEntity(
        id = id, novelId = "n", chapterId = "c$ch", chapterUrl = "u", chapterNumber = ch,
        chapterTitle = "t", paragraphIndex = para, textSnippet = "", createdAt = at
    )

    @Test fun newestFirst() {
        assertEquals(listOf(2L, 1L), sortBookmarks(listOf(b(1, 1, -1, 10), b(2, 1, -1, 20))).map { it.id })
    }

    @Test fun ties_followChapterThenParagraphThenId() {
        val list = listOf(b(9, 9, -1, 5), b(5, 5, -1, 5), b(7, 7, -1, 5), b(8, 8, -1, 5), b(6, 6, -1, 5), b(10, 6, 3, 5))
        assertEquals(listOf(5L, 6L, 10L, 7L, 8L, 9L), sortBookmarks(list).map { it.id })
    }
}
