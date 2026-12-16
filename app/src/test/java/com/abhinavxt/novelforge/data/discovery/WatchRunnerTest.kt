package com.abhinavxt.novelforge.data.discovery

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.SavedSearchEntity
import com.abhinavxt.novelforge.data.source.SearchTypeFilter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WatchRunnerTest {
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun hit(title: String, src: String = "src") = WatchHit("id-$title", src, title, "au", null, "NOVEL")
    private suspend fun watch(): SavedSearchEntity {
        val repo = SavedSearchRepository(db.savedSearchDao())
        repo.saveQuery("regression", SearchTypeFilter.ALL, null)
        return db.savedSearchDao().getAll().single()
    }

    private fun fetchOf(hits: List<WatchHit>?, answered: Set<String> = setOf("src")) = hits?.let { WatchFetch(it, answered) }
    private fun runner(hits: List<WatchHit>?, owned: Set<String> = emptySet(), at: Long = 100, answered: Set<String> = setOf("src")) =
        WatchRunner(db.savedSearchDao(), { owned }, { fetchOf(hits, answered) }, { at })

    @Test
    fun firstAnswerSeedsSilentlyThenOnlyNewBooksCount() = runBlocking {
        val dao = db.savedSearchDao()
        var w = watch()
        assertNull(w.lastRunAt)
        assertTrue(runner(listOf(hit("A"), hit("B"))).run(listOf(w)).isEmpty())
        w = dao.getById(w.id)!!
        assertEquals(100L, w.lastRunAt)
        assertEquals(2, dao.seenKeys(w.id).size)
        assertTrue(dao.observeNewCounts().first().isEmpty())

        val second = runner(listOf(hit("A"), hit("B"), hit("C")), at = 200).run(listOf(w))
        assertEquals(1, second.single().second)
        assertEquals(3, dao.seenKeys(w.id).size)
        assertTrue(runner(listOf(hit("A"), hit("C")), at = 300).run(listOf(dao.getById(w.id)!!)).isEmpty())
    }

    @Test
    fun seedingIsPerSourceSoALateSourceDoesNotFloodNotifications() = runBlocking {
        val dao = db.savedSearchDao()
        val w = watch()
        // Run 1: only source a answered (b failed).
        assertTrue(runner(listOf(hit("A", "a")), answered = setOf("a")).run(listOf(w)).isEmpty())
        // Run 2: b answers for the first time with its whole list; a has one new book.
        val r = runner(listOf(hit("A", "a"), hit("A2", "a"), hit("B1", "b"), hit("B2", "b")), at = 200, answered = setOf("a", "b"))
            .run(listOf(dao.getById(w.id)!!))
        assertEquals(1, r.single().second)
        assertEquals(setOf("a", "b"), parseSeeded(dao.getById(w.id)!!.seededSources))
        // Run 3: b now notifies for new books.
        val r3 = runner(listOf(hit("B3", "b")), at = 300, answered = setOf("b")).run(listOf(dao.getById(w.id)!!))
        assertEquals(1, r3.single().second)
    }

    @Test
    fun failedRunLeavesWatchUntouched() = runBlocking {
        val w = watch()
        assertTrue(runner(null).run(listOf(w)).isEmpty())
        assertNull(db.savedSearchDao().getById(w.id)!!.lastRunAt)
        assertTrue(db.savedSearchDao().seenKeys(w.id).isEmpty())
    }

    @Test
    fun ownedAndDismissedBooksAreNotNew() = runBlocking {
        val dao = db.savedSearchDao()
        val w = dao.getById(watch().id)!!.copy(lastRunAt = 50, seededSources = "src")
        val owned = setOf(titleKey("NOVEL", "Owned"))
        val r = runner(listOf(hit("Owned"), hit("Fresh")), owned).run(listOf(w))
        assertEquals(1, r.single().second)
        assertEquals(listOf(titleKey("NOVEL", "Fresh")), dao.seenKeys(w.id))
    }

    @Test
    fun leastRecentlyRunWatchesGoFirst() = runBlocking {
        val dao = db.savedSearchDao()
        val repo = SavedSearchRepository(dao)
        repo.saveQuery("old", SearchTypeFilter.ALL, null); repo.saveQuery("never", SearchTypeFilter.ALL, null); repo.saveQuery("new", SearchTypeFilter.ALL, null)
        val all = dao.getAll()
        val withRuns = all.map { when (it.query) { "old" -> it.copy(lastRunAt = 10); "new" -> it.copy(lastRunAt = 20); else -> it } }
        val order = ArrayList<String>()
        WatchRunner(dao, { emptySet() }, { order += it.query; null }, { 1 }).run(withRuns)
        assertEquals(listOf("never", "old", "new"), order)
    }

    @Test
    fun timeLimitKeepsResultsAlreadyFound() = runBlocking {
        val dao = db.savedSearchDao()
        val repo = SavedSearchRepository(dao)
        repo.saveQuery("first", SearchTypeFilter.ALL, null); repo.saveQuery("second", SearchTypeFilter.ALL, null)
        val ws = dao.getAll().map { it.copy(lastRunAt = if (it.query == "first") 1 else 2, seededSources = "src") }
        val out = ArrayList<Pair<SavedSearchEntity, Int>>()
        val runner = WatchRunner(dao, { emptySet() }, { w ->
            if (w.query == "second") kotlinx.coroutines.delay(60_000)
            WatchFetch(listOf(hit(w.query)), setOf("src"))
        }, { 5 })
        kotlinx.coroutines.withTimeoutOrNull(500) { runner.run(ws, out) }
        assertEquals(1, out.size)
    }

    @Test
    fun bookFromSeededSourceIsNewEvenWhenAnUnseededCopyComesFirst() {
        val out = evaluateWatch(1, setOf("a"), listOf(hit("Dup", "b"), hit("Dup", "a")), emptySet(), emptySet(), 5)
        assertEquals(1, out.newHits.size)
        assertEquals("a", out.newHits.single().sourceId)
    }

    @Test
    fun seededMarkersOfRemovedSourcesAreDropped() = runBlocking {
        val dao = db.savedSearchDao()
        val w = dao.getById(watch().id)!!.copy(seededSources = "gone\nsrc")
        WatchRunner(dao, { emptySet() }, { WatchFetch(emptyList(), setOf("src", "other")) }, { 1 }, { setOf("src") }).run(listOf(w))
        assertEquals(setOf("src"), parseSeeded(dao.getById(w.id)!!.seededSources))
    }

    @Test
    fun evaluateDedupesByTitleKey() {
        val out = evaluateWatch(1, setOf("src"), listOf(hit("Same"), hit("same ")), emptySet(), emptySet(), 5)
        assertEquals(1, out.newHits.size)
    }

    @Test
    fun repositoryDedupesAndCaps() = runBlocking {
        val repo = SavedSearchRepository(db.savedSearchDao())
        assertEquals(SaveResult.SAVED, repo.saveQuery("a", SearchTypeFilter.ALL, null))
        assertEquals(SaveResult.DUPLICATE, repo.saveQuery("A", SearchTypeFilter.ALL, null))
        assertEquals(SaveResult.SAVED, repo.saveTag("Isekai", "NOVEL"))
        assertTrue(repo.isTagWatched("isekai", "NOVEL"))
        for (i in 0 until 8) assertEquals(SaveResult.SAVED, repo.saveQuery("q$i", SearchTypeFilter.ALL, null))
        assertEquals(SaveResult.LIMIT, repo.saveQuery("one more", SearchTypeFilter.ALL, null))
        assertNotNull(db.savedSearchDao().getAll().firstOrNull())
    }

    @Test
    fun notificationText() {
        assertNull(watchNotificationText(listOf("a" to 0)))
        assertEquals("3 new matches for 'regression'", watchNotificationText(listOf("regression" to 3, "x" to 0))!!.first)
        assertEquals("1 new match for 'x'", watchNotificationText(listOf("x" to 1))!!.first)
        assertEquals("5 new across 2 saved searches", watchNotificationText(listOf("a" to 2, "b" to 3))!!.first)
    }
}
