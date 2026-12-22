package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.DownloadQueueStatus
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.ui.viewmodel.nextUnreadToDownload
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadQueueTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val queue = DownloadQueue(db.downloadQueueDao(), db.chapterDao())

    @After
    fun close() = db.close()

    private fun chapters(count: Int) = (1..count).map { Chapter("c$it", it, "Chapter $it", "url$it") }

    private fun seedNovel(count: Int) = runBlocking {
        db.novelDao().insertNovel(NovelEntity("n", "Book", "", null, "", "src", "", count))
        db.chapterDao().insertChapters(chapters(count).map { ChapterEntity(it.id, "n", it.number, it.title, it.url) })
    }

    @Test
    fun enqueueSkipsDownloadedAndAlreadyQueuedChapters() = runBlocking {
        seedNovel(5)
        db.chapterDao().markChapterDownloaded("c1", "text", 1L)

        // c2 is flagged downloaded by the caller's stale copy; c1 only in the database.
        val asked = chapters(5).map { if (it.number == 2) it.copy(isDownloaded = true) else it }
        assertEquals(3, queue.enqueue("n", "Book", asked))
        assertEquals(listOf("c3", "c4", "c5"), db.downloadQueueDao().observeAll().first().map { it.chapterId })

        // Asking again changes nothing, and a row already in progress keeps its state.
        db.downloadQueueDao().markDownloading("c3")
        assertEquals(0, queue.enqueue("n", "Book", asked))
        assertEquals(DownloadQueueStatus.DOWNLOADING, db.downloadQueueDao().observeAll().first().first().status)
    }

    @Test
    fun enqueueCreatesMissingChapterRowsButKeepsDownloadedText() = runBlocking {
        seedNovel(1)
        db.chapterDao().markChapterDownloaded("c1", "kept", 1L)
        queue.enqueue("n", "Book", chapters(2))
        assertEquals("kept", db.chapterDao().getChapterById("c1")!!.content)
        assertEquals("Chapter 2", db.chapterDao().getChapterById("c2")!!.title)
    }

    @Test
    fun aSavedChapterLeavesTheQueue() = runBlocking {
        seedNovel(1)
        queue.enqueue("n", "Book", chapters(1))
        val outcome = queue.attempt(queue.next()!!) { "the text" }
        assertEquals(DownloadQueue.Outcome.Done, outcome)
        assertEquals("the text", db.chapterDao().getChapterById("c1")!!.content)
        assertTrue(db.chapterDao().getChapterById("c1")!!.isDownloaded)
        assertNull(queue.next())
        assertEquals(0, queue.pendingCount())
    }

    @Test
    fun aBrowserCheckFailureIsRecordedWithTheFriendlyMessage() = runBlocking {
        seedNovel(1)
        queue.enqueue("n", "Book", (1..1).map { Chapter("c$it", it, "Chapter $it", "https://bc.test/c$it") })
        // The challenge arrives during this attempt's own request.
        queue.attempt(queue.next()!!) {
            com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.markChallenged("bc.test")
            throw java.io.IOException("Unexpected token")
        }
        assertEquals(
            com.abhinavxt.novelforge.ui.viewmodel.BROWSER_CHECK_MESSAGE.take(200),
            db.downloadQueueDao().observeAll().first().first().error
        )
    }

    @Test
    fun aChapterIsRetriedTwiceThenMarkedFailedAndSkipped() = runBlocking {
        seedNovel(2)
        queue.enqueue("n", "Book", chapters(2))
        val dao = db.downloadQueueDao()

        assertEquals(DownloadQueue.Outcome.WillRetry, queue.attempt(queue.next()!!) { throw java.io.IOException("offline") })
        val afterFirst = dao.observeAll().first().first()
        assertEquals(DownloadQueueStatus.QUEUED, afterFirst.status)
        assertEquals(1, afterFirst.attempts)

        assertEquals(DownloadQueue.Outcome.WillRetry, queue.attempt(queue.next()!!) { null })
        val last = queue.attempt(queue.next()!!) { throw java.io.IOException("offline") }
        assertEquals(DownloadQueue.Outcome.GaveUp("offline"), last)

        val failed = dao.observeAll().first().first()
        assertEquals(DownloadQueueStatus.FAILED, failed.status)
        assertEquals(3, failed.attempts)
        assertEquals("offline", failed.error)
        // The queue moves on to the next chapter and the failed one stays put.
        assertEquals("c2", queue.next()!!.chapterId)
        assertEquals(1, dao.observeCounts(com.abhinavxt.novelforge.ui.viewmodel.BROWSER_CHECK_MESSAGE).first().failed)

        queue.retryFailed()
        val retried = dao.observeAll().first().first()
        assertEquals(DownloadQueueStatus.QUEUED, retried.status)
        assertEquals(0, retried.attempts)
        assertNull(retried.error)
    }

    @Test
    fun aMangaChapterIsDownloadedByTheDownloaderAndLeavesTheQueue() = runBlocking {
        seedNovel(1)
        queue.enqueue("n", "Book", chapters(1))
        val seen = mutableListOf<String>()
        val outcome = queue.attemptRemote(queue.next()!!) {
            seen += "${it.novelId}|${it.chapterId}|${it.chapterUrl}"
            RemoteChapterDownloader.Outcome(true)
        }
        assertEquals(DownloadQueue.Outcome.Done, outcome)
        assertEquals(listOf("n|c1|url1"), seen)
        assertEquals(0, queue.pendingCount())
        // The downloader owns the chapter's flag and pages; the queue must not write text into it.
        assertNull(db.chapterDao().getChapterById("c1")!!.content)
    }

    @Test
    fun aFailingMangaChapterRetriesThenGivesUp() = runBlocking {
        seedNovel(1)
        queue.enqueue("n", "Book", chapters(1))
        val fail = RemoteChapterDownloader.Outcome(false, "Page links expired")
        assertEquals(DownloadQueue.Outcome.WillRetry, queue.attemptRemote(queue.next()!!) { fail })
        assertEquals(DownloadQueue.Outcome.WillRetry, queue.attemptRemote(queue.next()!!) { throw java.io.IOException("x") })
        assertEquals(DownloadQueue.Outcome.GaveUp("Page links expired"), queue.attemptRemote(queue.next()!!) { fail })
        val row = db.downloadQueueDao().observeAll().first().single()
        assertEquals(DownloadQueueStatus.FAILED, row.status)
        assertEquals(3, row.attempts)
        assertNull(queue.next())
    }

    @Test
    fun aMangaChapterWithABrowserCheckPageIsHeldWhateverTheMessageSays() = runBlocking {
        seedNovel(1)
        queue.enqueue("n", "Book", chapters(1))
        val held = RemoteChapterDownloader.Outcome(false, "Page 2 failed (HTTP 500)", browserCheck = true)
        assertEquals(DownloadQueue.Outcome.BrowserCheck, queue.attemptRemote(queue.next()!!) { held })
        assertEquals(0, queue.pendingCount())
    }

    /** What the update checker does for a MANGA book with auto-download on. */
    @Test
    fun newMangaChaptersAreQueuedForDownload() = runBlocking {
        db.novelDao().insertNovel(NovelEntity("n", "Book", "", null, "", "src", "", 2, contentType = "MANGA"))
        assertEquals(2, queue.enqueue("n", "Book", chapters(2)))
        assertEquals(listOf("c1", "c2"), db.downloadQueueDao().observeAll().first().map { it.chapterId })
        assertEquals("MANGA", db.novelDao().getNovelById("n")!!.contentType)
    }

    @Test
    fun interruptedRowsGoBackInLine() = runBlocking {
        seedNovel(2)
        queue.enqueue("n", "Book", chapters(2))
        db.downloadQueueDao().markDownloading("c1")
        queue.requeueInterrupted()
        assertEquals(DownloadQueueStatus.QUEUED, db.downloadQueueDao().observeAll().first().first().status)
        assertEquals("c1", queue.next()!!.chapterId)
    }

    @Test
    fun nextUnreadStartsAtTheReadingChapterAndSkipsDownloaded() {
        val all = chapters(10).map { if (it.number == 5) it.copy(isDownloaded = true) else it }
        assertEquals(listOf("c3", "c4", "c6"), nextUnreadToDownload(all, "c3", 3).map { it.id })
        assertEquals(listOf("c1", "c2"), nextUnreadToDownload(all, null, 2).map { it.id })
        assertEquals(5, nextUnreadToDownload(all, "c5", null).size)
        assertEquals(listOf("c10"), nextUnreadToDownload(all, "c10", 5).map { it.id })
    }

    /** The upgrade's hand-written table must be exactly what Room builds, or Room refuses the database. */
    @Test
    fun migrationCreatesTheTableRoomExpects() {
        val manual = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(null).callback(
                object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) = AppDatabase.createDownloadQueueTable(db)
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }
            ).build()
        )
        fun describe(db: SupportSQLiteDatabase): List<String> = listOf(
            "PRAGMA table_info(download_queue)", "PRAGMA index_list(download_queue)",
            "PRAGMA index_info(index_download_queue_novelId)"
        ).flatMap { sql ->
            db.query(sql).use { c ->
                generateSequence { if (c.moveToNext()) c else null }.map { row ->
                    (0 until row.columnCount).filter { row.getColumnName(it) != "seq" }
                        .joinToString("|") { row.getColumnName(it) + "=" + row.getString(it) }
                }.toList()
            }
        }
        assertEquals(describe(db.openHelper.writableDatabase), describe(manual.writableDatabase))
        manual.close()
        assertEquals(27, AppDatabase.MIGRATION_27_28.startVersion)
        assertEquals(28, AppDatabase.MIGRATION_27_28.endVersion)
    }

    private fun seedTwoSources() = runBlocking {
        db.novelDao().insertNovel(NovelEntity("a_1", "A", "", null, "", "a", "", 2))
        db.novelDao().insertNovel(NovelEntity("b_1", "B", "", null, "", "b", "", 1))
        queue.enqueue("a_1", "A", listOf(Chapter("a1", 1, "A1", "u1"), Chapter("a2", 2, "A2", "u2")))
        queue.enqueue("b_1", "B", listOf(Chapter("b1", 1, "B1", "u3")))
    }

    @Test
    fun browserCheckKeepsAttemptsAndHoldsTheSource() = runBlocking {
        seedTwoSources()
        val dao = db.downloadQueueDao()
        val first = queue.claimNext(emptySet())!!
        assertEquals("a1", first.chapterId)
        val outcome = queue.attempt(first) {
            throw java.io.IOException(com.abhinavxt.novelforge.ui.viewmodel.BROWSER_CHECK_MESSAGE)
        }
        assertEquals(DownloadQueue.Outcome.BrowserCheck, outcome)
        val row = dao.observeAll().first().first { it.chapterId == "a1" }
        assertEquals(DownloadQueueStatus.QUEUED, row.status)
        assertEquals(0, row.attempts)
        assertEquals(msg, row.error)

        // The whole source is held in the table: its other chapter is not claimable, source b still is.
        val rows = dao.observeAll().first().associateBy { it.chapterId }
        assertEquals(msg, rows.getValue("a2").error)
        assertNull(rows.getValue("b1").error)
        assertEquals("b1", queue.claimNext(emptySet())!!.chapterId)
        assertNull(queue.claimNext(emptySet()))
        assertNull(queue.next())
        // Held rows do not count as pending, so nothing restarts the worker for them.
        assertEquals(1, queue.pendingCount())
        assertEquals(2, queue.waitingFor(setOf("a")))
        assertEquals(0, queue.waitingFor(setOf("b")))
        // Nothing was marked failed.
        assertEquals(0, dao.observeAll().first().count { it.status == DownloadQueueStatus.FAILED })
    }

    private val msg get() = com.abhinavxt.novelforge.ui.viewmodel.BROWSER_CHECK_MESSAGE

    @Test
    fun runEndsWithAHeldSourceAndAnActiveOne() = runBlocking {
        seedTwoSources()
        // The worker's loop: claim, attempt, until nothing claimable is left.
        var processed = 0
        while (true) {
            val row = queue.claimNext(emptySet()) ?: break
            val outcome = queue.attempt(row) {
                if (row.chapterId.startsWith("a")) throw java.io.IOException(msg) else "text"
            }
            if (outcome == DownloadQueue.Outcome.Done) processed++
        }
        assertEquals(1, processed)
        assertNull(queue.next())
        assertEquals(0, queue.pendingCount())
        assertEquals(2, queue.waitingFor(setOf("a")))
        // A Retry lands: its rows are claimable again and a re-query finds them.
        assertEquals(2, queue.retryBrowserCheck("a"))
        assertEquals(2, queue.pendingCount())
        assertEquals("a1", queue.next()!!.chapterId)
    }

    @Test
    fun mergedRowIsKeyedByItsOriginSource() = runBlocking {
        // A row of merged novel m_1 whose chapter comes from source a_1.
        db.novelDao().insertNovel(NovelEntity("m_1", "M", "", null, "", "m", "", 1))
        db.novelDao().insertNovel(NovelEntity("a_1", "A", "", null, "", "a", "", 0))
        db.chapterDao().insertChapters(listOf(ChapterEntity("mc1", "m_1", 1, "T", "u", originNovelId = "a_1")))
        queue.enqueue("m_1", "M", listOf(Chapter("mc1", 1, "T", "u")))
        val row = queue.claimNext(emptySet())!!
        assertEquals("a", queue.sourceKeyOf(row))
        queue.attempt(row) { throw java.io.IOException(msg) }
        val held = queue.heldRows()
        assertEquals(listOf("a_1"), held.map { it.sourceNovelId })
        assertEquals(1, queue.waitingFor(setOf("a")))
        assertEquals(0, queue.waitingFor(setOf("m")))
        assertEquals(1, queue.retryBrowserCheck("a"))
        assertEquals("mc1", queue.next()!!.chapterId)
    }

    @Test
    fun failureNearAnOlderChallengeIsAnOrdinaryAttempt() = runBlocking {
        seedTwoSources()
        com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.markChallenged("example.test")
        val row = queue.claimNext(emptySet())!!.copy(chapterUrl = "https://example.test/c")
        Thread.sleep(5)
        // The host was challenged before this attempt began: an unrelated failure is not a browser check.
        assertEquals(DownloadQueue.Outcome.WillRetry, queue.attempt(row) { throw java.io.IOException("HTTP 500") })
        assertEquals(1, db.downloadQueueDao().observeAll().first().first { it.chapterId == "a1" }.attempts)
        // A challenge that arrives during the attempt holds it.
        val row2 = queue.claimNext(emptySet())!!.copy(chapterUrl = "https://example.test/c")
        val outcome = queue.attempt(row2) {
            com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.markChallenged("example.test")
            throw java.io.IOException("HTTP 403")
        }
        assertEquals(DownloadQueue.Outcome.BrowserCheck, outcome)
        com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.forgetFailures()
    }

    @Test
    fun downloadResultWording() {
        assertEquals("3 failed", com.abhinavxt.novelforge.worker.downloadResultText(3, 0))
        assertEquals("2 need a browser check", com.abhinavxt.novelforge.worker.downloadResultText(0, 2))
        assertEquals("1 failed, 2 need a browser check", com.abhinavxt.novelforge.worker.downloadResultText(1, 2))
        assertEquals("2 chapters need a browser check", com.abhinavxt.novelforge.worker.downloadResultTitle(0, 0, 2))
        assertEquals("1 chapter needs a browser check", com.abhinavxt.novelforge.worker.downloadResultTitle(0, 0, 1))
        assertEquals("Downloaded 4 chapters", com.abhinavxt.novelforge.worker.downloadResultTitle(4, 0, 2))
        assertEquals("Downloaded 0 chapters", com.abhinavxt.novelforge.worker.downloadResultTitle(0, 1, 0))
    }

    @Test
    fun retryBrowserCheckRequeuesOnlyThatSourceWithFreshAttempts() = runBlocking {
        seedTwoSources()
        val dao = db.downloadQueueDao()
        dao.markFailed("a1", 3, msg)
        dao.markHeld("a2", msg)
        dao.markFailed("b1", 3, msg)
        assertEquals(2, queue.retryBrowserCheck("a"))
        val rows = dao.observeAll().first().associateBy { it.chapterId }
        assertEquals(DownloadQueueStatus.QUEUED, rows.getValue("a1").status)
        assertEquals(0, rows.getValue("a1").attempts)
        assertNull(rows.getValue("a2").error)
        assertEquals(DownloadQueueStatus.FAILED, rows.getValue("b1").status)
    }

    @Test
    fun ordinaryFailuresStillUseUpAttempts() = runBlocking {
        seedTwoSources()
        val row = queue.claimNext(emptySet())!!
        assertEquals(DownloadQueue.Outcome.WillRetry, queue.attempt(row) { throw java.io.IOException("boom") })
        assertEquals(1, db.downloadQueueDao().observeAll().first().first { it.chapterId == "a1" }.attempts)
    }

    @Test
    fun heldRowsAreNotCountedAsQueued() = runBlocking {
        seedTwoSources()
        val dao = db.downloadQueueDao()
        dao.markHeld("a1", msg)
        dao.markHeld("a2", msg)
        val c = dao.observeCounts(msg).first()
        assertEquals(1, c.queued)
    }

    @Test
    fun explicitEnqueueReleasesOnlyThatNovelsHolds() = runBlocking {
        seedTwoSources()
        val dao = db.downloadQueueDao()
        dao.markHeld("a1", msg)
        dao.markHeld("a2", msg)
        dao.markHeld("b1", msg)
        val a = listOf(Chapter("a1", 1, "A1", "u1"), Chapter("a2", 2, "A2", "u2"))
        // Automatic path: nothing released.
        assertEquals(0, queue.enqueue("a_1", "A", a))
        assertEquals(0, queue.pendingCount())
        // Explicit path: a's rows are released, b's stays held.
        assertEquals(2, queue.enqueue("a_1", "A", a, releaseHolds = true))
        assertEquals(2, queue.pendingCount())
        assertEquals(listOf("b1"), queue.heldRows().map { it.chapterId })
    }

    @Test
    fun heldRowsOfHiddenNovelsAreFiltered() {
        val rows = listOf(
            com.abhinavxt.novelforge.data.database.HeldRow("a1", "a_1", "a_1"),
            com.abhinavxt.novelforge.data.database.HeldRow("h1", "h_1", "h_1")
        )
        assertEquals(listOf("a1"), com.abhinavxt.novelforge.ui.viewmodel.filterHeldRows(rows, setOf("h_1"), false).map { it.chapterId })
        assertEquals(2, com.abhinavxt.novelforge.ui.viewmodel.filterHeldRows(rows, setOf("h_1"), true).size)
    }
}
