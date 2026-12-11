package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.net.BrowserCheck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class GlobalSearcherTest {

    private class FakeSource(override val id: String, val behaviour: suspend (String) -> List<NovelPreview>) : Source {
        override val name: String = id.uppercase()
        override val baseUrl: String = "https://$id.example"
        override suspend fun search(query: String): List<NovelPreview> = behaviour(query)
        override suspend fun getPopular(page: Int): List<NovelPreview> = emptyList()
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? = null
    }

    private fun novel(source: String, n: Int = 1) = NovelPreview("$source-$n", "Title $n", "", null, "", source)

    private fun after(ms: Long, vararg ids: String = arrayOf("x")): suspend (String) -> List<NovelPreview> = {
        delay(ms)
        ids.map { novel(it) }
    }

    private fun searcher(maxConcurrent: Int = 8, timeoutMs: Long = 10_000) =
        GlobalSearcher(maxConcurrent, timeoutMs, Dispatchers.Default) { source, q -> source.search(q) }

    private fun elapsed(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1_000_000
    }

    @Test
    fun resultsStreamInOrderOfArrival() = runBlocking {
        val sources = listOf(
            FakeSource("a", after(600)),
            FakeSource("b", after(100)),
            FakeSource("c", after(350)),
        )
        val start = System.nanoTime()
        val arrivals = mutableListOf<Pair<String, Long>>()
        searcher().search(sources, "q").collect { arrivals += it.sourceId to (System.nanoTime() - start) / 1_000_000 }

        assertEquals(listOf("b", "c", "a"), arrivals.map { it.first })
        // The first group is handed over as soon as its source answers, not when all are done.
        assertTrue("first arrived at ${arrivals[0].second}ms", arrivals[0].second < 450)
    }

    @Test
    fun hangingSourceTimesOutWithoutBlockingOthers() = runBlocking {
        val sources = listOf(
            // Ignores cancellation, like a blocking socket read.
            FakeSource("hang") { withContext(NonCancellable) { delay(5_000) }; emptyList() },
            FakeSource("fast", after(50, "f")),
            FakeSource("slow", after(200, "s")),
        )
        val results = mutableListOf<SourceSearchResult>()
        val ms = elapsed { runBlocking { searcher(timeoutMs = 500).search(sources, "q").toList(results) } }

        assertEquals(listOf("fast", "slow", "hang"), results.map { it.sourceId })
        assertEquals(SourceSearchStatus.TimedOut, results.last().status)
        assertTrue("finished in ${ms}ms", ms < 1_500)
    }

    @Test
    fun blockingThreadIsAbandonedAtTheTimeout() = runBlocking {
        val sources = listOf(
            FakeSource("blocked") { runInterruptible(Dispatchers.IO) { uninterruptibleSleep(3_000) }; emptyList() },
            FakeSource("ok", after(20, "ok")),
        )
        val searcher = GlobalSearcher(8, 300, Dispatchers.IO) { source, q -> source.search(q) }
        var results: List<SourceSearchResult> = emptyList()
        val ms = elapsed { runBlocking { results = searcher.search(sources, "q").toList() } }

        assertEquals(SourceSearchStatus.TimedOut, results.single { it.sourceId == "blocked" }.status)
        assertTrue(results.single { it.sourceId == "ok" }.status is SourceSearchStatus.Found)
        assertTrue("finished in ${ms}ms", ms < 1_500)
    }

    @Test
    fun timedOutSourceFreesItsSlot() = runBlocking {
        val sources = listOf(
            FakeSource("hang") { withContext(NonCancellable) { delay(5_000) }; emptyList() },
            FakeSource("next", after(50, "n")),
        )
        val results = mutableListOf<SourceSearchResult>()
        val ms = elapsed { runBlocking { searcher(maxConcurrent = 1, timeoutMs = 300).search(sources, "q").toList(results) } }

        assertEquals(listOf("hang", "next"), results.map { it.sourceId })
        assertTrue("finished in ${ms}ms", ms < 1_500)
    }

    @Test
    fun concurrencyIsCapped() = runBlocking {
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val sources = (1..6).map { i ->
            FakeSource("s$i") {
                peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                try { delay(100) } finally { running.decrementAndGet() }
                listOf(novel("s$i"))
            }
        }
        val results = searcher(maxConcurrent = 2).search(sources, "q").toList()

        assertEquals(6, results.size)
        assertEquals(2, peak.get())
    }

    @Test
    fun failuresAndEmptyResultsAreReported() = runBlocking {
        val sources = listOf(
            FakeSource("down") { throw IOException("Unable to resolve host \"down.example\": No address") },
            FakeSource("none") { emptyList() },
            FakeSource("own-cancel") { withTimeout(10) { delay(1_000) }; emptyList() },
        )
        val byId = searcher().search(sources, "q").toList().associateBy { it.sourceId }

        assertEquals(
            SourceSearchStatus.Failed("Couldn't reach down.example. Check your connection."),
            byId.getValue("down").status
        )
        assertEquals(SourceSearchStatus.Empty, byId.getValue("none").status)
        // A source's own timeout is its failure, not a cancellation of the whole search.
        assertTrue(byId.getValue("own-cancel").status is SourceSearchStatus.Failed)
    }

    @Test
    fun cloudflareChallengeIsReportedNotWaitedFor() = runBlocking {
        val seen = ConcurrentHashMap<String, Boolean>()
        val sources = listOf(
            FakeSource("cf") {
                // What OkHttpPluginHttp + CloudflareInterceptor do on a challenge: mark the probe, return the page.
                seen["cf"] = BrowserCheck.current() != null
                BrowserCheck.current()!!.hit = true
                throw IOException("HTTP 403")
            },
            FakeSource("cf-results") {
                BrowserCheck.current()!!.hit = true
                listOf(novel("cf-results"))
            },
        )
        val byId = searcher().search(sources, "q").toList().associateBy { it.sourceId }

        assertEquals(true, seen["cf"])
        assertEquals(SourceSearchStatus.NeedsBrowserCheck, byId.getValue("cf").status)
        // Results win over the challenge flag.
        assertTrue(byId.getValue("cf-results").status is SourceSearchStatus.Found)
        assertNull(BrowserCheck.current())
    }

    @Test
    fun cancellingTheCollectorCancelsSourcesStillRunning() = runBlocking {
        val cancelled = Collections.synchronizedSet(mutableSetOf<String>())
        val firstDone = CompletableDeferred<Unit>()
        val sources = listOf(FakeSource("quick", after(20, "q"))) + (1..3).map { i ->
            FakeSource("long$i") {
                try { delay(5_000) } catch (e: CancellationException) { cancelled += "long$i"; throw e }
                emptyList()
            }
        }
        val job = launch {
            searcher().search(sources, "q").collect { firstDone.complete(Unit) }
        }
        firstDone.await()
        val ms = elapsed { runBlocking { job.cancel(); job.join() } }
        delay(100)

        assertEquals(setOf("long1", "long2", "long3"), cancelled.toSet())
        assertTrue("cancel took ${ms}ms", ms < 500)
    }

    @Test
    fun newQueryReplacesTheOldSearch() = runBlocking {
        val queriesCancelled = Collections.synchronizedList(mutableListOf<String>())
        val source = FakeSource("s") { q ->
            try { delay(if (q == "old") 5_000 else 20) } catch (e: CancellationException) { queriesCancelled += q; throw e }
            listOf(novel(q))
        }
        val searcher = searcher()
        val old = launch { searcher.search(listOf(source), "old").collect { } }
        delay(50)
        old.cancel() // what SearchViewModel does with searchJob when the query changes
        val fresh = searcher.search(listOf(source), "new").first()

        old.join()
        assertEquals(listOf("old"), queriesCancelled.toList())
        assertEquals("new-1", (fresh.status as SourceSearchStatus.Found).novels.single().id)
    }

    @Test
    fun searchOneAppliesTheSameTimeout() = runBlocking {
        val source = FakeSource("hang") { withContext(NonCancellable) { delay(2_000) }; emptyList() }
        val ms = elapsed { runBlocking { assertEquals(SourceSearchStatus.TimedOut, searcher(timeoutMs = 200).searchOne(source, "q").status) } }
        assertTrue("took ${ms}ms", ms < 1_000)
    }

    @Test
    fun searchOneWithoutProbeLetsTheSourceSolveInTheForeground() = runBlocking {
        var probeSeen: Boolean? = null
        val source = FakeSource("cf") { probeSeen = BrowserCheck.current() != null; listOf(novel("cf")) }
        val r = searcher().searchOne(source, "q", probe = false)
        assertEquals(false, probeSeen)
        assertTrue(r.status is SourceSearchStatus.Found)
    }

    @Test
    fun displayStatePutsPinnedFirstAndKeepsArrivalOrder() {
        val results = listOf(
            SourceSearchResult("pending", "Pending", SourceSearchStatus.Searching),
            SourceSearchResult("b", "B", SourceSearchStatus.Found(listOf(novel("b")))),
            SourceSearchResult("e", "E", SourceSearchStatus.Empty),
            SourceSearchResult("t", "T", SourceSearchStatus.TimedOut),
            SourceSearchResult("a", "A", SourceSearchStatus.Found(listOf(novel("a")))),
            SourceSearchResult("p", "P", SourceSearchStatus.Found(listOf(novel("p")))),
            SourceSearchResult("cf", "CF", SourceSearchStatus.NeedsBrowserCheck),
            SourceSearchResult("f", "F", SourceSearchStatus.Failed("The site returned an error (500).")),
        )
        val state = buildGlobalState(results, pinnedIds = setOf("p"))

        assertEquals(listOf("p", "b", "a"), state.groups.map { it.sourceId })
        assertEquals(1, state.searching)
        assertEquals(8, state.total)
        assertEquals(1, state.emptyCount)
        assertEquals(listOf("t", "cf", "f"), state.problems.map { it.sourceId })
        assertEquals(listOf(false, true, false), state.problems.map { it.needsBrowser })
        assertEquals("The site returned an error (500).", state.problems.last().message)
    }

    private fun uninterruptibleSleep(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            try { Thread.sleep(10) } catch (_: InterruptedException) { /* like a socket read: ignore */ }
        }
    }

    @Test
    fun aRetryThatIsStillChallengedStaysNeedsBrowserCheck() = runBlocking {
        com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.forgetFailures()
        val client = okhttp3.OkHttpClient.Builder()
            .addInterceptor(com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor(solver = { _, _ -> false }))
            .addInterceptor(okhttp3.Interceptor { chain ->
                okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(403).message("").header("Server", "cloudflare")
                    .body("<title>Just a moment...</title> challenge-platform".toResponseBody("text/html".toMediaType())).build()
            }).build()
        // Like a plugin: the challenge page is a normal response and the search comes back empty.
        val searcher = GlobalSearcher(2, 1_000, Dispatchers.Default) { source, _ ->
            client.newCall(okhttp3.Request.Builder().url(source.baseUrl).build()).execute().close()
            emptyList()
        }
        val result = searcher.searchOne(FakeSource("retry") { emptyList() }, "q", probe = false)
        assertEquals(SourceSearchStatus.NeedsBrowserCheck, result.status)
    }
}

