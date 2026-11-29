package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ReadChapterCleanup
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.manga.ImageHttp
import com.abhinavxt.novelforge.data.manga.ImageResult
import com.abhinavxt.novelforge.data.manga.MangaPreferences
import com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.PageSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** The remote (source-backed) branch of the manga reader: one chapter at a time, downloaded on demand. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MangaReaderRemoteTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository
    private lateinit var filesDir: File

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 1, 2)
    private val gate = CountDownLatch(0).let { arrayOf(it) }
    private val status = AtomicInteger(200)

    private val source = object : PageSource {
        override val id = "fake"
        override val name = "Fake"
        override val baseUrl = "https://x"
        override suspend fun search(query: String) = emptyList<NovelPreview>()
        override suspend fun getPopular(page: Int) = emptyList<NovelPreview>()
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? = null
        override suspend fun getChapterPages(chapterUrl: String) =
            (1..3).map { PageRequest("https://img/$chapterUrl/$it.jpg") }
    }

    private lateinit var downloader: RemoteChapterDownloader

    @Before
    fun setUp() {
        RemoteChapterDownloader.resetLocksForTests()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = NovelRepository(db)
        filesDir = java.nio.file.Files.createTempDirectory("mrr").toFile()
        downloader = RemoteChapterDownloader(filesDir, db, { source }, ImageHttp { _, dest, _ ->
            gate[0].await()
            if (status.get() != 200) return@ImageHttp ImageResult(status.get())
            dest.writeBytes(jpeg); ImageResult(200)
        }, { Pair(100, 200) })
        runBlocking {
            db.novelDao().insertNovel(NovelEntity("p_1", "Book", "", null, "", "fake", "", 3, contentType = ContentType.MANGA))
            db.chapterDao().insertChapters((1..3).map { ChapterEntity("c$it", "p_1", it, "Ch $it", "ch$it") })
        }
    }

    @After
    fun tearDown() {
        db.close()
        filesDir.deleteRecursively()
    }

    private fun vm(chapterId: String = "c1") =
        MangaReaderViewModel("p_1", chapterId, 0, repo, null, MangaPreferences(context), downloader, null)

    private fun await(what: String, cond: () -> Boolean) {
        repeat(300) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting for $what")
    }

    @Test
    fun downloadingThenReadyWithOnlyThisChaptersPages() {
        gate[0] = CountDownLatch(1)
        val vm = vm()
        await("Downloading") { vm.state.value is MangaReaderUiState.Downloading }
        gate[0].countDown()
        await("Ready") { vm.state.value is MangaReaderUiState.Ready }
        val ready = vm.state.value as MangaReaderUiState.Ready
        assertEquals(3, ready.pages.size)
        assertTrue(ready.pages.all { it.chapterId == "c1" && it.fileName.startsWith("r/") })
        assertTrue(ready.hasNext)
        assertFalse(ready.hasPrevious)
    }

    @Test
    fun failureShowsErrorAndRetrySucceeds() {
        status.set(500)
        val vm = vm()
        await("Error") { vm.state.value is MangaReaderUiState.Error }
        assertTrue((vm.state.value as MangaReaderUiState.Error).canRetry)
        status.set(200)
        vm.retry()
        await("Ready") { vm.state.value is MangaReaderUiState.Ready }
    }

    @Test
    fun nextChapterOpensTheFollowingChapterOnly() {
        val vm = vm()
        await("Ready c1") { vm.state.value is MangaReaderUiState.Ready }
        vm.nextChapter()
        await("Ready c2") { (vm.state.value as? MangaReaderUiState.Ready)?.chapterId == "c2" }
        val ready = vm.state.value as MangaReaderUiState.Ready
        assertTrue(ready.pages.all { it.chapterId == "c2" })
        assertTrue(ready.hasPrevious)
        vm.previousChapter()
        await("Ready c1 again") { (vm.state.value as? MangaReaderUiState.Ready)?.chapterId == "c1" }
    }

    @Test
    fun twoQuickNextsOpenOnlyTheNextChapter() {
        val vm = vm()
        await("Ready c1") { vm.state.value is MangaReaderUiState.Ready }
        vm.nextChapter()
        vm.nextChapter()
        await("Ready c2") { (vm.state.value as? MangaReaderUiState.Ready)?.chapterId == "c2" }
        shadowOf(Looper.getMainLooper()).idle()
        val ready = vm.state.value as MangaReaderUiState.Ready
        assertEquals("c2", ready.chapterId)
        assertTrue(ready.pages.all { it.chapterId == "c2" })
        assertTrue(ready.hasNext)
    }

    @Test
    fun deleteAllDownloadsFreesRemotePagesAndFiles() = runBlocking {
        assertTrue(downloader.download("p_1", "c1", "ch1").ok)
        assertTrue(downloader.download("p_1", "c2", "ch2").ok)
        val manager = com.abhinavxt.novelforge.data.DownloadManager(
            context, db, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()), downloader
        )
        manager.deleteAllDownloads("p_1")
        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        assertTrue(db.mangaPageDao().pagesForChapter("c2").isEmpty())
        assertFalse(File(filesDir, "manga/p_1/r/${RemoteChapterDownloader.chapterKey("c2")}").exists())
        assertFalse(db.chapterDao().isDownloaded("c1") == true)
    }

    @Test
    fun cleanupDeletesRemoteMangaChapterThroughTheDownloader() = runBlocking {
        assertTrue(downloader.download("p_1", "c1", "ch1").ok)
        assertEquals(3, db.mangaPageDao().pagesForChapter("c1").size)

        assertTrue(ReadChapterCleanup(db, downloader).clean("p_1", "c1", "c3", enabled = true))

        assertTrue(db.mangaPageDao().pagesForChapter("c1").isEmpty())
        assertFalse(db.chapterDao().isDownloaded("c1") == true)
        assertFalse(File(filesDir, "manga/p_1/r/${RemoteChapterDownloader.chapterKey("c1")}").exists())
    }
}
