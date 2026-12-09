package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.UpdateErrorEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateErrorsTest {
    private fun e(id: String, title: String, msg: String) = UpdateErrorEntity(id, title, msg, 0L)

    @Test fun groupsByMessageBiggestFirstTitlesSorted() {
        val g = groupUpdateErrors(listOf(
            e("1", "b", "Timeout"), e("2", "A", "Blocked"), e("3", "a", "Timeout"), e("4", "c", "Timeout")
        ))
        assertEquals(listOf("Timeout", "Blocked"), g.map { it.message })
        assertEquals(listOf("a", "b", "c"), g[0].items.map { it.novelTitle })
    }

    @Test fun blankMessageBecomesUnknown() {
        assertEquals("Unknown error", groupUpdateErrors(listOf(e("1", "a", "  "))).single().message)
    }

    @Test fun emptyGivesNoGroups() = assertEquals(emptyList<UpdateErrorGroup>(), groupUpdateErrors(emptyList()))

    @Test fun retryBatchesChunkAndDedupe() {
        val ids = (1..450).map { "n$it" } + "n1"
        assertEquals(listOf(200, 200, 50), retryBatches(ids).map { it.size })
    }
}
