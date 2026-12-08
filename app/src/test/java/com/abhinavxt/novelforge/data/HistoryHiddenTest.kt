package com.abhinavxt.novelforge.data

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryHiddenTest {
    private fun row(id: String, at: Long) = ComicHistoryRow(id, id, null, "c", "u", 1, null, 1, at)

    @Test
    fun sortsNewestFirst() {
        val out = visibleHistory(listOf(row("a", 1), row("b", 3), row("c", 2)), emptyMap())
        assertEquals(listOf("b", "c", "a"), out.map { it.novelId })
    }

    @Test
    fun hiddenRowStaysHiddenUntilReadAgain() {
        val hidden = mapOf("a" to 5L)
        assertEquals(emptyList<String>(), visibleHistory(listOf(row("a", 5)), hidden).map { it.novelId })
        assertEquals(emptyList<String>(), visibleHistory(listOf(row("a", 4)), hidden).map { it.novelId })
        assertEquals(listOf("a"), visibleHistory(listOf(row("a", 6)), hidden).map { it.novelId })
    }

    @Test
    fun neverOpenedRowsAreLeftOut() {
        val out = visibleHistory(listOf(row("a", 0), row("b", 2)), emptyMap())
        assertEquals(listOf("b"), out.map { it.novelId })
    }

    @Test
    fun hidingOneSeriesLeavesOthers() {
        val out = visibleHistory(listOf(row("a", 5), row("b", 2)), mapOf("a" to 5L))
        assertEquals(listOf("b"), out.map { it.novelId })
    }
}
