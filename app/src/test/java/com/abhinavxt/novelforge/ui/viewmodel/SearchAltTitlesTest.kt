package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.model.NovelPreview
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchAltTitlesTest {
    private fun p(id: String, title: String, author: String = "") = NovelPreview(id, title, author, null, "", "")

    @Test
    fun noLookupWhenCatalogsAreOff() = runBlocking {
        var calls = 0
        val lookup = AltTitleLookup(enabled = { false }, lookup = { _, _ -> calls++; listOf("x") })
        assertTrue(lookup.titles("Solo Leveling", comic = true).isEmpty())
        assertEquals(0, calls)
    }

    @Test
    fun lookupWhenOnIsCappedAndFailureIsEmpty() = runBlocking {
        val on = AltTitleLookup(enabled = { true }, lookup = { _, _ -> listOf("a", "b", "c", "d") })
        assertEquals(listOf("a", "b", "c"), on.titles("q", false))
        val bad = AltTitleLookup(enabled = { true }, lookup = { _, _ -> throw java.io.IOException("x") })
        assertTrue(bad.titles("q", false).isEmpty())
    }

    @Test
    fun alternativeTitleResultsJoinTheMainGroup() {
        val main = SourceResults("A", "a", listOf(p("a1", "Ore dake Level Up na Ken")))
        val alt = SourceResults("B", "b", listOf(p("b1", "Solo Leveling")))
        val aliases = aliasMap("Ore dake Level Up na Ken", listOf("Solo Leveling"))
        val merged = buildTitleGroups(listOf(main, alt), aliases)
        assertEquals(1, merged.size)
        assertEquals(2, merged[0].sourceCount)
        assertEquals("Ore dake Level Up na Ken", merged[0].title)
        // Without the alias they stay two books.
        assertEquals(2, buildTitleGroups(listOf(main, alt)).size)
    }

    @Test
    fun aliasesDoNotMergeUnrelatedTitles() {
        val aliases = aliasMap("Q", listOf("Other Name"))
        val groups = buildTitleGroups(
            listOf(SourceResults("A", "a", listOf(p("1", "Q"))), SourceResults("B", "b", listOf(p("2", "Different")))),
            aliases,
        )
        assertEquals(2, groups.size)
    }

    @Test
    fun mergeAltResultsAddsBooksPerSourceWithoutDuplicates() {
        val main = listOf(
            SourceSearchResult("a", "A", SourceSearchStatus.Found(listOf(p("a1", "X")))),
            SourceSearchResult("b", "B", SourceSearchStatus.Empty),
            SourceSearchResult("c", "C", SourceSearchStatus.TimedOut),
        )
        val extra = mapOf("a" to listOf(p("a1", "X"), p("a2", "Y")), "b" to listOf(p("b1", "Y")), "c" to listOf(p("c1", "Y")))
        val out = mergeAltResults(main, extra)
        assertEquals(listOf("a1", "a2"), (out[0].status as SourceSearchStatus.Found).novels.map { it.id })
        assertEquals(listOf("b1"), (out[1].status as SourceSearchStatus.Found).novels.map { it.id })
        assertTrue(out[2].status === SourceSearchStatus.TimedOut)
    }
}

class SearchAltGroupTitleTest {
    private fun p(id: String, title: String) = NovelPreview(id, title, "", null, "", "")

    @Test
    fun groupKeepsThePrimaryTitleEvenWhenTheAliasResultCameFirst() {
        val aliases = aliasMap("Main Title", listOf("Other Name"))
        val groups = buildTitleGroups(
            listOf(SourceResults("A", "a", listOf(p("1", "Other Name"))), SourceResults("B", "b", listOf(p("2", "Main Title")))),
            aliases,
        )
        assertEquals(1, groups.size)
        assertEquals("Main Title", groups[0].title)
    }

