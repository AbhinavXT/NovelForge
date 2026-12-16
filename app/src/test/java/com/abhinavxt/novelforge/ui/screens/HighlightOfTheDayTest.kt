package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.data.database.HighlightEntity
import com.abhinavxt.novelforge.data.database.HighlightWithBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HighlightOfTheDayTest {
    private fun hw(id: Long) = HighlightWithBook(
        HighlightEntity(id = id, novelId = "n", chapterId = "c", chapterNumber = 1, chapterTitle = "t",
            paragraphIndex = 0, startOffset = 0, endOffset = 1, selectedText = "h$id", createdAt = id),
        novelTitle = "T", chapterUrl = "u"
    )

    @Test
    fun emptyListGivesNull() = assertNull(highlightOfTheDay(emptyList(), 100))

    @Test
    fun sameDayIsStableAndNextDayChanges() {
        val list = listOf(hw(3), hw(2), hw(1))
        assertEquals(highlightOfTheDay(list, 20000), highlightOfTheDay(list, 20000))
        assertNotEquals(highlightOfTheDay(list, 20000), highlightOfTheDay(list, 20001))
    }

    @Test
    fun orderOfTheInputDoesNotMatter() {
        val (a, b, c) = listOf(hw(1), hw(2), hw(3)) // built once: entities stamp the current time
        assertEquals(highlightOfTheDay(listOf(a, b, c), 7), highlightOfTheDay(listOf(c, a, b), 7))
    }
}
