package com.abhinavxt.novelforge.data.manga

import android.app.Application
import androidx.room.Room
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

    /** Records every update that leaves a chapter flagged as reader cache, so tests see the commit itself, not what promote() repairs. */
    private fun auditCachedWrites() {
        val raw = db.openHelper.writableDatabase
        raw.execSQL("CREATE TABLE IF NOT EXISTS cache_audit (id TEXT NOT NULL)")
        raw.execSQL("CREATE TRIGGER IF NOT EXISTS cache_audit_t AFTER UPDATE ON chapters WHEN NEW.readerCacheAt IS NOT NULL BEGIN INSERT INTO cache_audit VALUES (NEW.id); END")
    }

    private fun cachedWrites(): Int =
        db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM cache_audit").use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun workerAttachingToLiveReaderSessionCommitsExplicit() = runBlocking {
        auditCachedWrites()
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
        // The commit itself was explicit; promote() was not needed to repair it.
        assertEquals(0, cachedWrites())
    }

    @Test
    fun cancelledWorkerHoldLeavesReaderCommitTemporary() = runBlocking {
        auditCachedWrites()
        val gate = CompletableDeferred<Unit>()
        val dl = d { _, dest, _ -> gate.await(); dest.writeBytes(jpeg); ImageResult(200) }
        val s = dl.open("n", "c1", "ch/1")
        val worker = async { dl.download("n", "c1", "ch/1") }
        until("worker attached") { RemoteChapterDownloader.holdersForTests("c1") == 2 }
        worker.cancel()
        until("worker left") { RemoteChapterDownloader.holdersForTests("c1") == 1 }
        gate.complete(Unit)
        assertEquals(SessionStatus.COMPLETE, s.await())
        s.release()
        assertFalse(db.chapterDao().isDownloaded("c1")!!)
        assertNotNull(db.chapterDao().readerCacheAt("c1"))
        assertEquals(1, cachedWrites())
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
        readerFetch(dl, "c2"); readerFetch(dl, "c3"); readerFetch(dl, "c4")
        db.downloadQueueDao().insertAll(listOf(DownloadQueueEntity("c2", "n", "Book", 2, "Ch 2", "ch/2")))
        // c4 is cached and shown by a reader: in use, so it must survive.
        val live = dl.open("n", "c4", "ch/4")
        assertTrue(dl.deleteTransient("n", listOf("c1", "c2", "c4")).isEmpty())
        assertTrue(db.chapterDao().isDownloaded("c1")!!)
        assertEquals(3, db.mangaPageDao().pagesForChapter("c2").size)
        assertEquals(3, db.mangaPageDao().pagesForChapter("c4").size)
        assertTrue(dl.chapterDir("n", "c4").exists())
        live.release()
        assertEquals(listOf("c3", "c4"), dl.deleteTransient("n", listOf("c3", "c4")).sorted())
    }

    @Test
    fun deleteTransientSkipsInFlightSession() = runBlocking {
        val dl = d()
        val gate = CompletableDeferred<Unit>()
        val live = d { _, dest, _ -> gate.await(); dest.writeBytes(jpeg); ImageResult(200) }.open("n", "c4", "ch/4")
        assertTrue(dl.deleteTransient("n", listOf("c4")).isEmpty())
        assertEquals(1, RemoteChapterDownloader.holdersForTests("c4"))
        gate.complete(Unit)
        live.release()
    }

    @Test
    fun completedSessionHeldOpenBlocksDeleteUntilReleased() = runBlocking {
        val dl = d()
        readerFetch(dl, "c1")
        val a = dl.open("n", "c1", "ch/1")
        val b = dl.open("n", "c1", "ch/1")
        a.release(); a.release() // a double release counts once
        assertTrue(dl.deleteTransient("n", listOf("c1")).isEmpty())
        assertEquals(3, db.mangaPageDao().pagesForChapter("c1").size)
        b.release()
        assertEquals(listOf("c1"), dl.deleteTransient("n", listOf("c1")))
    }

    @Test
    fun promotionRacingDeleteTransientStaysConsistent() = runBlocking {
        val dl = d()
        repeat(25) {
            readerFetch(dl, "c1")
            val del = async(kotlinx.coroutines.Dispatchers.Default) { dl.deleteTransient("n", listOf("c1")) }
            val up = async(kotlinx.coroutines.Dispatchers.Default) { dl.download("n", "c1", "ch/1") }
            del.await()
            assertTrue(up.await().ok)
            assertTrue(db.chapterDao().isDownloaded("c1")!!)
            assertNull(db.chapterDao().readerCacheAt("c1"))
            assertEquals(3, db.mangaPageDao().pagesForChapter("c1").size)
            assertTrue(dl.chapterDir("n", "c1").listFiles().orEmpty().size == 3)
            dl.delete("n", "c1")
        }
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
    fun migration32To33KeepsRowsAndPassesRoomValidation() = runBlocking {
        val name = "mig-test.db"
        context.deleteDatabase(name)
        // No exported schemas exist, so build a "v32" file from the current schema: drop the new column, stamp version 32.
        val first = Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build()
        first.novelDao().insertNovel(NovelEntity("n", "Book", "", null, "", "fake", "", 1))
        first.chapterDao().insertChapters(listOf(ChapterEntity("a", "n", 1, "T", "u")))
        first.chapterDao().updateDownloadStatus("a", true, "txt", 9L)
        first.close()
        android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use {
            // The bundled SQLite predates DROP COLUMN; readerCacheAt is the last column, so edit the stored DDL instead.
            val ddl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='chapters'", null).use { c -> c.moveToFirst(); c.getString(0) }
            val stripped = ddl.replace(Regex(",\\s*`(readerCacheAt|fetchedAt|uploadDate)` INTEGER"), "").replace(Regex(",\\s*`chapterNumber` REAL"), "").replace(Regex(",\\s*`originNovelId` TEXT"), "")
            assertTrue(stripped != ddl)
            it.execSQL("PRAGMA writable_schema=ON")
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='chapters'", arrayOf(stripped))
            val novelsDdl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='novels'", null).use { c -> c.moveToFirst(); c.getString(0) }
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='novels'", arrayOf(novelsDdl.replace(Regex(",\\s*`customCover` TEXT"), "")))
            it.execSQL("DROP TABLE update_errors")
            val catDdl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='categories'", null).use { c -> c.moveToFirst(); c.getString(0) }
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='categories'", arrayOf(catDdl.replace(Regex(",\\s*`hidden` INTEGER NOT NULL"), "")))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.execSQL("PRAGMA writable_schema=ON")
            val novelsDdl38 = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='novels'", null).use { c -> c.moveToFirst(); c.getString(0) }
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='novels'", arrayOf(novelsDdl38.replace(Regex(",\\s*`genres` TEXT"), "").replace(Regex(",\\s*`liked` INTEGER NOT NULL"), "").replace(Regex(",\\s*`rating` INTEGER NOT NULL"), "")))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.version = 32
        }
        // Room runs MIGRATION_32_33 and then validates the whole schema against the entities.
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_32_33, AppDatabase.MIGRATION_33_34, AppDatabase.MIGRATION_34_35, AppDatabase.MIGRATION_35_36, AppDatabase.MIGRATION_36_37, AppDatabase.MIGRATION_37_38, AppDatabase.MIGRATION_38_39, AppDatabase.MIGRATION_39_40, AppDatabase.MIGRATION_40_41, AppDatabase.MIGRATION_41_42, AppDatabase.MIGRATION_42_43, AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val c = migrated.chapterDao().getChapterById("a")!!
            assertTrue(c.isDownloaded)
            assertEquals("txt", c.content)
            assertEquals(9L, c.downloadedAt)
            assertNull(c.readerCacheAt)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
