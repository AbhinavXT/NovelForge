package com.abhinavxt.novelforge.data.recs

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class MoreLikeLoaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun cand(id: String) = RecCandidate(id, "s", id, "a", "NOVEL", null, "", listOf("g"), listOf(RecHit("TAG", "x")))
    private val running = ConcurrentHashMap<String, MoreLikeLoader.Load>()
    private fun loader(scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) = MoreLikeLoader(MoreLikeCache(tmp.newFolder()), scope, running)
    private suspend fun spin(c: () -> Boolean) { while (!c()) delay(5) }

    @Test fun `concurrent requests share one fetch and joiners get the partials`() = runBlocking {
        val l = loader()
        val calls = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val joinerSaw = java.util.Collections.synchronizedList(mutableListOf<List<RecCandidate>>())
        val fetch: suspend ((List<RecCandidate>) -> Unit) -> List<RecCandidate> = { part ->
            calls.incrementAndGet(); part(listOf(cand("p"))); gate.await(); listOf(cand("x"))
        }
        val a = async(Dispatchers.IO) { l.load("a", fetch = fetch) }
        spin { calls.get() == 1 }
        val b = async(Dispatchers.IO) { l.load("a", onPartial = { joinerSaw += it }, fetch = fetch) }
        spin { joinerSaw.isNotEmpty() }
        gate.complete(Unit)
        assertEquals(listOf(cand("x")), a.await())
        assertEquals(listOf(cand("x")), b.await())
        assertEquals(1, calls.get())
        assertEquals(listOf(cand("p")), joinerSaw.first())
    }

    @Test fun `a different variant does not join`() = runBlocking {
        val l = loader()
        val calls = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val f: suspend ((List<RecCandidate>) -> Unit) -> List<RecCandidate> = { calls.incrementAndGet(); gate.await(); emptyList() }
        val a = async(Dispatchers.IO) { l.load("a", "en", fetch = f) }
        val b = async(Dispatchers.IO) { l.load("a", "fr", fetch = f) }
        spin { calls.get() == 2 }
        gate.complete(Unit); a.await(); b.await(); Unit
    }

    @Test fun `cancelling the load removes the entry and a later call refetches`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val started = CompletableDeferred<Unit>()
        val first = async(Dispatchers.IO) {
            try { loader(scope).load("a") { started.complete(Unit); delay(60_000); emptyList() }; false } catch (e: kotlinx.coroutines.CancellationException) { true }
        }
        started.await()
        scope.cancel()
        assertTrue(first.await())
        spin { running.isEmpty() }
        assertEquals(listOf(cand("again")), loader().load("a") { listOf(cand("again")) })
    }

    @Test fun `a failing fetch reaches its callers, frees the entry and leaves other books alone`() = runBlocking {
        val l = loader()
        try { l.load("a") { throw IllegalStateException("boom") }; fail() } catch (e: IllegalStateException) { }
        spin { running.isEmpty() }
        assertEquals(listOf(cand("b")), l.load("b") { listOf(cand("b")) })
        assertEquals(listOf(cand("a2")), l.load("a") { listOf(cand("a2")) })
    }

    @Test fun `a failing partial callback is harmless`() = runBlocking {
        val l = loader()
        val out = l.load("a", onPartial = { throw IllegalStateException("ui") }) { part -> part(listOf(cand("p"))); delay(100); listOf(cand("x")) }
        assertEquals(listOf(cand("x")), out)
    }
}
