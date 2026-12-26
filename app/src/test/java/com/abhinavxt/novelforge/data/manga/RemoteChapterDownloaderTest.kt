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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import java.io.IOException
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class RemoteChapterDownloaderTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: AppDatabase
    private lateinit var filesDir: File

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 1, 2)
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 1)

    private class FakeSource(var resolveCalls: AtomicInteger = AtomicInteger(), val pages: () -> List<PageRequest>?) : PageSource {
        override val id = "fake"
        override val name = "Fake"
        override val baseUrl = "https://x"
        override suspend fun search(query: String) = emptyList<NovelPreview>()
        override suspend fun getPopular(page: Int) = emptyList<NovelPreview>()
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? = null
        override suspend fun getChapterPages(chapterUrl: String): List<PageRequest>? {
            resolveCalls.incrementAndGet()
            return pages()
        }
    }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        filesDir = java.nio.file.Files.createTempDirectory("rcd").toFile()
        runBlocking {
            db.novelDao().insertNovel(NovelEntity("n", "Book", "", null, "", "fake", "", 1))
            db.chapterDao().insertChapters(listOf(ChapterEntity("c1", "n", 1, "One", "ch/1")))
        }
    }

    @After
    fun tearDown() {
        db.close()
        filesDir.deleteRecursively()
    }

    private fun downloader(
        source: PageSource,
        maxPageBytes: Long = 1024,
        http: ImageHttp,
    ) = RemoteChapterDownloader(filesDir, db, { source }, http, { Pair(100, 200) }, maxPageBytes)

    private fun okHttp(body: (PageRequest) -> ByteArray = { jpeg }) = ImageHttp { req, dest, _ ->
        dest.writeBytes(body(req)); ImageResult(200)
    }

    private fun pages(n: Int) = (1..n).map { PageRequest("https://img/$it.jpg", mapOf("User-Agent" to "NovelForge")) }

    private fun noStaging() = assertFalse(File(filesDir, "manga/.staging").exists())

    @Test
    fun happyPathWritesFilesRowsAndFlag() = runBlocking {
        val seen = CopyOnWriteArrayList<PageRequest>()
        val d = downloader(FakeSource { pages(4) }, http = ImageHttp { req, dest, _ ->
            seen += req
            dest.writeBytes(if (req.url.endsWith("2.jpg")) png else jpeg); ImageResult(200)
        })
        assertTrue(d.download("n", "c1", "ch/1").ok)

        val rows = db.mangaPageDao().pagesForChapter("c1")
        assertEquals(4, rows.size)
        assertEquals(listOf(0, 1, 2, 3), rows.map { it.pageIndex })
        val key = RemoteChapterDownloader.chapterKey("c1")
        assertEquals("r/$key/0001.jpg", rows[0].fileName)
        assertEquals("r/$key/0002.png", rows[1].fileName)
        assertEquals(100 to 200, rows[0].width to rows[0].height)
        rows.forEach { assertTrue(File(filesDir, "manga/n/${it.fileName}").isFile) }
        assertTrue(db.chapterDao().isDownloaded("c1")!!)
        assertNull(db.chapterDao().getChapterById("c1")!!.content)
        noStaging()
        // Headers from the PageRequest reach the transport.
        assertEquals(4, seen.size)
        assertTrue(seen.all { it.headers["User-Agent"] == "NovelForge" })
    }

    @Test
    fun reportsPagesDoneOutOfTotal() = runBlocking {
        val reports = CopyOnWriteArrayList<Pair<Int, Int>>()
        val d = downloader(FakeSource { pages(4) }, http = okHttp { jpeg })
        assertTrue(d.download("n", "c1", "ch/1") { done, total -> reports += done to total }.ok)
        assertEquals(0 to 4, reports.first())
        assertEquals(listOf(0, 1, 2, 3, 4), reports.map { it.first }.sorted())
        assertTrue(reports.all { it.second == 4 })
    }

    @Test
    fun badMagicBytesRejectChapter() = runBlocking {
        val d = downloader(FakeSource { pages(2) }, http = okHttp { if (it.url.endsWith("2.jpg")) "<html>nope nope</html>".toByteArray() else jpeg })
        val out = d.download("n", "c1", "ch/1")
        assertFalse(out.ok)
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        assertFalse(db.chapterDao().isDownloaded("c1")!!)
        assertFalse(File(filesDir, "manga/n").exists())
        noStaging()
    }

    @Test
    fun oversizedPageRejectsChapter() = runBlocking {
        val big = jpeg + ByteArray(2000)
        val d = downloader(FakeSource { pages(2) }, maxPageBytes = 1024, http = okHttp { if (it.url.endsWith("2.jpg")) big else jpeg })
        assertFalse(d.download("n", "c1", "ch/1").ok)
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        noStaging()
    }

    @Test
    fun expiryReResolvesOnceAndResumes() = runBlocking {
        val gen = AtomicInteger()
        val source = FakeSource {
            val g = gen.incrementAndGet()
            (1..5).map { PageRequest("https://img/g$g/$it.jpg") }
        }
        val fetched = CopyOnWriteArrayList<String>()
        val d = downloader(source, http = ImageHttp { req, dest, _ ->
            if (req.url.startsWith("https://img/g1/") && req.url.endsWith("/3.jpg")) return@ImageHttp ImageResult(403)
            fetched += req.url; dest.writeBytes(jpeg); ImageResult(200)
        })
        assertTrue(d.download("n", "c1", "ch/1").ok)
        assertEquals(2, source.resolveCalls.get())
        assertEquals(5, db.mangaPageDao().pagesForChapter("c1").size)
        assertTrue(fetched.contains("https://img/g2/3.jpg"))
        assertFalse(fetched.contains("https://img/g1/3.jpg"))
        noStaging()
    }

    @Test
    fun secondExpiryFailsWithoutRows() = runBlocking {
        val source = FakeSource { pages(5) }
        val d = downloader(source, http = ImageHttp { req, dest, _ ->
            if (req.url.endsWith("3.jpg")) ImageResult(410) else { dest.writeBytes(jpeg); ImageResult(200) }
        })
        assertFalse(d.download("n", "c1", "ch/1").ok)
        assertEquals(2, source.resolveCalls.get())
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        assertFalse(db.chapterDao().isDownloaded("c1")!!)
        noStaging()
        assertFalse(File(filesDir, "manga/n").exists())
    }

    @Test
    fun concurrentCallsDownloadOnce() = runBlocking {
        val calls = AtomicInteger()
        val source = FakeSource { pages(3) }
        val d = downloader(source, http = ImageHttp { _, dest, _ ->
            calls.incrementAndGet(); Thread.sleep(30); dest.writeBytes(jpeg); ImageResult(200)
        })
        val results = (1..4).map { async { d.download("n", "c1", "ch/1") } }.map { it.await() }
        assertTrue(results.all { it.ok })
        assertEquals(3, calls.get())
        assertEquals(1, source.resolveCalls.get())
        assertEquals(3, db.mangaPageDao().pagesForChapter("c1").size)
    }

    @Test
    fun deleteRemovesRowsFolderAndFlag() = runBlocking {
        val d = downloader(FakeSource { pages(2) }, http = okHttp())
        assertTrue(d.download("n", "c1", "ch/1").ok)
        val dir = File(filesDir, "manga/n/r/${RemoteChapterDownloader.chapterKey("c1")}")
        assertTrue(dir.isDirectory)
        d.delete("n", "c1")
        assertFalse(dir.exists())
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        assertFalse(db.chapterDao().isDownloaded("c1")!!)
    }

    @Test
    fun twoInstancesDownloadOnce() = runBlocking {
        val calls = AtomicInteger()
        val http = ImageHttp { _, dest, _ -> calls.incrementAndGet(); Thread.sleep(30); dest.writeBytes(jpeg); ImageResult(200) }
        val source = FakeSource { pages(3) }
        val a = downloader(source, http = http)
        val b = downloader(source, http = http)
        val results = listOf(async { a.download("n", "c1", "ch/1") }, async { b.download("n", "c1", "ch/1") }).map { it.await() }
        assertTrue(results.all { it.ok })
        assertEquals(3, calls.get())
        val rows = db.mangaPageDao().pagesForChapter("c1")
        assertEquals(3, rows.size)
        rows.forEach { assertTrue(File(filesDir, "manga/n/${it.fileName}").isFile) }
    }

    @Test
    fun sweepRemovesLeftoverStaging() {
        val leftover = File(filesDir, "manga/.staging/remote/old/0001.part").apply { parentFile!!.mkdirs(); writeBytes(jpeg) }
        RemoteChapterDownloader.sweepStaging(filesDir)
        assertFalse(leftover.exists())
        noStaging()
    }

    @Test
    fun sweepKeepsAnImportersStagingDir() {
        val importing = File(filesDir, "manga/.staging/raw-1/page.jpg").apply { parentFile!!.mkdirs(); writeBytes(jpeg) }
        RemoteChapterDownloader.sweepStaging(filesDir)
        assertTrue(importing.isFile)
    }

    @Test
    fun lowFreeSpaceFailsCleanly() = runBlocking {
        val d = RemoteChapterDownloader(filesDir, db, { FakeSource { pages(2) } }, okHttp(), { Pair(1, 1) }, 1024, freeSpace = { 0L })
        val out = d.download("n", "c1", "ch/1")
        assertFalse(out.ok)
        assertEquals("Not enough free storage", out.error)
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        noStaging()
    }

    @Test
    fun chapterTotalCapFailsCleanly() = runBlocking {
        val d = RemoteChapterDownloader(filesDir, db, { FakeSource { pages(3) } }, okHttp(), { Pair(1, 1) }, 1024, maxChapterBytes = 30)
        val out = d.download("n", "c1", "ch/1")
        assertFalse(out.ok)
        assertEquals("Chapter is too large", out.error)
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        noStaging()
    }

    @Test
    fun retryAfterHonouredOnceAndCapped() = runBlocking {
        val pauses = CopyOnWriteArrayList<Long>()
        val n = AtomicInteger()
        val d = RemoteChapterDownloader(filesDir, db, { FakeSource { pages(1) } },
            { _, dest, _ -> if (n.incrementAndGet() == 1) ImageResult(429, 500) else { dest.writeBytes(jpeg); ImageResult(200) } },
            { Pair(1, 1) }, 1024, pause = { pauses += it })
        assertTrue(d.download("n", "c1", "ch/1").ok)
        assertEquals(listOf(30_000L), pauses) // 500 s capped to 30 s
        assertEquals(2, n.get())
    }

    @Test
    fun secondRateLimitFails() = runBlocking {
        val pauses = CopyOnWriteArrayList<Long>()
        val d = RemoteChapterDownloader(filesDir, db, { FakeSource { pages(1) } },
            { _, _, _ -> ImageResult(429, 2) }, { Pair(1, 1) }, 1024, pause = { pauses += it })
        val out = d.download("n", "c1", "ch/1")
        assertFalse(out.ok)
        assertEquals(listOf(2_000L), pauses)
        noStaging()
    }

    @Test
    fun pageCountChangeOnReResolveFails() = runBlocking {
        val gen = AtomicInteger()
        val source = FakeSource { if (gen.incrementAndGet() == 1) pages(5) else pages(4) }
        val d = downloader(source, http = ImageHttp { req, dest, _ ->
            if (req.url.endsWith("3.jpg") && gen.get() == 1) ImageResult(403) else { dest.writeBytes(jpeg); ImageResult(200) }
        })
        assertFalse(d.download("n", "c1", "ch/1").ok)
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        noStaging()
    }

    // The real OkHttpImageHttp against a client whose interceptor fabricates the response.
    private fun fakeClient(respond: (Interceptor.Chain) -> Response) =
        OkHttpClient.Builder().addInterceptor { respond(it) }.build()

    private fun Interceptor.Chain.reply(code: Int, body: ResponseBody, vararg headers: Pair<String, String>) =
        Response.Builder().request(request()).protocol(Protocol.HTTP_1_1).code(code).message("m").body(body)
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()

    private class StreamBody(private val bytes: ByteArray, private val length: Long) : ResponseBody() {
        override fun contentType(): MediaType? = null
        override fun contentLength() = length
        override fun source(): BufferedSource = Buffer().write(bytes)
    }

    @Test
    fun okHttpImageHttpCapsStreamedAndDeclaredSize() = runBlocking {
        val dest = File(filesDir, "x.part")
        val big = ByteArray(5000)
        val unknown = OkHttpImageHttp { fakeClient { it.reply(200, StreamBody(big, -1)) } }
        assertThrows(IOException::class.java) { runBlocking { unknown.fetch(PageRequest("https://img/a.jpg"), dest, 1024) } }
        val declared = OkHttpImageHttp { fakeClient { it.reply(200, StreamBody(big, 5000)) } }
        assertThrows(IOException::class.java) { runBlocking { declared.fetch(PageRequest("https://img/a.jpg"), dest, 1024) } }
        val ok = OkHttpImageHttp { fakeClient { it.reply(200, StreamBody(jpeg, jpeg.size.toLong())) } }
        assertEquals(200, ok.fetch(PageRequest("https://img/a.jpg"), dest, 1024).status)
        assertEquals(jpeg.size.toLong(), dest.length())
    }

    @Test
    fun imageCallSkipsTheSharedRetry() {
        val attempts = AtomicInteger()
        val client = com.abhinavxt.novelforge.data.source.SourceHttp.client.newBuilder()
            .addInterceptor { attempts.incrementAndGet(); throw IOException("reset") }.build()
        val http = OkHttpImageHttp { client }
        assertThrows(IOException::class.java) { runBlocking { http.fetch(PageRequest("https://img/a.jpg"), File(filesDir, "r.part"), 1024) } }
        assertEquals(1, attempts.get())
    }

    @Test
    fun okHttpImageHttpReadsRetryAfter() = runBlocking {
        val http = OkHttpImageHttp { fakeClient { it.reply(429, StreamBody(ByteArray(0), 0), "Retry-After" to " 7 ") } }
        val r = http.fetch(PageRequest("https://img/a.jpg"), File(filesDir, "y.part"), 1024)
        assertEquals(429, r.status)
        assertEquals(7L, r.retryAfterSeconds)
    }

    @Test
    fun cancellingMidChapterCancelsCallAndCleansUp() {
        val started = CountDownLatch(1)
        val sawCancel = CountDownLatch(1)
        val client = fakeClient { chain ->
            started.countDown()
            while (!chain.call().isCanceled()) Thread.sleep(10)
            sawCancel.countDown()
            throw IOException("Canceled")
        }
        val d = RemoteChapterDownloader(filesDir, db, { FakeSource { pages(2) } }, OkHttpImageHttp { client }, { Pair(1, 1) }, 1024)
        runBlocking {
            val job = launch(Dispatchers.Default) { d.download("n", "c1", "ch/1") }
            started.await()
            withTimeout(10_000) { job.cancel(); job.join() }
            assertTrue(job.isCancelled)
            assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
            assertFalse(db.chapterDao().isDownloaded("c1")!!)
        }
        assertTrue(sawCancel.await(5, java.util.concurrent.TimeUnit.SECONDS))
        noStaging()
    }

    private suspend fun addSecondBook() {
        db.novelDao().insertNovel(NovelEntity("m", "Other", "", null, "", "fake", "", 1))
        db.chapterDao().insertChapters(listOf(ChapterEntity("c2", "m", 1, "One", "ch/2")))
    }

    @Test
    fun deleteBookRemovesItsFilesAndRowsOnly() = runBlocking {
        addSecondBook()
        val d = downloader(FakeSource { pages(2) }, http = okHttp { jpeg })
        assertTrue(d.download("n", "c1", "ch/1").ok)
        assertTrue(d.download("m", "c2", "ch/2").ok)

        d.deleteBook("n")

        assertFalse(File(filesDir, "manga/n").exists())
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        val kept = db.mangaPageDao().pagesForChapter("c2")
        assertEquals(2, kept.size)
        kept.forEach { assertTrue(File(filesDir, "manga/m/${it.fileName}").isFile) }
    }

    @Test
    fun staleDownloadAfterBookRemovalCreatesNothingAndReAddWorks() = runBlocking {
        val d = downloader(FakeSource { pages(2) }, http = okHttp { jpeg })
        // The book leaves the library: rows first, then its files.
        db.novelDao().deleteNovelById("n")
        db.chapterDao().deleteChaptersForNovel("n")
        d.deleteBook("n")

        // A worker that read its queue row before the removal now runs.
        assertFalse(d.download("n", "c1", "ch/1").ok)
        assertFalse(File(filesDir, "manga/n").exists())
        assertTrue(db.mangaPageDao().pagesForNovel("n").isEmpty())
        assertEquals(0, RemoteChapterDownloader.holdersForTests("c1"))

        // Re-adding the book works normally and its files stay.
        db.novelDao().insertNovel(NovelEntity("n", "Book", "", null, "", "fake", "", 1))
        db.chapterDao().insertChapters(listOf(ChapterEntity("c1", "n", 1, "One", "ch/1")))
        assertTrue(d.download("n", "c1", "ch/1").ok)
        val rows = db.mangaPageDao().pagesForChapter("c1")
        assertEquals(2, rows.size)
        rows.forEach { assertTrue(File(filesDir, "manga/n/${it.fileName}").isFile) }
    }

    @Test
    fun downloadRacingDeleteBookLeavesNoFilesForARemovedBook() = runBlocking {
        repeat(25) { i ->
            val d = downloader(FakeSource { pages(3) }, http = okHttp { jpeg })
            val dl = async(Dispatchers.IO) { d.download("n", "c1", "ch/1") }
            db.novelDao().deleteNovelById("n")
            db.chapterDao().deleteChaptersForNovel("n")
            withTimeout(10_000) { d.deleteBook("n") }
            withTimeout(10_000) { dl.await() }
            // Whatever the interleaving, nothing of the removed book remains once both are done.
            assertFalse("round $i", File(filesDir, "manga/n").exists())
            assertTrue("round $i", db.mangaPageDao().pagesForNovel("n").isEmpty())
            assertEquals(0, RemoteChapterDownloader.holdersForTests("c1"))
            db.novelDao().insertNovel(NovelEntity("n", "Book", "", null, "", "fake", "", 1))
            db.chapterDao().insertChapters(listOf(ChapterEntity("c1", "n", 1, "One", "ch/1")))
        }
    }

    @Test
    fun deleteBookStopsALiveSessionFirst() = runBlocking {
        val started = CountDownLatch(1)
        val d = downloader(FakeSource { pages(3) }, http = ImageHttp { _, dest, _ ->
            dest.writeBytes(jpeg); started.countDown(); kotlinx.coroutines.awaitCancellation()
        })
        val session = d.open("n", "c1", "ch/1")
        assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))

        withTimeout(10_000) { d.deleteBook("n") }

        assertFalse(File(filesDir, "manga/n").exists())
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        assertEquals(0, RemoteChapterDownloader.holdersForTests("c1"))
        session.release()
    }

    @Test
    fun sweepOrphansRemovesCommittedDirsOfGoneChaptersOnly() {
        fun page(book: String, chapterId: String): File =
            File(filesDir, "manga/$book/r/${RemoteChapterDownloader.chapterKey(chapterId)}/0001.jpg")
                .also { it.parentFile!!.mkdirs(); it.writeBytes(jpeg) }
        val live = page("n", "c1")
        val orphan = page("n", "gone")
        val orphanBook = page("old", "gone2")
        val local = File(filesDir, "manga/local_x/0001.jpg").also { it.parentFile!!.mkdirs(); it.writeBytes(jpeg) }

        RemoteChapterDownloader.sweepOrphans(filesDir, listOf("c1"))

        assertTrue(live.isFile)
        assertFalse(orphan.parentFile!!.exists())
        assertFalse(File(filesDir, "manga/old").exists())
        assertTrue(local.isFile)
    }
}
