package com.abhinavxt.novelforge.worker

import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.widget.AppShortcuts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualRunTest {
    private fun novel(id: String, status: String = "") = NovelEntity(id = id, title = id, author = "", coverUrl = null, description = "", source = "", status = status, totalChapters = 0)

    @Test fun batchesChunkAndDedupe() {
        val ids = (1..450).map { "n$it" } + "n1"
        assertEquals(listOf(200, 200, 50), manualBatches(ids, 200).map { it.size })
    }

    @Test fun explicitIdsBypassSkipFilters() {
        val flags = UpdateFlags(skipCompleted = true, skipNotStarted = true, skipWithUnread = true)
        val novels = listOf(novel("a", "completed"), novel("b"), novel("c"))
        val explicit = titlesForRun(novels, setOf("a", "b"), emptySet(), mapOf("b" to 5), flags)
        assertEquals(listOf("a", "b"), explicit.map { it.id })
        assertTrue(titlesForRun(novels, null, emptySet(), emptyMap(), flags).isEmpty())
    }

    @Test fun notificationNamesNoHiddenTitles() {
        val (title, body) = updateNotificationText(listOf("Vis" to 2), 2, 5, listOf(false))
        assertEquals("7 new chapters across 3 novels", title)
        assertEquals("Vis — 2 new\n2 titles updated", body)
        val (t2, b2) = updateNotificationText(emptyList(), 1, 3, emptyList())
        assertEquals("3 new chapters across 1 novels", t2)
        assertEquals("1 title updated", b2)
    }

    @Test fun lockedShortcutLabelHasNoTitle() {
        assertEquals("Continue reading", AppShortcuts.continueLabel("Secret", true))
        assertFalse(AppShortcuts.continueLabel("Secret").contains("Continue reading"))
    }
}
