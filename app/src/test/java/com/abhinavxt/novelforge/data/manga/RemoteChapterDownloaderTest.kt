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
import kotlinx.coroutines.async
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
}
