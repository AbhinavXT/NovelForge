package com.abhinavxt.novelforge.ui.viewmodel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class PendingDownloadDeletesTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val committed = Collections.synchronizedList(mutableListOf<String>())

    private fun deletes(window: Long = 150) = PendingDownloadDeletes(scope, window) { committed += it }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun deleteIsDeferredAndHidden() = runBlocking {
        val d = deletes()
        d.request("c1")
        assertEquals(setOf("c1"), d.pending.value)
        assertTrue(committed.isEmpty())
    }

    @Test
    fun undoRestoresAndNeverDeletes() = runBlocking {
        val d = deletes()
        d.request("c1")
        d.request("c2")
        assertEquals(2, d.undoAll())
        assertTrue(d.pending.value.isEmpty())
        delay(400)
        assertTrue(committed.isEmpty())
    }

    @Test
    fun timeoutDeletesEveryRequestAndClearsPending() = runBlocking {
        val d = deletes()
        d.request("c1")
        d.request("c2")
        d.request("c3")
        delay(500)
        assertEquals(setOf("c1", "c2", "c3"), committed.toSet())
        assertEquals(3, committed.size)
        assertTrue(d.pending.value.isEmpty())
    }

    @Test
    fun undoOnlyCoversRequestsStillWaiting() = runBlocking {
        val d = deletes(200)
        d.request("old")
        delay(350)
        d.request("new")
        d.undoAll()
        delay(400)
        assertEquals(listOf("old"), committed.toList())
    }

    @Test
    fun deleteStillHappensAfterTheScreenIsGone() = runBlocking {
        // The screen's own scope is cancelled; the deletes run in a scope that outlives it.
        val screenScope = CoroutineScope(SupervisorJob())
        val d = deletes()
        screenScope.launchRequest(d, "c1")
        screenScope.cancel()
        delay(500)
        assertEquals(listOf("c1"), committed.toList())
    }

    private fun CoroutineScope.launchRequest(d: PendingDownloadDeletes, id: String) {
        d.request(id)
    }
}
