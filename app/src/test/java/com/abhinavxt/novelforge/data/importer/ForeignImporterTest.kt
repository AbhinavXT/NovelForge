package com.abhinavxt.novelforge.data.importer

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ReadingStatus
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.Source
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ForeignImporterTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private class FakeSource(val novels: Map<String, Novel>, val failOn: Set<String> = emptySet()) : Source {
        override val id = "fake"
        override val name = "Fake"
        override val baseUrl = "https://fake.test"
        override suspend fun search(query: String): List<NovelPreview> {
            if (failOn.isNotEmpty()) throw IllegalStateException("search down")
            return emptyList()
        }
        override suspend fun getPopular(page: Int): List<NovelPreview> = emptyList()
        override suspend fun getNovelDetails(novelUrl: String): Novel? {
            if (novelUrl in failOn) throw IllegalStateException("boom")
            return novels[novelUrl]
        }
        override suspend fun getChapterContent(chapterUrl: String): String? = null
    }

    private fun novel(id: String, n: Int) = Novel(
        id = "fake_$id", title = "Book $id", author = "A", coverUrl = null, description = "",
        source = "Fake", status = "Ongoing",
        chapters = (1..n).map { Chapter("fake_${id}_c$it", it, "Chapter $it", "https://fake.test/$id/c$it") }
    )

    private fun entry(
        id: String, chapters: List<ForeignChapter> = emptyList(), categories: List<String> = emptyList(),
        percent: Float? = null
    ) = ForeignEntry(
        title = "Book $id", author = null, cover = null, description = null, sourceName = "Fake",
        sourceHost = null, pluginIdHint = "fake", url = "/$id", categories = categories, chapters = chapters,
        progressPercent = percent, lastReadAt = null, addedAt = null, isComic = false
    )

    private fun ch(n: Int, read: Boolean = false, bookmark: Boolean = false, page: Int? = null) =
        ForeignChapter("c$n", "Chapter $n", n.toFloat(), read, bookmark, page)

    private fun matched(e: ForeignEntry) = e to SourceMatch.Matched("fake")

    private fun importer(source: Source) = ForeignImporter(repo, sourceFor = { source }, throttleMs = 0, pause = {})

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = NovelRepository(db)
    }

    @After
    fun tearDown() = db.close()

    private val urls = mapOf(
        "https://fake.test/a" to novel("a", 5),
        "https://fake.test/b" to novel("b", 5),
        "https://fake.test/c" to novel("c", 5)
    )

    @Test
    fun importsPointerBookmarksAndCategories() = runBlocking {
        val e = entry("a", listOf(ch(1, read = true), ch(2, read = true), ch(4, bookmark = true)), listOf("Reading", "reading", "Fav"))
        val report = importer(FakeSource(urls)).apply(listOf(matched(e)))
        assertEquals(ImportOutcome.IMPORTED, report.results.single().outcome)
        assertEquals(2, report.categoriesCreated)
        assertTrue(repo.isInLibrary("fake_a"))
        val progress = db.readingProgressDao().getProgress("fake_a")
        assertEquals("fake_a_c3", progress?.currentChapterId)
        assertEquals(setOf("fake_a_c4"), repo.bookmarkedChapterIds("fake_a").first())
        assertEquals(2, repo.getCategoryIdsForNovel("fake_a").size)
    }

    @Test
    fun inProgressPageIsKept() = runBlocking {
        val e = entry("a", listOf(ch(1, read = true), ch(2, page = 7)))
        importer(FakeSource(urls)).apply(listOf(matched(e)))
        val p = db.readingProgressDao().getProgress("fake_a")
        assertEquals("fake_a_c2", p?.currentChapterId)
        assertEquals(7, p?.paragraphIndex)
    }

    @Test
    fun completedMarksAllRead() = runBlocking {
        val e = entry("a", (1..5).map { ch(it, read = true) })
        importer(FakeSource(urls)).apply(listOf(matched(e)))
        assertEquals("fake_a_c5", db.readingProgressDao().getProgress("fake_a")?.currentChapterId)
        assertEquals(ReadingStatus.COMPLETED.name, db.novelDao().getNovelById("fake_a")?.readingStatus)
    }

    @Test
    fun existingTitleIsSkippedAndLeftUntouched() = runBlocking {
        repo.addToLibrary(novel("a", 5))
        val e = entry("a", listOf(ch(1, read = true), ch(2, read = true)), listOf("Fav"))
        val report = importer(FakeSource(urls)).apply(listOf(matched(e)))
        assertEquals(ImportOutcome.ALREADY_IN_LIBRARY, report.results.single().outcome)
        assertEquals(null, db.readingProgressDao().getProgress("fake_a"))
        assertEquals(0, repo.getCategoryIdsForNovel("fake_a").size)
        assertEquals(0, report.categoriesCreated)
        assertTrue(repo.getCategories().first().isEmpty())
    }

    @Test
    fun failureAfterAddRollsBackSoRerunRetries() = runBlocking {
        val e = entry("a", listOf(ch(1, read = true)), listOf("Fav"))
        var fail = true
        val imp = ForeignImporter(repo, sourceFor = { FakeSource(urls) }, throttleMs = 0, pause = {},
            afterAdd = { if (fail) throw IllegalStateException("boom") })
        val first = imp.apply(listOf(matched(e)))
        assertEquals(ImportOutcome.FAILED, first.results.single().outcome)
        assertEquals("Something went wrong importing this title", first.results.single().detail)
        assertTrue(!repo.isInLibrary("fake_a"))
        fail = false
        val second = imp.apply(listOf(matched(e)))
        assertEquals(ImportOutcome.IMPORTED, second.results.single().outcome)
        assertTrue(repo.isInLibrary("fake_a"))
        assertEquals(1, imp.importedCount)
    }

    @Test
    fun networkErrorIsFriendly() {
        assertEquals("Couldn't reach Fake", friendlyImportError(java.io.IOException("secret url"), "Fake"))
        assertEquals("Not a backup NovelForge can read", friendlyImportError(ImportFormatException(NOT_A_BACKUP_MESSAGE), null))
    }

    @Test
    fun unmatchedAndNotFoundAreReported() = runBlocking {
        val gone = entry("zzz")
        val un = entry("u") to SourceMatch.Unmatched("No installed source for X")
        val report = importer(FakeSource(urls)).apply(listOf(matched(gone), un))
        assertEquals(ImportOutcome.NOT_FOUND, report.results[0].outcome)
        assertEquals(ImportOutcome.UNMATCHED, report.results[1].outcome)
        assertEquals("No installed source for X", report.results[1].detail)
    }

    @Test
    fun sourceErrorOnOneTitleDoesNotStopOthers() = runBlocking {
        val src = FakeSource(urls, failOn = setOf("https://fake.test/a"))
        val progress = ArrayList<Int>()
        val report = importer(src).apply(listOf(matched(entry("a")), matched(entry("b")), matched(entry("c")))) { d, _, _ -> progress += d }
        // Details and the search fallback both throw for the first title; the others are unaffected.
        assertEquals(ImportOutcome.FAILED, report.results[0].outcome)
        assertEquals(ImportOutcome.IMPORTED, report.results[1].outcome)
        assertEquals(ImportOutcome.IMPORTED, report.results[2].outcome)
        assertEquals(listOf(0, 1, 2, 3), progress)
    }

    @Test
    fun missingSourceFailsOnlyThatTitle() = runBlocking {
        val imp = ForeignImporter(repo, sourceFor = { if (it == "fake") null else FakeSource(urls) }, throttleMs = 0, pause = {})
        val report = imp.apply(listOf(matched(entry("a")), entry("b") to SourceMatch.Matched("other")))
        assertEquals(ImportOutcome.FAILED, report.results[0].outcome)
        assertEquals(ImportOutcome.IMPORTED, report.results[1].outcome)
    }
}
