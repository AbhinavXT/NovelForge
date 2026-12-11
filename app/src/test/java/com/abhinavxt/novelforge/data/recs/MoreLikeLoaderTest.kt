package com.abhinavxt.novelforge.data.recs

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class MoreLikeLoaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun cand(id: String) = RecCandidate(id, "s", id, "a", "NOVEL", null, "", listOf("g"), listOf(RecHit("TAG", "x")))
    private fun loader() = MoreLikeLoader(CoroutineScope(SupervisorJob() + Dispatchers.IO), MoreLikeCache(tmp.newFolder()), ConcurrentHashMap())

    @Test fun `fresh cache entry is returned without a fetch and force refetches`() = runBlocking {
        val l = loader()
        val calls = AtomicInteger()
        suspend fun get(force: Boolean) = l.load("a", force) { calls.incrementAndGet(); listOf(cand("x${calls.get()}")) }
        assertEquals("x1", get(false).single().id)
        assertEquals("x1", get(false).single().id)
        assertEquals(1, calls.get())
        assertEquals("x2", get(true).single().id)
    }

    @Test fun `concurrent requests for one book share a single fetch`() = runBlocking {
        val l = loader()
        val calls = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val fetch: suspend ((List<RecCandidate>) -> Unit) -> List<RecCandidate> = { calls.incrementAndGet(); gate.await(); listOf(cand("x")) }
        val a = async(Dispatchers.IO) { l.load("a", true, fetch = fetch) }
        while (calls.get() == 0) delay(5)
        val b = async(Dispatchers.IO) { l.load("a", true, fetch = fetch) }
        delay(100)
        gate.complete(Unit)
        assertEquals(listOf(cand("x")), a.await())
        assertEquals(listOf(cand("x")), b.await())
        assertEquals(1, calls.get())
    }

    @Test fun `different books load independently`() = runBlocking {
        val l = loader()
        val calls = AtomicInteger()
        l.load("a", true) { calls.incrementAndGet(); emptyList() }
        l.load("b", true) { calls.incrementAndGet(); emptyList() }
        assertEquals(2, calls.get())
    }
}
