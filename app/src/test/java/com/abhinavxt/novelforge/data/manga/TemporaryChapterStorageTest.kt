package com.abhinavxt.novelforge.data.manga

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.DownloadQueue
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.DownloadQueueEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.database.ReadingProgressEntity
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.PageSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TemporaryChapterStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: AppDatabase
    private lateinit var filesDir: File
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 1, 2)
    private val http = AtomicInteger()

    private val source = object : PageSource {
        override val id = "fake"
        override val name = "Fake"
        override val baseUrl = "https://x"
        override suspend fun search(query: String) = emptyList<NovelPreview>()
        override suspend fun getPopular(page: Int) = emptyList<NovelPreview>()
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? = null
        override suspend fun getChapterPages(chapterUrl: String): List<PageRequest> =
            (1..3).map { PageRequest("https://img/${chapterUrl.hashCode()}/$it.jpg") }
    }

    private val ok = ImageHttp { _, dest, _ -> http.incrementAndGet(); dest.writeBytes(jpeg); ImageResult(200) }

    @Before
    fun setUp() {
        RemoteChapterDownloader.resetLocksForTests()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        filesDir = java.nio.file.Files.createTempDirectory("tmpch").toFile()
        runBlocking {
            db.novelDao().insertNovel(NovelEntity("n", "Book", "", null, "", "fake", "", 1))
            db.chapterDao().insertChapters((1..4).map { ChapterEntity("c$it", "n", it, "Ch $it", "ch/$it") })
        }
    }

    @After
    fun tearDown() {
        RemoteChapterDownloader.resetLocksForTests()
        db.close()
        filesDir.deleteRecursively()
    }

    private fun d(h: ImageHttp = ok) = RemoteChapterDownloader(filesDir, db, { source }, h, { 1 to 1 }, 1024)

    private suspend fun until(what: String, cond: suspend () -> Boolean) = withTimeout(10_000) { while (!cond()) delay(5) }

    private suspend fun readerFetch(dl: RemoteChapterDownloader, id: String) {
        val s = dl.open("n", id, "ch/${id.drop(1)}")
        assertEquals(SessionStatus.COMPLETE, s.await())
        s.release()
        until("released") { RemoteChapterDownloader.holdersForTests(id) == 0 }
    }

    @Test
    fun readerCommitIsCachedNotDownloaded() = runBlocking {
        readerFetch(d(), "c1")
        assertFalse(db.chapterDao().isDownloaded("c1")!!)
        assertNotNull(db.chapterDao().readerCacheAt("c1"))
        assertEquals(3, db.mangaPageDao().pagesForChapter("c1").size)
        assertTrue(db.chapterDao().getDownloadedChapterIds("n").isEmpty())
    }

    @Test
    fun workerCommitIsExplicit() = runBlocking {
        assertTrue(d().download("n", "c1", "ch/1").ok)
        assertTrue(db.chapterDao().isDownloaded("c1")!!)
        assertNull(db.chapterDao().readerCacheAt("c1"))
        assertEquals(listOf("c1"), db.chapterDao().getDownloadedChapterIds("n"))
    }

    @Test
    fun workerAttachingToLiveReaderSessionEndsExplicit() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val dl = d { _, dest, _ -> gate.await(); dest.writeBytes(jpeg); ImageResult(200) }
        val s = dl.open("n", "c1", "ch/1")
        val worker = async { dl.download("n", "c1", "ch/1") }
        until("worker attached") { RemoteChapterDownloader.holdersForTests("c1") == 2 }
        gate.complete(Unit)
        assertTrue(worker.await().ok)
        s.release()
        assertTrue(db.chapterDao().isDownloaded("c1")!!)
        assertNull(db.chapterDao().readerCacheAt("c1"))
    }

    @Test
    fun promoteMakesNoHttpCalls() = runBlocking {
        val dl = d()
        readerFetch(dl, "c1")
        val before = http.get()
        assertTrue(dl.download("n", "c1", "ch/1").ok)
        assertEquals(before, http.get())
        assertTrue(db.chapterDao().isDownloaded("c1")!!)
        assertNull(db.chapterDao().readerCacheAt("c1"))
        assertEquals(3, db.mangaPageDao().pagesForChapter("c1").size)
    }

    @Test
    fun openUsesCachedChapterWithoutFetching() = runBlocking {
        val dl = d()
        readerFetch(dl, "c1")
        val before = http.get()
        val s = dl.open("n", "c1", "ch/1")
        assertEquals(SessionStatus.COMPLETE, s.await())
        s.release()
        assertEquals(before, http.get())
    }

    @Test
    fun deleteTransientRemovesCachedFilesAndRows() = runBlocking {
        val dl = d()
        readerFetch(dl, "c1")
        assertTrue(dl.chapterDir("n", "c1").exists())
        assertEquals(listOf("c1"), dl.deleteTransient("n", listOf("c1")))
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        assertNull(db.chapterDao().readerCacheAt("c1"))
        assertFalse(dl.chapterDir("n", "c1").exists())
    }

    @Test
    fun deleteTransientSkipsExplicitQueuedAndLive() = runBlocking {
        val dl = d()
        assertTrue(dl.download("n", "c1", "ch/1").ok)
        readerFetch(dl, "c2"); readerFetch(dl, "c3")
        db.downloadQueueDao().insertAll(listOf(DownloadQueueEntity("c2", "n", "Book", 2, "Ch 2", "ch/2")))
        val gate = CompletableDeferred<Unit>()
        val live = d { _, dest, _ -> gate.await(); dest.writeBytes(jpeg); ImageResult(200) }.open("n", "c4", "ch/4")
        assertTrue(dl.deleteTransient("n", listOf("c1", "c2", "c4")).isEmpty())
        assertTrue(db.chapterDao().isDownloaded("c1")!!)
        assertEquals(3, db.mangaPageDao().pagesForChapter("c2").size)
        assertEquals(1, RemoteChapterDownloader.holdersForTests("c4"))
        gate.complete(Unit)
        live.release()
        assertEquals(listOf("c3"), dl.deleteTransient("n", listOf("c3")))
    }

    @Test
    fun sweepKeepsReadingChapterAndNext() = runBlocking {
        val dl = d()
        (1..4).forEach { readerFetch(dl, "c$it") }
        db.readingProgressDao().saveProgress(ReadingProgressEntity("n", "c2", 2, lastReadAt = 1L))
        dl.sweepTransient()
        assertEquals(listOf("c2", "c3"), db.chapterDao().getCachedChapterIds("n").sorted())
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        assertTrue(db.mangaPageDao().pagesForChapter("c4").isEmpty())
        assertEquals(3, db.mangaPageDao().pagesForChapter("c3").size)
    }

    @Test
    fun deleteTransientExceptKeepsListedOnly() = runBlocking {
        val dl = d()
        (1..3).forEach { readerFetch(dl, "c$it") }
        dl.deleteTransientExcept("n", setOf("c2"))
        assertEquals(listOf("c2"), db.chapterDao().getCachedChapterIds("n"))
    }

    @Test
    fun enqueueAcceptsCachedChapters() = runBlocking {
        readerFetch(d(), "c1")
        assertTrue(db.chapterDao().getDownloadedChapterIds("n").isEmpty())
        val added = DownloadQueue(db.downloadQueueDao(), db.chapterDao())
            .enqueue("n", "Book", listOf(Chapter(id = "c1", number = 1, title = "Ch 1", url = "ch/1")))
        assertEquals(1, added)
    }

    @Test
    fun addToLibraryKeepsDownloadFields() = runBlocking {
        db.chapterDao().updateDownloadStatus("c1", true, "text", 5L)
        readerFetch(d(), "c2")
        val novel = Novel(
            id = "n", title = "Book", author = "", coverUrl = null, description = "", source = "fake", status = "Ongoing",
            chapters = (1..4).map { Chapter(id = "c$it", number = it, title = "New $it", url = "new/$it") }
        )
        NovelRepository(db).addToLibrary(novel)
        val c1 = db.chapterDao().getChapterById("c1")!!
        assertTrue(c1.isDownloaded)
        assertEquals("text", c1.content)
        assertEquals(5L, c1.downloadedAt)
        assertEquals("New 1", c1.title)
        val c2 = db.chapterDao().getChapterById("c2")!!
        assertNotNull(c2.readerCacheAt)
        assertEquals("new/2", c2.url)
    }

    @Test
    fun migration32To33KeepsRowsAndAddsNullColumn() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(32) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE chapters (id TEXT NOT NULL PRIMARY KEY, novelId TEXT NOT NULL, number INTEGER NOT NULL, title TEXT NOT NULL, url TEXT NOT NULL, isDownloaded INTEGER NOT NULL, content TEXT, downloadedAt INTEGER)")
                        db.execSQL("INSERT INTO chapters VALUES ('a','n',1,'T','u',1,'txt',9)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                }).build()
        )
        val raw = helper.writableDatabase
        AppDatabase.MIGRATION_32_33.migrate(raw)
        raw.query("SELECT isDownloaded, content, downloadedAt, readerCacheAt FROM chapters WHERE id='a'").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
            assertEquals("txt", it.getString(1))
            assertEquals(9L, it.getLong(2))
            assertTrue(it.isNull(3))
        }
        helper.close()
    }
}
