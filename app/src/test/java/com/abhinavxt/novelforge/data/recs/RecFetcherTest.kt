package com.abhinavxt.novelforge.data.recs

import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.server.KomgaApi
import com.abhinavxt.novelforge.data.server.ServerConfig
import com.abhinavxt.novelforge.data.server.ServerKind
import com.abhinavxt.novelforge.data.server.ServerSource
import com.abhinavxt.novelforge.data.source.BrowseFilters
import com.abhinavxt.novelforge.data.source.BrowseSource
import com.abhinavxt.novelforge.data.source.FilterOption
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.net.BrowserCheck
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class RecFetcherTest {
    private val day = 86_400_000L
    private val now = 1_000 * day

    /** Counts every call; [onCall] decides what a call does. */
    private class Fake(
        override val id: String,
        override val filters: BrowseFilters = BrowseFilters(
            tags = listOf(FilterOption("Fantasy", "fantasy")), orderBys = listOf(FilterOption("Latest Updates", "latest"))
        ),
        val onCall: suspend () -> List<NovelPreview> = { listOf(NovelPreview("$id-n", "New $id", "", null, "", id)) }
    ) : BrowseSource {
        val calls = AtomicInteger()
        val searches = mutableListOf<String>()
        override val name = id
        override val baseUrl = "https://$id.example"
        override val canBrowse = true
        private suspend fun hit(): List<NovelPreview> { calls.incrementAndGet(); return onCall() }
        override suspend fun search(query: String): List<NovelPreview> { synchronized(searches) { searches += query }; return hit() }
        override suspend fun getPopular(page: Int) = hit()
        override suspend fun getNovelDetails(novelUrl: String): Novel? { hit(); return null }
        override suspend fun getChapterContent(chapterUrl: String): String? = null
        override suspend fun browse(page: Int, category: String?, orderBy: String?, tag: String?) = hit()
    }

    private fun book(id: String, source: String, author: String = "Ann") = RecBook(
        id, listOf(source), "Title $id", author, "NOVEL", "COMPLETED", true, 10, 10, now, listOf("Fantasy")
    )

    private fun input(books: List<RecBook>, sources: List<Source>) = RecInput(
        books, emptyList(), emptySet(), emptyList(),
        sources.associate { it.id to RecSource(it.id, it.name) }, false, now
    )

    private fun run(
        sources: List<Source>, books: List<RecBook>, adult: Boolean = false, nsfw: Set<String> = emptySet(),
        maxCalls: Int = 60, perSource: Int = 8, timeout: Long = 15_000, concurrency: Int = 4
    ): Pair<RecFetcher, List<RecCandidate>> = runBlocking {
        val f = RecFetcher(
            sources, adult, { it in nsfw }, { false }, { "https://x/$it" },
            related = { s, _ -> s.getPopular(1) },
            timeoutMs = timeout, maxCalls = maxCalls, maxPerSource = perSource, concurrency = concurrency
        )
        val i = input(books, sources)
        f to f.collect(i, Recommender.profiles(i))
    }

    private val manyBooks get() = (1..5).map { book("b$it", "s1") }

    @Test fun `total budget is never exceeded`() {
        val s1 = Fake("s1"); val s2 = Fake("s2")
        val (f, _) = run(listOf(s1, s2), manyBooks + book("c", "s2", "Bob"), maxCalls = 7)
        assertTrue(f.requests <= 7)
        assertEquals(f.requests, s1.calls.get() + s2.calls.get())
    }

    @Test fun `per source cap holds`() {
        val s1 = Fake("s1")
        run(listOf(s1), manyBooks, perSource = 3)
        assertEquals(3, s1.calls.get())
    }

    @Test fun `default budget constants`() {
        assertEquals(60, RecFetcher.MAX_CALLS); assertEquals(8, RecFetcher.MAX_PER_SOURCE)
        assertEquals(4, RecFetcher.CONCURRENCY); assertEquals(15_000L, RecFetcher.CALL_TIMEOUT_MS)
        assertEquals(240_000L, RecFetcher.RUN_BUDGET_MS)
    }

    @Test fun `a timeout frees its slot`() {
        val slow = Fake("s1", onCall = { delay(60_000); emptyList() })
        val fast = Fake("s2")
        val t0 = System.currentTimeMillis()
        val (f, _) = run(listOf(slow, fast), listOf(book("a", "s1"), book("b", "s2", "Bob")), timeout = 100, concurrency = 1, perSource = 2)
        assertTrue("finished long before the slow call would", System.currentTimeMillis() - t0 < 20_000)
        assertTrue(fast.calls.get() > 0)
        assertTrue(f.stats(0).failed >= 1)
    }

    @Test fun `browser check source is skipped after its first hit`() {
        val cf = Fake("s1", onCall = { BrowserCheck.current()!!.hit = true; emptyList() })
        val (f, _) = run(listOf(cf), manyBooks)
        assertEquals(1, cf.calls.get())
        assertEquals(1, f.stats(0).browserCheck)
    }

    @Test fun `nsfw source is never called when adult sources are off`() {
        val adult = Fake("s1"); val ok = Fake("s2")
        run(listOf(adult, ok), listOf(book("a", "s1"), book("b", "s2", "Bob")), nsfw = setOf("s1"))
        assertEquals(0, adult.calls.get())
        assertTrue(ok.calls.get() > 0)
        val on = Fake("s1")
        run(listOf(on), listOf(book("a", "s1")), adult = true, nsfw = setOf("s1"))
        assertTrue(on.calls.get() > 0)
    }

    @Test fun `author search runs only on the author's own sources`() {
        val s1 = Fake("s1"); val s2 = Fake("s2")
        run(listOf(s1, s2), listOf(book("a", "s1", "Ann")))
        assertEquals(listOf("Ann"), s1.searches)
        assertTrue(s2.searches.isEmpty())
    }

    @Test fun `author results keep matching or blank authors only`() {
        val s1 = Fake("s1", onCall = {
            listOf(
                NovelPreview("m", "Match", "ann", null, "", "s1"), NovelPreview("o", "Other", "Zed", null, "", "s1"),
                NovelPreview("u", "Blank", "", null, "", "s1")
            )
        })
        val (_, c) = run(listOf(s1), listOf(book("a", "s1", "Ann")))
        val byAuthor = c.filter { cd -> cd.hits.any { it.kind == "AUTHOR" } }.map { it.id }
        assertTrue("m" in byAuthor && "u" in byAuthor && "o" !in byAuthor)
    }

    @Test fun `latest orderBy label matching`() {
        val withLatest = Fake("s1")
        val without = Fake("s2", filters = BrowseFilters(orderBys = listOf(FilterOption("Alphabetical", "az"))))
        val (_, c) = run(listOf(withLatest, without), listOf(book("a", "s1"), book("b", "s2", "Bob")))
        assertTrue(c.any { cd -> cd.hits.any { it.kind == "LATEST" && it.label == "s1" } })
        assertTrue(c.none { cd -> cd.hits.any { it.kind == "LATEST" && it.label == "s2" } })
    }

    @Test fun `komga and kavita servers are never called`() {
        val api = KomgaApi("https://komga.example", "srv-komga-1", "My Komga", "", { "k" })
        val server = ServerSource(ServerConfig("srv-komga-1", ServerKind.KOMGA, "My Komga", "https://komga.example"), api)
        val f = RecFetcher(listOf(server), true, { false }, { false }, { "https://x/$it" }, typeOf = { "NOVEL" }, timeoutMs = 500)
        val i = input(listOf(book("a", "srv-komga-1")), listOf(server))
        runBlocking { f.collect(i, Recommender.profiles(i)) }
        assertEquals(0, f.requests)
    }

    @Test fun `more like seeds on one book only, skips the library and the seed, caps at ten`() = runBlocking {
        val list = (1..15).map { NovelPreview("n$it", "New $it", "", null, "", "s1") } +
            listOf(NovelPreview("seed", "Title seed", "", null, "", "s1"), NovelPreview("lib", "Title lib", "", null, "", "s1"))
        val s1 = Fake("s1", onCall = { list })
        val seed = book("seed", "s1", "Ann"); val other = book("lib", "s1", "Bob")
        val f = RecFetcher(listOf(s1), false, { false }, { false }, { "https://x/$it" }, related = { s, _ -> s.getPopular(1) })
        val i = input(listOf(seed, other), listOf(s1))
        val out = f.moreLike(seed, i)
        assertEquals(10, out.size)
        assertTrue(out.none { it.candidate.id == "seed" || it.candidate.id == "lib" })
        assertEquals(listOf("Ann"), s1.searches)
    }

    @Test fun `more like drops other-source copies of a seed that is not in the library`() = runBlocking {
        val list = (1..3).map { NovelPreview("n$it", "New $it", "", null, "", "s1") } +
            NovelPreview("copy", "Title seed", "", null, "", "s1")
        val s1 = Fake("s1", onCall = { list })
        val seed = book("seed", "s1", "Ann")
        val f = RecFetcher(listOf(s1), false, { false }, { false }, { "https://x/$it" }, related = { s, _ -> s.getPopular(1) })
        val out = f.moreLike(seed, input(listOf(book("lib", "s1", "Bob")), listOf(s1)))
        assertTrue(out.isNotEmpty())
        assertTrue(out.none { it.candidate.id == "copy" })
    }

    @Test fun `fast source is reported while the slow one is pending, then the slow one times out without blocking`() = runBlocking {
        // Virtual time does not apply: call() runs on Dispatchers.IO. Ordering is asserted with flags instead of wall-clock bounds.
        val slowDone = java.util.concurrent.atomic.AtomicBoolean(false)
        val slow = Fake("s1", onCall = { delay(60_000); slowDone.set(true); listOf(NovelPreview("slow-n", "Slow", "", null, "", "s1")) })
        val fast = Fake("s2")
        val f = RecFetcher(listOf(slow, fast), false, { false }, { false }, { "https://x/$it" }, related = { s, _ -> s.getPopular(1) }, timeoutMs = 300)
        val i = input(listOf(book("a", "s1"), book("b", "s2", "Bob")), listOf(slow, fast))
        val pendingAtFirst = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        val emissions = java.util.Collections.synchronizedList(mutableListOf<Set<String>>())
        val out = f.collect(i, Recommender.profiles(i)) { c -> pendingAtFirst += !slowDone.get(); emissions += c.map { it.id }.toSet() }
        assertTrue(emissions.isNotEmpty() && pendingAtFirst.all { it })
        assertTrue("s2-n" in emissions.first() && "slow-n" !in emissions.first())
        val all = out.map { it.id }.toSet()
        assertTrue("slow source timed out, its answer is dropped", "slow-n" !in all && "s2-n" in all)
        assertTrue(emissions.all { all.containsAll(it) })
        assertEquals(all, emissions.maxByOrNull { it.size })
        assertTrue(f.stats(0).failed >= 1)
    }

    @Test fun `a failing progress callback does not stop the run`() = runBlocking {
        val s1 = Fake("s1"); val s2 = Fake("s2")
        val f = RecFetcher(listOf(s1, s2), false, { false }, { false }, { "https://x/$it" }, related = { s, _ -> s.getPopular(1) })
        val i = input(listOf(book("a", "s1"), book("b", "s2", "Bob")), listOf(s1, s2))
        val out = f.collect(i, Recommender.profiles(i)) { throw IllegalStateException("db") }
        assertTrue(out.any { it.id == "s1-n" } && out.any { it.id == "s2-n" })
    }

    /** Both sources return the same id with different titles, so first-seen metadata and insertion order matter. */
    private fun equivalence(concurrency: Int, slowFirst: Boolean): List<RecCandidate> = runBlocking {
        fun src(id: String, wait: Long) = Fake(id, onCall = {
            delay(wait)
            listOf(NovelPreview("dup", "Title $id", "", null, "", id), NovelPreview("$id-x", "X $id", "", null, "", id))
        })
        val s1 = src("s1", if (slowFirst) 40 else 1); val s2 = src("s2", if (slowFirst) 1 else 40)
        val books = (1..4).map { book("a$it", "s1") } + (1..4).map { book("b$it", "s2", "Bob") }
        val i = input(books, listOf(s1, s2))
        RecFetcher(listOf(s1, s2), false, { false }, { false }, { "https://x/$it" }, related = { s, _ -> s.getPopular(1) },
            maxCalls = 9, maxPerSource = 5, concurrency = concurrency).collect(i, Recommender.profiles(i))
    }

    @Test fun `concurrent run gives the same candidates as a sequential one when the budget binds`() {
        val sequential = equivalence(1, slowFirst = false)
        assertEquals(sequential, equivalence(8, slowFirst = true))
        assertEquals(sequential, equivalence(8, slowFirst = false))
    }

    @Test fun `more like reports partial ranked results`() = runBlocking {
        val s1 = Fake("s1", onCall = { (1..3).map { NovelPreview("n$it", "New $it", "", null, "", "s1") } })
        val f = RecFetcher(listOf(s1), false, { false }, { false }, { "https://x/$it" }, related = { s, _ -> s.getPopular(1) })
        val partials = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val out = f.moreLike(book("seed", "s1"), input(emptyList(), listOf(s1)), onPartial = { partials += it.size })
        assertTrue(partials.isNotEmpty() && partials.all { it <= out.size })
    }
}
