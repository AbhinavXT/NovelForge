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
        assertTrue(peak["shared.example"]!!.get() <= HostLimitedImageHttp.MAX_PER_HOST)
    }
}
