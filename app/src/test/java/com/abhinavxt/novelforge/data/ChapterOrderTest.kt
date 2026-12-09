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