class GlobalSearchSupportTest {

    @Test
    fun `a low-memory device runs fewer sources at once`() {
        assertEquals(8, globalSearchConcurrency(lowRamDevice = true))
        assertEquals(24, globalSearchConcurrency(lowRamDevice = false))
    }

    /** The ViewModel's rule: a result is shown only if its search is still the current one. */
    @Test
    fun `results of a previous query are dropped once a new query starts`() = runBlocking {
        val generation = SearchGeneration()
        val shown = Collections.synchronizedList(mutableListOf<String>())
        val release = CompletableDeferred<Unit>()
        val searcher = GlobalSearcher(2, 10_000, Dispatchers.Default) { source, q ->
            if (q == "old") release.await()
            listOf(NovelPreview("${source.id}-$q", q, "", null, "", source.id))
        }
        fun source(id: String) = object : Source {
            override val id = id
            override val name = id
            override val baseUrl = "https://$id.example"
            override suspend fun search(query: String) = emptyList<NovelPreview>()
            override suspend fun getPopular(page: Int) = emptyList<NovelPreview>()
            override suspend fun getNovelDetails(novelUrl: String): Novel? = null
            override suspend fun getChapterContent(chapterUrl: String): String? = null
        }
        val sources = listOf(source("a"), source("b"))
        suspend fun run(query: String) {
            val gen = generation.begin()
            searcher.search(sources, query).collect { r ->
                if (generation.isCurrent(gen)) shown += "$query:${r.sourceId}"
            }
        }
        val first = launch(Dispatchers.Default) { run("old") }
        delay(100)
        run("new")            // starts while "old" is still waiting
        release.complete(Unit)
        first.join()

        assertEquals(setOf("new:a", "new:b"), shown.toSet())
        assertEquals(2, shown.size)
    }

}
