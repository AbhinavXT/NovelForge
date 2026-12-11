package com.abhinavxt.novelforge.worker

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.merge.MergeRepository
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MergedRefreshGuardsTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository
    private val E = "rr_1"
    private val M = "nb_9"

    @Before
    fun setUp() {
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
            repo = NovelRepository(db)
            db.novelDao().insertNovel(
                NovelEntity(id = E, title = "Book", author = "Au", coverUrl = null, description = "d", source = "src",
                    status = "Ongoing", totalChapters = 5, previousTotalChapters = 5, addedToLibraryAt = 1000L)
            )
            db.chapterDao().insertChapters(chapters(E, 1..5).map {
                ChapterEntity(id = it.id, novelId = E, number = it.number, title = it.title, url = it.url)
            })
            MergeRepository(db, repo).mergeInto(E, novel(M, 1..5))
        }
    }

    @After
    fun tearDown() = db.close()

    private fun chapters(novel: String, nums: IntRange) = nums.mapIndexed { i, n ->
        Chapter(id = "$novel:c$n", number = i + 1, title = "Chapter $n", url = "https://$novel/$n")
    }

    private fun novel(id: String, nums: IntRange) =
        Novel(id, "Book", "Au", null, "d", "src", "Ongoing", chapters(id, nums))

    private suspend fun count() = db.chapterDao().getChapterCount(E)

    private suspend fun errors() = db.updateErrorDao().observeAll().first()

    private fun fetcher(e: IntRange?, m: IntRange?): suspend (String) -> Novel? = { id ->
        when (id) {
            E -> e?.let { novel(E, it) } ?: throw IllegalStateException("boom E")
            else -> m?.let { novel(M, it) } ?: throw IllegalStateException("boom M")
        }
    }

    private val names: (String) -> String = { if (it == E) "RoyalRoad" else "NovelBin" }

    @Test
    fun addToLibraryWithOneSourcesListKeepsMergedList() = runBlocking {
        repo.addToLibrary(novel(E, 1..3))
        assertEquals(5, count())
        assertTrue(repo.isMergedEntry(E))
    }

    @Test
    fun downloadOrAddOnMergedEntryWritesNoListing() = runBlocking {
        val mergeDao = db.mergeDao()
        val listingsBefore = listOf(E, M).map { mergeDao.getChapters(it) }
        val rowsBefore = db.mergeDao().getEntryRows(E).map { Triple(it.id, it.url, it.originNovelId) }
        // The detail screen hands over the stored merged list (possibly with other sources' ids).
        repo.prepareForDownload(novel(E, 1..9).copy(chapters = chapters(M, 1..9)))
        repo.addToLibrary(novel(E, 1..9).copy(chapters = chapters(M, 1..9)))
        assertEquals(listingsBefore, listOf(E, M).map { mergeDao.getChapters(it) })
        assertEquals(rowsBefore, db.mergeDao().getEntryRows(E).map { Triple(it.id, it.url, it.originNovelId) })
    }

    @Test
    fun pureAppendDoesNotClearTheCodexButAShiftDoes() = runBlocking {
        db.codexDao().upsertNames(listOf(com.abhinavxt.novelforge.data.database.CodexNameEntity(E, "Zed", 5, 2, 1)))
        repo.refreshMergedEntry(E, fetcher(1..6, 1..6))
        assertEquals(1, db.codexDao().getNamesOnce(E).size)
        // A chapter appearing before existing ones renumbers them.
        repo.refreshMergedEntry(E, fetcher(0..6, 0..6))
        assertTrue(db.codexDao().getNamesOnce(E).isEmpty())
    }

    @Test
    fun prepareForDownloadOnMergedEntryDoesNotWriteSourceList() = runBlocking {
        assertFalse(repo.prepareForDownload(novel(E, 1..2)))
        assertEquals(5, count())
    }

    @Test
    fun memberIsInLibraryButCannotBeAddedOnItsOwn() = runBlocking {
        assertTrue(repo.isInLibrary(M))
        try {
            repo.addToLibrary(novel(M, 1..5))
            fail("expected refusal")
        } catch (e: UserFacingException) {
            assertTrue(e.message!!.contains("Book"))
        }
        assertFalse(db.novelDao().isNovelInLibrary(M))
    }

    @Test
    fun refreshSetsGenresAsUnionAndNeverWipes() = runBlocking {
        repo.refreshMergedEntry(E) { id ->
            novel(id, 1..5).copy(genres = if (id == E) listOf("Fantasy", "Action") else listOf("Action", "Isekai"))
        }
        assertEquals("Fantasy\nAction\nIsekai", db.recommendationDao().getGenres(E))
        repo.refreshMergedEntry(E, fetcher(1..5, 1..5))
        assertEquals("Fantasy\nAction\nIsekai", db.recommendationDao().getGenres(E))
    }

    @Test
    fun refreshKeepsMergedListAndAddsOnlyNewSlots() = runBlocking {
        val out = repo.refreshMergedEntry(E, fetcher(1..5, 1..6))
        assertEquals(1, out.newSlots)
        assertEquals(6, count())
    }

    @Test
    fun workerCountsNewSlotsNotDuplicateCopies() = runBlocking {
        val r = updateMergedEntry(repo, E, "Book", names, fetcher(1..6, 1..6))
        assertEquals(1, r.newChapters.size)
        assertEquals("Chapter 6", r.newChapters.single().title)
        assertEquals(6, r.totalChapters)
        assertEquals(6, r.latestNumber)
        assertFalse(r.allFailed)
    }

    @Test
    fun workerWithNothingNewReportsNothing() = runBlocking {
        val r = updateMergedEntry(repo, E, "Book", names, fetcher(1..5, 1..5))
        assertTrue(r.newChapters.isEmpty())
        assertEquals(5, count())
    }

    @Test
    fun oneMemberFailingStillUpdatesTheOthers() = runBlocking {
        val r = updateMergedEntry(repo, E, "Book", names, fetcher(null, 1..7))
        assertEquals(2, r.newChapters.size)
        assertFalse(r.allFailed)
        assertEquals(7, count())
        assertTrue(errors().isEmpty())
    }

    @Test
    fun allMembersFailingRecordsOneErrorNamingTheSources() = runBlocking {
        val r = updateMergedEntry(repo, E, "Book", names, fetcher(null, null))
        assertTrue(r.allFailed)
        assertTrue(r.newChapters.isEmpty())
        assertEquals(5, count())
        val errs = errors()
        assertEquals(1, errs.size)
        assertEquals(E, errs.single().novelId)
        assertTrue(errs.single().message.contains("RoyalRoad"))
        assertTrue(errs.single().message.contains("NovelBin"))
        // A later success clears it.
        updateMergedEntry(repo, E, "Book", names, fetcher(1..5, 1..5))
        assertTrue(errors().isEmpty())
    }

    @Test
    fun ordinaryBookIsNotMergedAndAddsAsBefore() = runBlocking {
        val o = "zz_7"
        repo.addToLibrary(novel(o, 1..3))
        assertFalse(repo.isMergedEntry(o))
        assertTrue(repo.isInLibrary(o))
        repo.addToLibrary(novel(o, 1..4))
        assertEquals(4, db.chapterDao().getChapterCount(o))
    }
}