    @Test
    fun lookupDoesNotBlockTheCallingThread() = runBlocking {
        val caller = java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            val callerThread = withContext(caller) { Thread.currentThread() }
            var lookupThread: Thread? = null
            val lookup = AltTitleLookup(enabled = { true }, lookup = { _, _ -> lookupThread = Thread.currentThread(); Thread.sleep(300); listOf("a") })
            var ticks = 0
            val result = withContext(caller) {
                val ticker = launch { while (true) { ticks++; delay(20) } }
                val r = lookup.lookupTitles("q", false)
                ticker.cancel()
                r
            }
            assertEquals(listOf("a"), result.titles)
            assertTrue(lookupThread !== callerThread)
            assertTrue("caller thread was blocked (ticks=$ticks)", ticks >= 5)
        } finally { caller.close() }
    }

    @Test
    fun lookupTimesOutAndReportsIt() = runBlocking {
        val slow = AltTitleLookup(enabled = { true }, lookup = { _, _ -> delay(60_000); listOf("a") }, timeoutMs = 100)
        val r = slow.lookupTitles("q", false)
        assertTrue(r.timedOut)
        assertTrue(r.titles.isEmpty())
    }

    @Test
    fun groupingManyResultsIsFast() {
        val sources = (1..30).map { s -> SourceResults("S$s", "s$s", (1..60).map { NovelPreview("s$s-$it", "Book number $it (Official)", "Author ${it % 7}", null, "", "") }) }
        val t0 = System.nanoTime()
        val groups = buildTitleGroups(sources, aliasMap("Book number 1", listOf("Other name")))
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(60, groups.size)
        assertTrue(groups.all { it.sourceCount == 30 })
        assertTrue("took ${ms}ms", ms < 2_000)
    }

    @Test
    fun slowAltRegroupNeverHidesALaterPrimaryArrival() = runBlocking {
        var sources = listOf(SourceResults("A", "a", listOf(p("a1", "Book"))))
        var shown: List<TitleGroup>? = null
        val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob())
        val publisher = LatestPublisher<List<SourceResults>, List<TitleGroup>>(
            scope = scope,
            snapshot = { sources },
            compute = { s -> if (calls++ == 0) { firstStarted.complete(Unit); release.await() }; buildTitleGroups(s) },
            isCurrent = { true },
            assign = { shown = it },
        )
        publisher.request()            // the slow alt regroup, already holding its snapshot
        firstStarted.await()
        sources = sources + SourceResults("B", "b", listOf(p("b1", "Book")))   // a source answers meanwhile
        publisher.request()
        release.complete(Unit)
        kotlinx.coroutines.withTimeout(5_000) { while (shown?.firstOrNull()?.sourceCount != 2) delay(10) }
        assertEquals(2, shown!!.single().sourceCount)
        scope.cancel()
    }

    @Test
    fun resultsAreStillPublishedWhileRequestsKeepArriving() = runBlocking {
        var n = 0
        val shown = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob())
        val publisher = LatestPublisher<Int, Int>(
            scope = scope,
            snapshot = { n },
            compute = { s -> delay(30); s },
            isCurrent = { true },
            assign = { shown += it },
        )
        // A request every 10 ms, three times faster than one computation finishes.
        repeat(20) { n++; publisher.request(); delay(10) }
        kotlinx.coroutines.withTimeout(5_000) { while (shown.lastOrNull() != 20) delay(10) }
        assertTrue("nothing published during the burst", shown.size >= 3)
        scope.cancel()
    }

    @Test
    fun aFailedComputationDoesNotStopLaterPublishes() = runBlocking {
        var n = 0
        val shown = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob())
        val publisher = LatestPublisher<Int, Int>(scope, { n }, { s -> if (s == 1) throw IllegalStateException("boom"); s }, { true }, { shown += it })
        n = 1; publisher.request(); delay(100)
        n = 2; publisher.request()
        kotlinx.coroutines.withTimeout(5_000) { while (shown.lastOrNull() != 2) delay(10) }
        scope.cancel()
    }
}
