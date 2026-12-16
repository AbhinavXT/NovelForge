package com.abhinavxt.novelforge.data.discovery

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.source.SearchTypeFilter

import com.abhinavxt.novelforge.ui.viewmodel.CrossFilters
import com.abhinavxt.novelforge.ui.viewmodel.encodeCrossFilters
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SavedFiltersTest {
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }
    @After fun tearDown() = db.close()

    private fun hit(t: String, status: String? = null, chapters: Int? = null, genres: List<String> = emptyList()) =
        WatchHit("id-$t", "src", t, "au", null, "NOVEL", status, chapters, genres)

    private val hits = listOf(
        hit("Done", "Completed", 300, listOf("Fantasy")),
        hit("Going", "Ongoing", 500, listOf("Fantasy")),
        hit("Mystery"),
    )

    @Test fun noFiltersKeepsAll() {
        assertEquals(3, applySavedFilters(null, hits).size)
        assertEquals(3, applySavedFilters("garbage{", hits).size)
        assertEquals(3, applySavedFilters(encodeCrossFilters(CrossFilters()), hits).size)
    }

    @Test fun completedOnlyKeepsUnknownWhenToggleOn() {
        val json = encodeCrossFilters(CrossFilters(completedOnly = true, showUnknown = true))
        assertEquals(listOf("Done", "Mystery"), applySavedFilters(json, hits).map { it.title })
    }

    @Test fun unknownDroppedWhenToggleOff() {
        val json = encodeCrossFilters(CrossFilters(completedOnly = true, showUnknown = false))
        assertEquals(listOf("Done"), applySavedFilters(json, hits).map { it.title })
    }

    @Test fun chapterAndGenreFilters() {
        val json = encodeCrossFilters(CrossFilters(minChapters = 400, exclude = setOf("Romance"), showUnknown = false))
        assertEquals(listOf("Going"), applySavedFilters(json, hits).map { it.title })
        val inc = encodeCrossFilters(CrossFilters(include = setOf("fantasy"), showUnknown = false))
        assertEquals(listOf("Done", "Going"), applySavedFilters(inc, hits).map { it.title })
    }

    @Test fun runnerAppliesSavedFiltersBeforeNewMatchDetection() = runBlocking {
        val dao = db.savedSearchDao()
        val json = encodeCrossFilters(CrossFilters(completedOnly = true, showUnknown = false))
        SavedSearchRepository(dao).saveQuery("q", SearchTypeFilter.ALL, json)
        val w = dao.getAll().single()
        val first = listOf(hit("Done", "Completed"))
        WatchRunner(dao, { emptySet() }, { WatchFetch(first, setOf("src")) }, { 100 }).run(listOf(w))
        val later = first + hit("Going", "Ongoing") + hit("New", "Completed") + hit("Mystery")
        val out = WatchRunner(dao, { emptySet() }, { WatchFetch(later, setOf("src")) }, { 200 }).run(listOf(dao.getById(w.id)!!))
        assertEquals(1, out.single().second)
        assertEquals(setOf("NOVEL|done", "NOVEL|new"), dao.seenKeys(w.id).toSet())
    }

    @Test fun sameQueryWithNewFiltersUpdatesWithoutResettingSeen() = runBlocking {
        val dao = db.savedSearchDao()
        val repo = SavedSearchRepository(dao)
        val a = encodeCrossFilters(CrossFilters(completedOnly = true))
        assertEquals(SaveResult.SAVED, repo.saveQuery("q", SearchTypeFilter.ALL, a))
        val w = dao.getAll().single()
        WatchRunner(dao, { emptySet() }, { WatchFetch(listOf(hit("Done", "Completed")), setOf("src")) }, { 100 }).run(listOf(w))
        val before = dao.getById(w.id)!!
        assertEquals(SaveResult.DUPLICATE, repo.saveQuery("q", SearchTypeFilter.ALL, a))
        val b = encodeCrossFilters(CrossFilters(minChapters = 10))
        assertEquals(SaveResult.UPDATED, repo.saveQuery("Q", SearchTypeFilter.ALL, b))
        val after = dao.getById(w.id)!!
        assertEquals(b, after.filtersJson)
        assertEquals(before.seededSources, after.seededSources)
        assertEquals(1, dao.getAll().size)
        assertEquals(1, dao.seenKeys(w.id).size)
    }
}
