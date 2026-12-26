package com.abhinavxt.novelforge.data.manga

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.PageSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.yield
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChapterSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: AppDatabase
    private lateinit var filesDir: File
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 1, 2)
    private val resolves = AtomicInteger()
    private var pageCount = 12

    private val source = object : PageSource {
        override val id = "fake"
        override val name = "Fake"
        override val baseUrl = "https://x"
        override suspend fun search(query: String) = emptyList<NovelPreview>()
        override suspend fun getPopular(page: Int) = emptyList<NovelPreview>()
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? = null
        override suspend fun getChapterPages(chapterUrl: String): List<PageRequest>? {
            val g = resolves.incrementAndGet()
            return (1..pageCount).map { PageRequest("https://img/g$g/$it.jpg") }
        }
    }

    @Before
    fun setUp() {
        RemoteChapterDownloader.resetLocksForTests()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        filesDir = java.nio.file.Files.createTempDirectory("cs").toFile()
        runBlocking {
            db.novelDao().insertNovel(NovelEntity("n", "Book", "", null, "", "fake", "", 1))
            db.chapterDao().insertChapters(listOf(ChapterEntity("c1", "n", 1, "One", "ch/1")))
        }
    }

    @After
    fun tearDown() {
        RemoteChapterDownloader.resetLocksForTests()
        db.close()
        filesDir.deleteRecursively()
    }

    private fun d(http: ImageHttp) = RemoteChapterDownloader(filesDir, db, { source }, http, { 1 to 1 }, 1024)

    private fun pageNo(r: PageRequest) = r.url.substringAfterLast('/').removeSuffix(".jpg").toInt()

    private suspend fun until(what: String, cond: () -> Boolean) = withTimeout(10_000) { while (!cond()) delay(5) }

    private val ok = ImageHttp { _, dest, _ -> dest.writeBytes(jpeg); ImageResult(200) }

    @Test
    fun pageListIsExposedBeforeAnyImage() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val s = d { _, dest, _ -> gate.await(); dest.writeBytes(jpeg); ImageResult(200) }.open("n", "c1", "ch/1")
        until("list") { s.pages.value.size == 12 }
        assertTrue(s.pages.value.none { it is PageLoad.Ready })
        assertEquals(SessionStatus.LOADING, s.status.value)
        gate.complete(Unit)
        assertEquals(SessionStatus.COMPLETE, s.await())
        assertTrue(s.pages.value.all { it is PageLoad.Ready })
        s.release()
    }

    @Test
    fun fetchOrderFollowsFocusForwardFirst() = runBlocking {
        val order = CopyOnWriteArrayList<Int>()
        val gates = java.util.concurrent.ConcurrentHashMap<Int, CompletableDeferred<Unit>>()
        val s = d { req, dest, _ ->
            val n = pageNo(req)
            val g = gates.getOrPut(n) { CompletableDeferred() }
            order += n
            g.await()
            dest.writeBytes(jpeg); ImageResult(200)
        }.open("n", "c1", "ch/1")
        until("first four") { order.size == 4 }
        assertEquals(setOf(1, 2, 3, 4), order.toSet())
        s.focus(8) // 0-based: page 9
        // Finish the in-flight pages one at a time, so each completion triggers exactly one pick and the
        // picker's order is observable (starts from parallel workers would otherwise be recorded racily).
        val inFlight = ArrayDeque(listOf(1, 2, 3, 4))
        var started = 4
        while (inFlight.isNotEmpty()) {
            gates.getOrPut(inFlight.removeFirst()) { CompletableDeferred() }.complete(Unit)
            if (started < 12) {
                started++
                until("start $started") { order.size == started }
                inFlight.addLast(order[started - 1])
            }
        }
        s.await()
        // M8_READER_DESIGN.md: focus page first, then forward before backward (backward counts double),
        // ties forward: 11 and 8 are both distance 2 and 11 goes first.
        assertEquals(listOf(9, 10, 11, 8, 12, 7, 6, 5), order.toList().drop(4))
        s.release()
    }

    @Test
    fun aBrowserCheckOnAnyPageIsReportedByTypeEvenWhenAnotherPageFailedFirst() = runBlocking {
        val s = d { req, dest, _ ->
            when (pageNo(req)) {
                2 -> ImageResult(500)
                5 -> throw com.abhinavxt.novelforge.data.source.net.BrowserCheckRequiredException()
                else -> { dest.writeBytes(jpeg); ImageResult(200) }
            }
        }.open("n", "c1", "ch/1")
        assertEquals(SessionStatus.INCOMPLETE, s.await())
        assertTrue(s.browserCheck)
        assertEquals(com.abhinavxt.novelforge.ui.viewmodel.BROWSER_CHECK_MESSAGE, s.error)
        s.release()
    }

    @Test
    fun retryingOnePageKeepsTheBrowserCheckWhileAnotherPageStillHoldsIt() = runBlocking {
        var fixed2 = false
        val s = d { req, dest, _ ->
            when {
                pageNo(req) == 5 -> throw com.abhinavxt.novelforge.data.source.net.BrowserCheckRequiredException()
                pageNo(req) == 2 && !fixed2 -> throw com.abhinavxt.novelforge.data.source.net.BrowserCheckRequiredException()
                else -> { dest.writeBytes(jpeg); ImageResult(200) }
            }
        }.open("n", "c1", "ch/1")
        assertEquals(SessionStatus.INCOMPLETE, s.await())
        assertTrue(s.browserCheck)
        fixed2 = true
        s.retry(1)
        until("page 2 ready") { s.pages.value[1] is PageLoad.Ready }
        until("settled") { s.status.value == SessionStatus.INCOMPLETE }
        assertTrue(s.pages.value[4] is PageLoad.Failed)
        assertTrue(s.browserCheck)
        s.release()
    }

    @Test
    fun failedPageDoesNotFailOthersAndRetryCompletes() = runBlocking {
        var broken = true
        val s = d { req, dest, _ ->
            if (pageNo(req) == 2 && broken) ImageResult(500) else { dest.writeBytes(jpeg); ImageResult(200) }
        }.open("n", "c1", "ch/1")
        assertEquals(SessionStatus.INCOMPLETE, s.await())
        assertEquals(11, s.pages.value.count { it is PageLoad.Ready })
        assertTrue(s.pages.value[1] is PageLoad.Failed)
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        broken = false
        s.retry(1)
        until("complete") { s.status.value == SessionStatus.COMPLETE }
        assertEquals(12, db.mangaPageDao().pagesForChapter("c1").size)
        // Fetched by a reader: temporary, not a download.
        assertFalse(db.chapterDao().isDownloaded("c1")!!)
        assertNotNull(db.chapterDao().readerCacheAt("c1"))
        s.release()
    }

    @Test
    fun readerAndWorkerShareOneSessionAndFetchOnce() = runBlocking {
        val calls = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val dl = d { _, dest, _ -> calls.incrementAndGet(); gate.await(); dest.writeBytes(jpeg); ImageResult(200) }
        val s = dl.open("n", "c1", "ch/1")
        val worker = async { dl.download("n", "c1", "ch/1") }
        until("loading") { calls.get() == 4 }
        gate.complete(Unit)
        assertTrue(worker.await().ok)
        assertEquals(12, calls.get())
        assertEquals(1, resolves.get())
        assertEquals(12, db.mangaPageDao().pagesForChapter("c1").size)
        s.release()
    }

    @Test
    fun lastReaderLeavingStopsFetching() = runBlocking {
        val calls = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val dl = d { _, dest, _ -> calls.incrementAndGet(); gate.await(); dest.writeBytes(jpeg); ImageResult(200) }
        val s = dl.open("n", "c1", "ch/1")
        until("started") { calls.get() == 4 }
        s.release()
        delay(200)
        gate.complete(Unit)
        delay(200)
        assertEquals(4, calls.get())
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        assertFalse(db.chapterDao().isDownloaded("c1")!!)
    }

    @Test
    fun workerHeldSessionSurvivesReaderLeaving() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val dl = d { _, dest, _ -> calls.incrementAndGet(); gate.await(); dest.writeBytes(jpeg); ImageResult(200) }
        val s = dl.open("n", "c1", "ch/1")
        val worker = async { dl.download("n", "c1", "ch/1") }
        until("started") { calls.get() == 4 }
        s.release()
        delay(100)
        gate.complete(Unit)
        assertTrue(worker.await().ok)
        assertEquals(12, db.mangaPageDao().pagesForChapter("c1").size)
    }

    @Test
    fun reopenReusesPagesOnDisk() = runBlocking {
        val calls = AtomicInteger()
        val stopAfter = CompletableDeferred<Unit>()
        val dl = d { _, dest, _ ->
            if (calls.incrementAndGet() > 4) stopAfter.await()
            dest.writeBytes(jpeg); ImageResult(200)
        }
        val s = dl.open("n", "c1", "ch/1")
        until("four ready") { s.pages.value.count { it is PageLoad.Ready } == 4 }
        s.release()
        delay(200)
        val s2 = d(ok).open("n", "c1", "ch/1")
        until("resumed") { s2.pages.value.size == 12 }
        assertEquals(SessionStatus.COMPLETE, s2.await())
        s2.release()
    }

    @Test
    fun deleteDuringLoadLeavesNothing() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val dl = d { _, dest, _ -> calls.incrementAndGet(); gate.await(); dest.writeBytes(jpeg); ImageResult(200) }
        val s = dl.open("n", "c1", "ch/1")
        until("started") { calls.get() == 4 }
        dl.delete("n", "c1")
        gate.complete(Unit)
        delay(100)
        assertEquals(4, calls.get())
        assertEquals(SessionStatus.FAILED, s.status.value)
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        assertFalse(File(filesDir, "manga/n").exists())
        s.release()
    }

    @Test
    fun userRetryReArmsOneMoreReResolve() = runBlocking {
        // Page 3 expires in generations 1 and 2 (two expiries -> Failed), then works in generation 3.
        val s = d { req, dest, _ ->
            val gen = req.url.substringAfter("/g").substringBefore('/').toInt()
            if (pageNo(req) == 3 && gen < 3) ImageResult(403) else { dest.writeBytes(jpeg); ImageResult(200) }
        }.open("n", "c1", "ch/1")
        assertEquals(SessionStatus.INCOMPLETE, s.await())
        assertEquals(2, resolves.get())
        s.retry(null)
        until("complete") { s.status.value == SessionStatus.COMPLETE }
        assertEquals(3, resolves.get())
        s.release()
    }

    @Test
    fun openRacingDeleteNeverLeavesFlagWithoutFiles() = runBlocking {
        val dl = d(ok)
        repeat(15) {
            assertTrue(dl.download("n", "c1", "ch/1").ok)
            val del = async(Dispatchers.Default) { dl.delete("n", "c1") }
            val opened = async(Dispatchers.Default) { dl.open("n", "c1", "ch/1") }
            del.await()
            val s = opened.await()
            s.await()
            s.release()
            delay(30)
            val dir = dl.chapterDir("n", "c1")
            if (db.chapterDao().isDownloaded("c1") == true) {
                db.mangaPageDao().pagesForChapter("c1").forEach { assertTrue(File(File(filesDir, "manga/n"), it.fileName).exists()) }
            }
            dl.delete("n", "c1")
            assertFalse(dir.exists())
        }
    }

    @Test
    fun retryWhileStillLoadingEndsComplete() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var broken = true
        val s = d { req, dest, _ ->
            if (pageNo(req) == 12) gate.await()
            if (pageNo(req) == 2 && broken) ImageResult(500) else { dest.writeBytes(jpeg); ImageResult(200) }
        }.open("n", "c1", "ch/1")
        until("page 2 failed") { s.pages.value.getOrNull(1) is PageLoad.Failed }
        broken = false
        s.retry(1)
        gate.complete(Unit)
        until("complete") { s.status.value == SessionStatus.COMPLETE }
        assertEquals(12, db.mangaPageDao().pagesForChapter("c1").size)
        s.release()
    }

    @Test
    fun cancelledOpenGivesItsHoldBack() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val dl = d { _, dest, _ -> gate.await(); dest.writeBytes(jpeg); ImageResult(200) }
        repeat(30) {
            val j = async(Dispatchers.Default) { dl.open("n", "c1", "ch/1") }
            yield()
            j.cancel()
            runCatching { j.await() }.getOrNull()?.release()
        }
        delay(300)
        gate.complete(Unit)
        delay(300)
        assertFalse(db.chapterDao().isDownloaded("c1")!!)
    }

    @Test
    fun doubleReleaseDoesNotDropAnotherHolder() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val dl = d { _, dest, _ -> calls.incrementAndGet(); gate.await(); dest.writeBytes(jpeg); ImageResult(200) }
        val a = dl.open("n", "c1", "ch/1")
        val worker = async { dl.download("n", "c1", "ch/1") }
        until("started") { calls.get() == 4 }
        a.release(); a.release(); a.release()
        delay(100)
        gate.complete(Unit)
        assertTrue(withTimeout(10_000) { worker.await() }.ok)
        assertEquals(12, db.mangaPageDao().pagesForChapter("c1").size)
    }

    @Test
    fun stoppedSessionReachesFinalStatus() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val s = d { _, dest, _ -> gate.await(); dest.writeBytes(jpeg); ImageResult(200) }.open("n", "c1", "ch/1")
        until("list") { s.pages.value.size == 12 }
        s.release()
        assertEquals(SessionStatus.FAILED, withTimeout(10_000) { s.await() })
    }

    @Test
    fun scanDiskKeepsValidFileAndDeletesStaleOnes() = runBlocking {
        val dl = d(ok)
        assertTrue(dl.download("n", "c1", "ch/1").ok) // runs the one-time orphan sweep first
        db.mangaPageDao().deleteForChapter("c1"); db.chapterDao().deleteDownload("c1")
        val dir = dl.chapterDir("n", "c1")
        File(dir, "0001.jpg").delete()
        File(dir, "0001.png").writeBytes(byteArrayOf(1, 2, 3)) // stale, not an image
        File(dir, "0001.jpg").writeBytes(jpeg)
        val s = dl.open("n", "c1", "ch/1")
        until("list") { s.pages.value.size == 12 }
        assertTrue((s.pages.value[0] as? PageLoad.Ready)?.fileName?.endsWith("0001.jpg") == true)
        assertEquals(SessionStatus.COMPLETE, s.await())
        assertFalse(File(dir, "0001.png").exists())
        s.release()
    }

    @Test
    fun workerAttachingToIncompleteReaderSessionRetries() = runBlocking {
        var broken = true
        val dl = d { req, dest, _ ->
            if (pageNo(req) == 2 && broken) ImageResult(500) else { dest.writeBytes(jpeg); ImageResult(200) }
        }
        val s = dl.open("n", "c1", "ch/1")
        assertEquals(SessionStatus.INCOMPLETE, s.await())
        broken = false
        assertTrue(withTimeout(10_000) { dl.download("n", "c1", "ch/1") }.ok)
        assertEquals(12, db.mangaPageDao().pagesForChapter("c1").size)
        s.release()
    }

    private fun retrying(pauses: MutableList<Long>, http: ImageHttp) =
        RemoteChapterDownloader(filesDir, db, { source }, http, { 1 to 1 }, 1024, pause = { pauses += it })

    @Test
    fun transientFailureIsRetriedAndThePageBecomesReady() = runBlocking {
        pageCount = 1
        val calls = AtomicInteger()
        val pauses = CopyOnWriteArrayList<Long>()
        val s = retrying(pauses) { _, dest, _ ->
            when (calls.incrementAndGet()) {
                1 -> throw java.net.SocketException("Software caused connection abort")
                2 -> throw java.net.SocketTimeoutException("timeout")
                else -> { dest.writeBytes(jpeg); ImageResult(200) }
            }
        }.open("n", "c1", "ch/1")
        assertEquals(SessionStatus.COMPLETE, s.await())
        assertEquals(3, calls.get())
        assertEquals(listOf(500L, 1500L), pauses.toList())
        s.release()
    }

    @Test
    fun retriesStopAfterTwoAndTheMessageIsFriendly() = runBlocking {
        pageCount = 1
        val calls = AtomicInteger()
        val s = retrying(CopyOnWriteArrayList()) { _, _, _ ->
            calls.incrementAndGet(); throw java.net.SocketException("Software caused connection abort")
        }.open("n", "c1", "ch/1")
        assertEquals(SessionStatus.INCOMPLETE, s.await())
        assertEquals(3, calls.get())
        assertEquals(com.abhinavxt.novelforge.ui.viewmodel.CONNECTION_DROPPED_MESSAGE, s.error)
        s.release()
    }

    @Test
    fun cancellationAndNotFoundAreNotRetried() = runBlocking {
        pageCount = 1
        val pauses = CopyOnWriteArrayList<Long>()
        val calls = AtomicInteger()
        val cancelled = retrying(pauses) { _, _, _ ->
            calls.incrementAndGet(); throw kotlinx.coroutines.CancellationException("gone")
        }.open("n", "c1", "ch/1")
        until("called") { calls.get() == 1 }
        delay(100)
        assertEquals(1, calls.get())
        cancelled.release()
        RemoteChapterDownloader.resetLocksForTests()

        calls.set(0)
        val missing = retrying(pauses) { _, _, _ -> calls.incrementAndGet(); ImageResult(404) }.open("n", "c1", "ch/1")
        assertEquals(SessionStatus.INCOMPLETE, missing.await())
        assertEquals(2, calls.get()) // once per resolved link list, no per-page retry
        assertTrue(pauses.isEmpty())
        missing.release()
    }

    @Test
    fun serverErrorIsRetriedBySession() = runBlocking {
        pageCount = 1
        val calls = AtomicInteger()
        val pauses = CopyOnWriteArrayList<Long>()
        val s = retrying(pauses) { _, dest, _ ->
            if (calls.incrementAndGet() == 1) ImageResult(503) else { dest.writeBytes(jpeg); ImageResult(200) }
        }.open("n", "c1", "ch/1")
        assertEquals(SessionStatus.COMPLETE, s.await())
        assertEquals(2, calls.get())
        assertEquals(listOf(500L), pauses.toList())
        s.release()
    }
}
