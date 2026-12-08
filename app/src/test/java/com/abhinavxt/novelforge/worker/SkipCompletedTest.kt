package com.abhinavxt.novelforge.worker

import com.abhinavxt.novelforge.data.database.NovelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipCompletedTest {
    private fun novel(id: String, status: String) = NovelEntity(
        id = id, title = id, author = "", coverUrl = null, description = "", status = status, source = "s", totalChapters = 0
    )

    @Test
    fun completedStatusMatchesVariants() {
        listOf("Completed", " complete ", "FINISHED", "Ended").forEach { assertTrue(it, isCompletedStatus(it)) }
        listOf("Ongoing", "Hiatus", "").forEach { assertFalse(it, isCompletedStatus(it)) }
        assertFalse(isCompletedStatus(null))
    }

    @Test
    fun filterHonoursSetting() {
        val list = listOf(novel("a", "Ongoing"), novel("b", "Completed"))
        assertEquals(listOf("a"), novelsToCheck(list, true).map { it.id })
        assertEquals(listOf("a", "b"), novelsToCheck(list, false).map { it.id })
    }
}
