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

    @Test
    fun aLaterRequestRestartsTheTimerForTheWholeBatch() = runBlocking {
        val d = deletes(300)
        d.request("a")
        delay(200)
        d.request("b")
        delay(200) // 400 ms after a, but only 200 after b: nothing may be deleted yet
        assertTrue(committed.isEmpty())
        assertEquals(setOf("a", "b"), d.pending.value)
        delay(400)
        assertEquals(setOf("a", "b"), committed.toSet())
    }

    @Test
    fun restoredChapterIsNeverDeleted() = runBlocking {
        val d = deletes()
        d.request("a")
        d.request("b")
        d.restore("a")
        assertEquals(setOf("b"), d.pending.value)
        delay(500)
        assertEquals(listOf("b"), committed.toList())
    }

    @Test
    fun aFailingDeleteDoesNotStopTheRestOrCrash() = runBlocking {
        val d = PendingDownloadDeletes(scope, 100) { id ->
            if (id == "bad") throw java.io.IOException("disk")
            committed += id
        }
        d.request("bad")
        d.request("good")
        delay(500)
        assertEquals(listOf("good"), committed.toList())
        assertTrue(d.pending.value.isEmpty())
    }

    @Test
    fun undoIsIgnoredForADeleteAlreadyRunning() = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val d = PendingDownloadDeletes(scope, 50) { id -> gate.await(); committed += id }
        d.request("a")
        delay(300) // a is committing, blocked on the gate
        assertEquals(0, d.undoAll())
        assertEquals(setOf("a"), d.pending.value)
        gate.complete(Unit)
        delay(200)
        assertEquals(listOf("a"), committed.toList())
        assertTrue(d.pending.value.isEmpty())
    }

    @Test
    fun undoOfferEndsWhenTheTimerRunsOutNotWhenTheDeletesFinish() = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val d = PendingDownloadDeletes(scope, 50) { id -> gate.await(); committed += id }
        d.request("a")
        d.request("b")
        assertEquals(2, d.undoable.value)
        delay(300) // a is committing; b waits behind it
        assertEquals(0, d.undoable.value)
        assertEquals(setOf("a", "b"), d.pending.value)
        gate.complete(Unit)
        delay(200)
        assertTrue(d.pending.value.isEmpty())
    }

    private fun CoroutineScope.launchRequest(d: PendingDownloadDeletes, id: String) {
        d.request(id)
    }
}
