package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterOrderTest {
    private fun ch(id: String, n: Int) = Chapter(id, n, "t$id", "u$id")
    private val list = listOf(ch("a", 3), ch("b", 0), ch("c", 3), ch("d", 1))

    private fun ids(l: List<Chapter>) = l.map { it.id }

    @Test fun sourceKeepsOrder() = assertEquals(listOf("a", "b", "c", "d"), ids(orderChapters(list, ChapterSortMode.SOURCE, false)))
    @Test fun sourceDescendingReverses() = assertEquals(listOf("d", "c", "b", "a"), ids(orderChapters(list, ChapterSortMode.SOURCE, true)))
    @Test fun numberTiesKeepSourceOrder() = assertEquals(listOf("b", "d", "a", "c"), ids(orderChapters(list, ChapterSortMode.NUMBER, false)))
    @Test fun numberDescending() = assertEquals(listOf("c", "a", "d", "b"), ids(orderChapters(list, ChapterSortMode.NUMBER, true)))
}

class ChapterOrderDecimalTest {
    private fun ch(id: String, n: Int, num: Double? = null, date: Long? = null) =
        Chapter(id, n, "t$id", "u$id", chapterNumber = num, uploadDate = date)

    private fun ids(l: List<Chapter>) = l.map { it.id }

    @Test fun numberSortsDecimalsBetweenWholes() {
        val l = listOf(ch("a", 1, 1.0), ch("c", 2, 2.0), ch("b", 3, 1.5))
        assertEquals(listOf("a", "b", "c"), ids(orderChapters(l, ChapterSortMode.NUMBER, false)))
    }

    @Test fun numberFallsBackToOrdinalWhenNoDeclaredNumber() {
        val l = listOf(ch("a", 3), ch("b", 1), ch("c", 2, 1.5))
        assertEquals(listOf("b", "c", "a"), ids(orderChapters(l, ChapterSortMode.NUMBER, false)))
    }

    @Test fun dateNullsFirstThenAscendingTieBySourcePosition() {
        val l = listOf(ch("a", 1, date = 500), ch("b", 2), ch("c", 3, date = 100), ch("d", 4, date = 500), ch("e", 5))
        assertEquals(listOf("b", "e", "c", "a", "d"), ids(orderChapters(l, ChapterSortMode.DATE, false)))
        assertEquals(listOf("d", "a", "c", "e", "b"), ids(orderChapters(l, ChapterSortMode.DATE, true)))
    }

    @Test fun displayNumber() {
        assertEquals("1", ch("a", 5, 1.0).displayNumber())
        assertEquals("1.5", ch("a", 5, 1.5).displayNumber())
        assertEquals("12", ch("a", 12, null).displayNumber())
        assertEquals("100", ch("a", 1, 100.0).displayNumber())
    }
}
