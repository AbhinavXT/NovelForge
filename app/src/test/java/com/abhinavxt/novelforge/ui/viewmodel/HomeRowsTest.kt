package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.AudiobookEntity
import com.abhinavxt.novelforge.data.database.CompletedReadRow
import com.abhinavxt.novelforge.data.model.Novel
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeRowsTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_000 * day

    private fun book(id: String, at: Long) = ContinueReadingData(
        Novel(id, id, "", null, "", "s", "", emptyList()), 1, 10, "c", "u", lastReadAt = at
    )

    private fun audio(id: String, pos: Long, played: Long?, added: Long = 1) = AudiobookEntity(
        id = id, title = id, author = null, rootUri = id, isFolder = false, origin = "imported",
        trackUri = null, positionMs = pos, addedAt = added, lastPlayedAt = played
    )

    @Test
    fun audiobooksMergeByRecency_andSkipUnstarted() {
        val merged = mergeContinue(
            listOf(book("b1", 100), book("b2", 300)),
            listOf(audio("a1", 5, 200), audio("a2", 0, 999), audio("a3", 5, null, added = 400))
        )
        assertEquals(listOf("a3", "b2", "a1", "b1"), merged.map { it.novel.id })
        assertEquals(listOf("a3", "a1"), merged.mapNotNull { it.audiobookId })
    }

    @Test
    fun reread_cutoffIs60Days() {
        val rows = listOf(
            CompletedReadRow("old", false, now - 61 * day),
            CompletedReadRow("edge", false, now - 60 * day),
            CompletedReadRow("recent", false, now - 10 * day)
        )
        assertEquals(listOf("old"), selectReread(rows, now))
    }

    @Test
    fun reread_likedFirstThenOldest_capped() {
        val rows = (1..12).map { CompletedReadRow("n$it", it == 12, now - (100 + it) * day) }
        val ids = selectReread(rows, now)
        assertEquals(REREAD_MAX, ids.size)
        assertEquals("n12", ids[0])
        // unliked follow, oldest read first (n11 is the oldest of them)
        assertEquals(listOf("n11", "n10", "n9"), ids.subList(1, 4))
    }
}
