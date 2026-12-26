package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.source.PageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class HostLimitedImageHttpTest {
    private val inFlight = ConcurrentHashMap<String, AtomicInteger>()
    private val peak = ConcurrentHashMap<String, AtomicInteger>()

    private fun stub(fail: Boolean = false) = ImageHttp { req, _, _ ->
        val host = req.url.substringAfter("//").substringBefore("/")
        val n = inFlight.getOrPut(host) { AtomicInteger() }.incrementAndGet()
        peak.getOrPut(host) { AtomicInteger() }.accumulateAndGet(n) { a, b -> maxOf(a, b) }
        try {
            delay(30)
            if (fail) throw IOException("boom")
            ImageResult(200)
        } finally {
            inFlight[host]!!.decrementAndGet()
        }
    }

    private fun req(url: String) = PageRequest(url)

    @Test fun capsConcurrencyPerHost(): Unit = runBlocking {
        val http = HostLimitedImageHttp(stub())
        (1..12).map { async(Dispatchers.Default) { http.fetch(req("https://a.example/$it.jpg"), File("x"), 1) } }.awaitAll()
        assertTrue(peak["a.example"]!!.get() in 2..4)
    }

    @Test fun hostsAreIndependent(): Unit = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val http = HostLimitedImageHttp({ r, _, _ -> if (r.url.contains("slow")) gate.await(); ImageResult(200) }, permits = 1)
        val blocker = async(Dispatchers.Default) { http.fetch(req("https://slow.example/1"), File("x"), 1) }
        val waiter = async(Dispatchers.Default) { http.fetch(req("https://slow.example/2"), File("x"), 1) }
        delay(50)
        // other host completes while slow.example is saturated and has a waiter
        assertEquals(200, kotlinx.coroutines.withTimeout(2000) { http.fetch(req("https://fast.example/1"), File("x"), 1) }.status)
        gate.complete(Unit)
        blocker.await(); waiter.await()
    }

    @Test fun errorReleasesPermit(): Unit = runBlocking {
        val http = HostLimitedImageHttp(stub(fail = true), permits = 1)
        repeat(3) {
            try { http.fetch(req("https://c.example/p.jpg"), File("x"), 1); throw AssertionError("expected") } catch (_: IOException) {}
        }
    }

    @Test fun capIsSharedAcrossInstances(): Unit = runBlocking {
        val stub = stub()
        (1..12).map { i ->
            val http = HostLimitedImageHttp(stub) // a new instance per call, like separate downloaders
            async(Dispatchers.Default) { http.fetch(req("https://shared.example/$i.jpg"), File("x"), 1) }
        }.awaitAll()
        assertTrue(peak["shared.example"]!!.get() <= HostLimitedImageHttp.DEFAULT_PER_HOST)
    }

    @Test fun urgentRequestOvertakesQueuedOnes(): Unit = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val order = java.util.concurrent.CopyOnWriteArrayList<String>()
        val http = HostLimitedImageHttp({ r, _, _ ->
            order += r.url.substringAfterLast('/')
            if (r.url.endsWith("first")) gate.await()
            ImageResult(200)
        }, permits = 1)
        fun go(name: String, urgent: Boolean) = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            kotlinx.coroutines.withContext(PagePriority { urgent }) { http.fetch(req("https://p.example/$name"), File("x"), 1) }
        }
        val all = listOf(go("first", false), go("download1", false), go("download2", false), go("reader", true))
        gate.complete(Unit)
        all.awaitAll()
        assertEquals(listOf("first", "reader", "download1", "download2"), order.toList())
    }

    @Test fun cancelledWaiterDoesNotLeakThePermit(): Unit = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val http = HostLimitedImageHttp({ r, _, _ -> if (r.url.endsWith("1")) gate.await(); ImageResult(200) }, permits = 1)
        fun go(n: Int, then: () -> Unit = {}) = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            http.fetch(req("https://q.example/$n"), File("x"), 1)
            then()
        }
        var late: kotlinx.coroutines.Job? = null
        // The holder cancels "late" right after handing it the permit, before it can run.
        val holder = go(1) { late!!.cancel() }
        val waiting = go(2)
        late = go(3)
        waiting.cancel() // cancelled while still queued
        gate.complete(Unit)
        holder.await()
        late.join()
        assertEquals(200, kotlinx.coroutines.withTimeout(2000) { http.fetch(req("https://q.example/4"), File("x"), 1) }.status)
    }

    /** Requests that stay in flight until their own gate is opened, to watch the shared cap change. */
    private class Held {
        val started = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val gates = (0..9).map { kotlinx.coroutines.CompletableDeferred<Unit>() }
        val http = HostLimitedImageHttp({ r, _, _ ->
            val n = r.url.substringAfterLast('/').toInt()
            started += n
            gates[n].await()
            ImageResult(200)
        })
    }

    private fun kotlinx.coroutines.CoroutineScope.go(held: Held, host: String, n: Int) =
        async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            held.http.fetch(PageRequest("https://$host/$n"), File("x"), 1)
        }

    @Test fun raisingTheCapWakesWaiters(): Unit = runBlocking {
        try {
            HostLimitedImageHttp.cap = 2
            val held = Held()
            val all = (0..5).map { go(held, "raise.example", it) }
            delay(50)
            assertEquals(listOf(0, 1), held.started.toList())
            HostLimitedImageHttp.cap = 5
            delay(50)
            assertEquals(listOf(0, 1, 2, 3, 4), held.started.toList())
            held.gates.forEach { it.complete(Unit) }
            kotlinx.coroutines.withTimeout(2000) { all.awaitAll() }
        } finally {
            HostLimitedImageHttp.cap = HostLimitedImageHttp.DEFAULT_PER_HOST
        }
    }

    @Test fun loweringTheCapHoldsNewRequestsUntilUnderIt(): Unit = runBlocking {
        try {
            HostLimitedImageHttp.cap = 3
            val held = Held()
            val all = (0..4).map { go(held, "lower.example", it) }
            delay(50)
            HostLimitedImageHttp.cap = 1
            held.gates[0].complete(Unit)
            held.gates[1].complete(Unit)
            delay(50)
            assertEquals(listOf(0, 1, 2), held.started.toList()) // one is still held, which is the whole cap
            held.gates[2].complete(Unit)
            delay(50)
            assertEquals(listOf(0, 1, 2, 3), held.started.toList())
            held.gates.forEach { it.complete(Unit) }
            kotlinx.coroutines.withTimeout(2000) { all.awaitAll() }
            assertEquals(listOf(0, 1, 2, 3, 4), held.started.toList())
        } finally {
            HostLimitedImageHttp.cap = HostLimitedImageHttp.DEFAULT_PER_HOST
        }
    }

    @Test fun shrinkRunsAfterTheHostPermitIsReleased(): Unit = runBlocking {
        val file = File.createTempFile("page", ".jpg")
        val release = java.util.concurrent.CountDownLatch(1)
        val shrinking = kotlinx.coroutines.CompletableDeferred<Unit>()
        val limited = HostLimitedImageHttp({ _, _, _ -> ImageResult(200) }, permits = 1)
        val slow = ShrinkingImageHttp(limited) { shrinking.complete(Unit); release.await() }
        try {
            val first = async(Dispatchers.Default) { slow.fetch(req("https://shrink.example/1"), file, 1) }
            shrinking.await()
            kotlinx.coroutines.withTimeout(2000) { limited.fetch(req("https://shrink.example/2"), file, 1) }
            release.countDown()
            first.await()
        } finally {
            release.countDown()
            file.delete()
        }
    }
}
