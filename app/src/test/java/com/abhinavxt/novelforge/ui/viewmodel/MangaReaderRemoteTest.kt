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
import com.abhinavxt.novelforge.data.manga.MangaReaderMode
import com.abhinavxt.novelforge.data.manga.PageLoad
import com.abhinavxt.novelforge.data.manga.TailState
import com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.PageSource
import kotlinx.coroutines.launch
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
    private val pageCount = AtomicInteger(3)
    private val requested = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var listFails = false
    @Volatile private var failUrlEnding: String? = null
    @Volatile private var listDelayMs = 0L
    /** When set, each image also waits for a permit after the gate, so a test can free exactly one download slot at a time. */
    @Volatile private var permits: java.util.concurrent.Semaphore? = null

    /** Chapter urls whose page list is parked until the test releases it, so a prefetched neighbour cannot arrive early. */
    private val heldLists = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<Unit>>()
    private fun holdList(vararg urls: String) = urls.forEach { heldLists[it] = kotlinx.coroutines.CompletableDeferred() }

    private val source = object : PageSource {
        override val id = "fake"
        override val name = "Fake"
        override val baseUrl = "https://x"
        override suspend fun search(query: String) = emptyList<NovelPreview>()
        override suspend fun getPopular(page: Int) = emptyList<NovelPreview>()
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? = null
        override suspend fun getChapterPages(chapterUrl: String): List<PageRequest> {
            heldLists[chapterUrl]?.await()
            if (listDelayMs > 0) kotlinx.coroutines.delay(listDelayMs)
            if (listFails) throw java.io.IOException("list down")
            return (1..pageCount.get()).map { PageRequest("https://img/$chapterUrl/$it.jpg") }
        }
    }

    private lateinit var downloader: RemoteChapterDownloader

    @Before
    fun setUp() {
        RemoteChapterDownloader.resetLocksForTests()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = NovelRepository(db)
        filesDir = java.nio.file.Files.createTempDirectory("mrr").toFile()
        downloader = RemoteChapterDownloader(filesDir, db, { source }, ImageHttp { req, dest, _ ->
            requested += req.url
            gate[0].await()
            permits?.acquire()
            if (failUrlEnding?.let { req.url.endsWith(it) } == true) return@ImageHttp ImageResult(500)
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
        // Sessions parked on the gate ignore coroutine cancellation; release them or the next setUp's reset waits on them.
        gate[0].countDown()
        permits?.release(1000)
        RemoteChapterDownloader.resetLocksForTests()
        db.close()
        filesDir.deleteRecursively()
    }

    private fun vm(chapterId: String = "c1", unmetered: () -> Boolean = { true }) =
        MangaReaderViewModel("p_1", chapterId, -1, repo, null, MangaPreferences(context), downloader, null, unmetered)

    private fun await(what: String, cond: () -> Boolean) {
        repeat(300) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting for $what")
    }

    @Test
    fun readerOpensOnThePageListBeforeAnyImage() {
        holdList("ch2") // c1 completing prefetches c2 by design; keep c2 out of the strip so the counts are c1's
        gate[0] = CountDownLatch(1)
        val vm = vm()
        await("Ready on placeholders") { vm.state.value is MangaReaderUiState.Ready }
        val early = vm.state.value as MangaReaderUiState.Ready
        assertEquals(3, early.pageLoads.size)
        assertTrue(early.pageLoads.none { it is PageLoad.Ready })
        assertTrue((0..2).all { early.isPlaceholder(it) } && early.pages.all { it.fileName.isEmpty() })
        gate[0].countDown()
        await("images") { (vm.state.value as? MangaReaderUiState.Ready)?.pageLoads?.all { it is PageLoad.Ready } == true }
        val ready = vm.state.value as MangaReaderUiState.Ready
        assertEquals(3, ready.pages.size)
        assertTrue(ready.pages.all { it.chapterId == "c1" && it.fileName.startsWith("r/") })
        assertTrue(ready.hasNext)
        assertFalse(ready.hasPrevious)
    }

    @Test
    fun focusFollowsTheVisiblePageDebounced() {
        pageCount.set(10)
        gate[0] = CountDownLatch(1)
        // Parked after the gate too, so we can free one slot and see exactly which page the session starts next.
        val slots = java.util.concurrent.Semaphore(0)
        permits = slots
        val vm = vm()
        await("Ready") { vm.state.value is MangaReaderUiState.Ready }
        await("first three in flight") { requested.size >= 3 }
        // A fling past pages 4..7 settles on page 8: only the settled page counts.
        (4..8).forEach { vm.onPosition(it, 0f) }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        gate[0].countDown()
        slots.release(1)
        await("one more page started") { requested.size >= 4 }
        fun at(i: Int) = requested.indexOfFirst { it.endsWith("/${i + 1}.jpg") }
        assertEquals(3, at(8))
        slots.release(1000)
        await("all pages") { (vm.state.value as MangaReaderUiState.Ready).pageLoads.all { it is PageLoad.Ready } }
        assertTrue(at(8) < at(3))
    }

    @Test
    fun failedPageShowsReasonAndRetryRecoversIt() {
        failUrlEnding = "/2.jpg"
        val vm = vm()
        await("one failed page") { (vm.state.value as? MangaReaderUiState.Ready)?.pageLoads?.get(1) is PageLoad.Failed }
        val ready = vm.state.value as MangaReaderUiState.Ready
        assertTrue(ready.pageLoads[0] is PageLoad.Ready && ready.pageLoads[2] is PageLoad.Ready)
        assertTrue((ready.pageLoads[1] as PageLoad.Failed).message.isNotBlank())
        failUrlEnding = null
        vm.retryPage(1)
        await("recovered") { (vm.state.value as MangaReaderUiState.Ready).pageLoads.all { it is PageLoad.Ready } }
    }

    @Test
    fun failedPagesRetryWhenConnectivityComesBack() {
        val online = kotlinx.coroutines.flow.MutableStateFlow(true)
        failUrlEnding = "/2.jpg"
        val vm = MangaReaderViewModel("p_1", "c1", -1, repo, null, MangaPreferences(context), downloader, null, { true }, online)
        await("one failed page") { (vm.state.value as? MangaReaderUiState.Ready)?.pageLoads?.get(1) is PageLoad.Failed }
        failUrlEnding = null
        online.value = false
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue((vm.state.value as MangaReaderUiState.Ready).pageLoads[1] is PageLoad.Failed)
        online.value = true
        await("recovered without a tap") { (vm.state.value as MangaReaderUiState.Ready).pageLoads.all { it is PageLoad.Ready } }
    }

    @Test
    fun sessionIsReleasedOnceOnSwitchAndOnClear() {
        gate[0] = CountDownLatch(1)
        val vm = vm()
        await("Ready") { vm.state.value is MangaReaderUiState.Ready }
        val probe = runBlocking { downloader.open("p_1", "c1", "ch1") }
        assertEquals(2, RemoteChapterDownloader.holdersForTests("c1"))
        vm.nextChapter()
        await("c2") { (vm.state.value as? MangaReaderUiState.Ready)?.chapterId == "c2" }
        await("vm released c1") { RemoteChapterDownloader.holdersForTests("c1") == 1 }
        probe.release(); probe.release() // idempotent: the second call must not take anyone else's hold
        await("c1 stopped") { RemoteChapterDownloader.holdersForTests("c1") == 0 }
        val probe2 = runBlocking { downloader.open("p_1", "c2", "ch2") }
        assertEquals(2, RemoteChapterDownloader.holdersForTests("c2"))
        vm.javaClass.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(vm)
        await("released on clear") { RemoteChapterDownloader.holdersForTests("c2") == 1 }
        probe2.release()
        await("c2 stopped") { RemoteChapterDownloader.holdersForTests("c2") == 0 }
        gate[0].countDown()
    }

    @Test
    fun sessionOutlivesTheLastReaderWhileTheWorkerHoldsIt() {
        gate[0] = CountDownLatch(1)
        val worker = Thread { runBlocking { downloader.download("p_1", "c1", "ch1") } }.also { it.start() }
        await("worker holds") { RemoteChapterDownloader.holdersForTests("c1") == 1 }
        val reader = runBlocking { downloader.open("p_1", "c1", "ch1") }
        assertEquals(2, RemoteChapterDownloader.holdersForTests("c1"))
        reader.release(); reader.release()
        await("reader left") { RemoteChapterDownloader.holdersForTests("c1") == 1 }
        gate[0].countDown()
        worker.join(10_000)
        await("worker done") { RemoteChapterDownloader.holdersForTests("c1") == 0 }
    }

    @Test
    fun resumeOffsetIsSavedAndRestoredOnPlaceholders() {
        gate[0] = CountDownLatch(1)
        val vm = vm()
        await("Ready") { vm.state.value is MangaReaderUiState.Ready }
        vm.onPosition(1, 0.4f)
        vm.flush()
        await("saved") { runBlocking { repo.getReadingProgress("p_1") }?.pageOffset == 0.4f }
        assertEquals(1, runBlocking { repo.getReadingProgress("p_1") }!!.paragraphIndex)
        val again = vm()
        await("Ready again") { again.state.value is MangaReaderUiState.Ready }
        val r = again.state.value as MangaReaderUiState.Ready
        assertEquals(1, r.startIndex)
        assertEquals(0.4f, r.startOffset, 0.001f)
        assertTrue(r.isPlaceholder(1))
        gate[0].countDown()
    }

    @Test
    fun nextChapterPrefetchWaitsForCompleteAndTheLastPages() {
        gate[0] = CountDownLatch(1)
        val vm = vm()
        await("Ready") { vm.state.value is MangaReaderUiState.Ready }
        vm.onPosition(2, 0f)
        Thread.sleep(300)
        assertTrue(requested.none { it.contains("ch2") })
        gate[0].countDown()
        await("c2 fetched") { requested.any { it.contains("ch2") } }
    }

    @Test
    fun loadAheadOnlyOnWifiHoldsPrefetchUntilUnmetered() {
        val prefs = MangaPreferences(context)
        prefs.view = prefs.view.copy(loadAheadWifiOnly = true)
        var unmetered = false
        val vm = vm(unmetered = { unmetered })
        await("c1 complete") { (vm.state.value as? MangaReaderUiState.Ready)?.pageLoads?.all { it is PageLoad.Ready } == true }
        vm.onPosition(2, 0f)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(requested.none { it.contains("ch2") })
        unmetered = true
        vm.onPosition(2, 0.1f)
        await("c2 fetched once unmetered") { requested.any { it.contains("ch2") } }
    }

    @Test
    fun loadAheadIgnoresMeteredNetworkWhenWifiOnlyIsOff() {
        val vm = vm(unmetered = { false })
        await("c1 complete") { (vm.state.value as? MangaReaderUiState.Ready)?.pageLoads?.all { it is PageLoad.Ready } == true }
        vm.onPosition(2, 0f)
        await("c2 fetched") { requested.any { it.contains("ch2") } }
    }

    @Test
    fun failureShowsErrorAndRetrySucceeds() {
        listFails = true
        val vm = vm()
        await("Error") { vm.state.value is MangaReaderUiState.Error }
        assertTrue((vm.state.value as MangaReaderUiState.Error).canRetry)
        listFails = false
        vm.retry()
        await("Ready") { vm.state.value is MangaReaderUiState.Ready }
    }

    @Test
    fun nextChapterOpensTheFollowingChapterOnly() {
        holdList("ch3") // c2 completing prefetches c3 by design; the test is about c2 only
        val vm = vm()
        await("Ready c1") { vm.state.value is MangaReaderUiState.Ready }
        vm.nextChapter()
        await("Ready c2") { (vm.state.value as? MangaReaderUiState.Ready)?.chapterId == "c2" }
        val ready = vm.state.value as MangaReaderUiState.Ready
        assertTrue(ready.pages.all { it.chapterId == "c2" })
        assertTrue(ready.hasPrevious)
        vm.previousChapter()
        await("Ready c1 again") { (vm.state.value as? MangaReaderUiState.Ready)?.chapterId == "c1" }
        val back = vm.state.value as MangaReaderUiState.Ready
        assertTrue(back.pages.size > 1)
        // Opens on c1's last page, whether or not c2 is still strung after it in the strip.
        assertEquals(back.pages.indexOfLast { it.chapterId == "c1" }, back.startIndex)
    }

    @Test
    fun chapterListPickOpensAtTheFirstPage() {
        val vm = vm()
        await("Ready c1") { vm.state.value is MangaReaderUiState.Ready }
        vm.nextChapter()
        await("Ready c2") { (vm.state.value as? MangaReaderUiState.Ready)?.chapterId == "c2" }
        vm.openChapterById("c1")
        await("Ready c1 again") { (vm.state.value as? MangaReaderUiState.Ready)?.chapterId == "c1" }
        assertEquals(0, (vm.state.value as MangaReaderUiState.Ready).startIndex)
    }

    @Test
    fun twoQuickNextsOpenOnlyTheNextChapter() {
        holdList("ch3") // c2 completing prefetches c3 by design; the test is about c2 only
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

    // ── Infinite scroll: the chapter window ─────────────────────────────

    private fun ready(vm: MangaReaderViewModel) = vm.state.value as? MangaReaderUiState.Ready
    private fun stripIds(vm: MangaReaderViewModel) = ready(vm)?.segments?.map { it.chapterId }
    private fun cached(id: String) = runBlocking { db.chapterDao().readerCacheAt(id) } != null

    @Test
    fun nextChapterIsAppendedToTheStripNearTheEnd() {
        pageCount.set(10)
        val vm = vm()
        await("c1 complete") { ready(vm)?.pageLoads?.let { l -> l.isNotEmpty() && l.all { it is PageLoad.Ready } } == true }
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(200)
        shadowOf(Looper.getMainLooper()).idle()
        // Page 0 of 10 is far from the end: nothing is appended, the tail card offers the next chapter.
        assertEquals(listOf("c1"), stripIds(vm))
        assertEquals(TailState.Next("c2", 2), ready(vm)!!.tail)
        assertTrue(requested.none { it.contains("ch2") })
        vm.onPosition("c1", 5, 0.2f)
        await("c2 appended") { stripIds(vm) == listOf("c1", "c2") }
        val r = ready(vm)!!
        assertEquals(20, r.pages.size)
        assertEquals("c2", r.pages[10].chapterId)
        // The reader is not rebuilt: the anchor stays, and the visible chapter is still c1.
        assertEquals("c1", r.chapterId)
        assertEquals("c1", r.visibleChapterId)
        assertEquals(TailState.Next("c3", 3), r.tail)
        assertTrue(r.hasNext)
    }

    @Test
    fun visibleChapterChangeSavesProgressAndUnloadsAndDeletesTwoBack() {
        runBlocking { db.chapterDao().insertChapters(listOf(ChapterEntity("c4", "p_1", 4, "Ch 4", "ch4"))) }
        val vm = vm()
        await("c2 appended") { stripIds(vm) == listOf("c1", "c2") }
        await("c1 cached") { cached("c1") }
        vm.onPosition("c2", 0, 0f)
        assertEquals("c2", ready(vm)!!.visibleChapterId)
        await("c3 appended") { stripIds(vm) == listOf("c1", "c2", "c3") }
        await("c2 cached") { cached("c2") }
        vm.onPosition("c3", 0, 0f)
        // c1 is two behind c3: gone from the strip, its sessions released, its rows and files deleted.
        await("c1 unloaded") { stripIds(vm)?.contains("c1") == false }
        assertEquals("c3", ready(vm)!!.visibleChapterId)
        assertEquals("c1", ready(vm)!!.chapterId)
        await("c1 deleted") { !cached("c1") && runBlocking { db.mangaPageDao().pagesForChapter("c1").isEmpty() } }
        assertFalse(File(filesDir, "manga/p_1/r/${RemoteChapterDownloader.chapterKey("c1")}").exists())
        assertTrue(cached("c2"))
        vm.flush()
        await("progress follows the visible chapter") { runBlocking { repo.getReadingProgress("p_1") }?.currentChapterId == "c3" }
        await("c4 appended after c3") { stripIds(vm)?.contains("c4") == true }
        assertEquals(3, ready(vm)!!.segments.size)
    }

    @Test
    fun movingForwardAChapterRunsFinishedChapterCleanup() {
        val manager = com.abhinavxt.novelforge.data.DownloadManager(
            context, db, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()), downloader
        )
        manager.setDeleteAfterReading(true)
        assertTrue(runBlocking { downloader.download("p_1", "c1", "ch1").ok })
        val vm = MangaReaderViewModel("p_1", "c1", -1, repo, null, MangaPreferences(context), downloader, manager)
        await("c2 appended") { stripIds(vm) == listOf("c1", "c2") }
        vm.onPosition("c2", 0, 0f)
        await("c3 appended") { stripIds(vm) == listOf("c1", "c2", "c3") }
        assertTrue(runBlocking { db.chapterDao().isDownloaded("c1") } == true)
        // Reading on into c3 finishes c2's predecessor c1, which the cleanup removes (explicit download).
        vm.onPosition("c3", 0, 0f)
        await("c1 cleaned") { runBlocking { db.chapterDao().isDownloaded("c1") } != true }
    }

    @Test
    fun failedAppendShowsTheTailAndRetrySucceeds() {
        gate[0] = CountDownLatch(1)
        val vm = vm()
        await("c1 on placeholders") { ready(vm) != null }
        listFails = true
        gate[0].countDown()
        await("tail failed") { ready(vm)?.tail is TailState.Failed }
        val failed = ready(vm)!!.tail as TailState.Failed
        assertEquals("c2", failed.chapterId)
        assertEquals(listOf("c1"), stripIds(vm))
        listFails = false
        vm.retryTail()
        await("c2 appended") { stripIds(vm) == listOf("c1", "c2") }
    }

    @Test
    fun failedTailIsRetriedWhenConnectivityComesBack() {
        val online = kotlinx.coroutines.flow.MutableStateFlow(true)
        gate[0] = CountDownLatch(1)
        val vm = MangaReaderViewModel("p_1", "c1", -1, repo, null, MangaPreferences(context), downloader, null, { true }, online)
        await("c1 on placeholders") { ready(vm) != null }
        listFails = true
        gate[0].countDown()
        await("tail failed") { ready(vm)?.tail is TailState.Failed }
        listFails = false
        online.value = false
        shadowOf(Looper.getMainLooper()).idle()
        online.value = true
        await("c2 appended without a tap") { stripIds(vm) == listOf("c1", "c2") }
    }

    @Test
    fun lastChapterEndsTheSeries() {
        val vm = vm("c3")
        await("Ready") { ready(vm)?.pageLoads?.all { it is PageLoad.Ready } == true }
        assertEquals(TailState.End, ready(vm)!!.tail)
        assertFalse(ready(vm)!!.hasNext)
        vm.onPosition("c3", 2, 1f, atEnd = true, tailVisible = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("c3"), stripIds(vm))
        assertTrue(requested.none { it.contains("ch4") })
    }

    @Test
    fun meteredWifiOnlyAppendsOnlyWhenTheTailCardIsVisible() {
        val prefs = MangaPreferences(context)
        prefs.view = prefs.view.copy(loadAheadWifiOnly = true)
        val vm = vm(unmetered = { false })
        await("c1 complete") { ready(vm)?.pageLoads?.all { it is PageLoad.Ready } == true }
        vm.onPosition("c1", 2, 0f)
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(200)
        assertTrue(requested.none { it.contains("ch2") })
        vm.onPosition("c1", 2, 1f, atEnd = true, tailVisible = true)
        await("c2 appended") { stripIds(vm) == listOf("c1", "c2") }
    }

    @Test
    fun pagedSwapToTheLoadedNextChapterNeverShowsALoadingState() {
        runBlocking { repo.setMangaReaderMode("p_1", "PAGED_LTR") }
        val vm = vm()
        await("Ready") { ready(vm)?.pageLoads?.all { it is PageLoad.Ready } == true }
        await("c2 loaded early") { cached("c2") }
        // The next chapter is held in the window, not shown: a paged reader shows one chapter.
        assertTrue(ready(vm)!!.pages.all { it.chapterId == "c1" })
        vm.onPosition("c1", 2, 0f)
        vm.nextChapter()
        val swapped = vm.state.value
        assertTrue("no Loading or Downloading in between: $swapped", swapped is MangaReaderUiState.Ready)
        swapped as MangaReaderUiState.Ready
        assertEquals("c2", swapped.chapterId)
        assertEquals("c2", swapped.visibleChapterId)
        assertEquals(0, swapped.startIndex)
        assertTrue(swapped.pages.all { it.chapterId == "c2" })
        assertTrue(swapped.hasPrevious)
        // A second tap before the new reader reports a position does not skip a chapter.
        vm.nextChapter()
        assertEquals("c2", (vm.state.value as MangaReaderUiState.Ready).chapterId)
        vm.onPosition("c2", 0, 0f)
        vm.flush()
        await("progress at c2") { runBlocking { repo.getReadingProgress("p_1") }?.currentChapterId == "c2" }
    }

    @Test
    fun switchingToAPagedModeKeepsTheVisibleChapterByKey() {
        val vm = vm()
        await("c2 appended") { stripIds(vm) == listOf("c1", "c2") }
        vm.onPosition("c2", 1, 0f)
        vm.setMode(MangaReaderMode.PAGED_LTR, makeDefault = false)
        val r = ready(vm)!!
        assertEquals("c2", r.chapterId)
        assertTrue(r.pages.all { it.chapterId == "c2" })
        assertEquals(1, r.startIndex)
        // And back: the strip is rebuilt around the same anchor.
        vm.setMode(MangaReaderMode.WEBTOON, makeDefault = false)
        assertTrue(ready(vm)!!.segments.map { it.chapterId }.contains("c2"))
    }

    @Test
    fun leavingTheReaderKeepsOnlyTheVisibleAndNextChapterCached() {
        for (n in 1..3) runBlocking { downloader.open("p_1", "c$n", "ch$n").let { s -> s.await(); s.release() } }
        await("all cached") { cached("c1") && cached("c2") && cached("c3") }
        val vm = vm("c2")
        await("Ready") { ready(vm) != null }
        vm.javaClass.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(vm)
        await("c1 deleted") { !cached("c1") }
        assertTrue(cached("c2"))
        assertTrue(cached("c3"))
    }

    private fun progress() = runBlocking { repo.getReadingProgress("p_1") }

    /** Reports a position and waits until it is the saved one. */
    private fun readAt(vm: MangaReaderViewModel, chapter: String, page: Int) {
        vm.onPosition(chapter, page, 0f)
        vm.flush()
        try {
            await("progress at $chapter/$page") { progress()?.let { it.currentChapterId == chapter && it.paragraphIndex == page } == true }
        } catch (e: AssertionError) {
            throw AssertionError("${e.message}; saved ${progress()?.currentChapterId}/${progress()?.paragraphIndex} strip ${stripIds(vm)} vis ${ready(vm)?.visibleChapterId}")
        }
    }

    @Test
    fun jitterAcrossADividerCountsEachForwardChapterOnce() {
        val vm = vm()
        await("c2 appended") { stripIds(vm) == listOf("c1", "c2") }
        readAt(vm, "c1", 1)
        readAt(vm, "c2", 0)
        assertEquals(2, progress()!!.chaptersRead)
        repeat(3) {
            readAt(vm, "c1", 2)
            readAt(vm, "c2", 0)
        }
        assertEquals(2, progress()!!.chaptersRead)
        // Reading on is counted once; going back across the divider afterwards still is not.
        await("c3 appended") { stripIds(vm) == listOf("c1", "c2", "c3") }
        readAt(vm, "c3", 0)
        assertEquals(3, progress()!!.chaptersRead)
        readAt(vm, "c2", 2)
        readAt(vm, "c3", 0)
        assertEquals(3, progress()!!.chaptersRead)
        assertEquals("c3", progress()!!.currentChapterId)
    }

    @Test
    fun scrollingBackAcrossADividerSavesTheEarlierChapterWithoutCountingIt() {
        val vm = vm()
        await("c2 appended") { stripIds(vm) == listOf("c1", "c2") }
        readAt(vm, "c1", 1)
        readAt(vm, "c2", 1)
        assertEquals(2, progress()!!.chaptersRead)
        readAt(vm, "c1", 2)
        assertEquals(2, progress()!!.chaptersRead)
        assertEquals("c1", progress()!!.currentChapterId)
    }

    @Test
    fun rotationResumesByKeyAfterEarlierChaptersAreUnloaded() {
        val vm = vm()
        await("c2 appended") { stripIds(vm) == listOf("c1", "c2") }
        vm.onPosition("c1", 1, 0.25f)
        assertEquals(MangaPosition(1, 0.25f), vm.resumePosition())
        vm.onPosition("c2", 0, 0f)
        await("c3 appended") { stripIds(vm) == listOf("c1", "c2", "c3") }
        vm.onPosition("c3", 1, 0.5f)
        await("c1 unloaded") { stripIds(vm) == listOf("c2", "c3") }
        val r = ready(vm)!!
        // The opening index (0) now points into c2; the keyed position is c3 page 1 = flat 4.
        assertEquals(0, r.startIndex)
        assertEquals(MangaPosition(4, 0.5f), vm.resumePosition())
        assertEquals("c3", vm.state.value.let { (it as MangaReaderUiState.Ready).visibleChapterId })
    }

    @Test
    fun pagedSwapThenWebtoonThenAppendNeverLeavesAPositionPastTheStrip() {
        pageCount.set(20)
        runBlocking {
            repo.setMangaReaderMode("p_1", "PAGED_LTR")
            db.chapterDao().insertChapters(listOf(ChapterEntity("c4", "p_1", 4, "Ch 4", "ch4")))
        }
        val vm = vm()
        await("Ready") { ready(vm)?.pageLoads?.all { it is PageLoad.Ready } == true }
        vm.onPosition("c1", 17, 0f)
        await("c2 loaded early") { cached("c2") }
        // Paged swap into c2, then the mode switch at page 5 of c2: the strip is [c1, c2] (40 pages), c2 p5 = flat 25.
        vm.onPosition("c1", 19, 0f)
        vm.nextChapter()
        vm.onPosition("c2", 5, 0.3f)
        vm.setMode(MangaReaderMode.WEBTOON, makeDefault = false)
        assertEquals(25, vm.resumePosition()!!.index)
        // The reader reaches the end of c2 and c3 is appended; then c3 becomes visible and c1 is unloaded (60 -> 40 pages).
        vm.onPosition("c2", 17, 0f)
        await("c3 appended") { stripIds(vm)?.contains("c3") == true }
        await("c3 listed") { ready(vm)?.segments?.any { it.chapterId == "c3" } == true }
        vm.onPosition("c3", 0, 0f)
        await("c1 unloaded") { stripIds(vm)?.contains("c1") == false }
        val r = ready(vm)!!
        val resume = vm.resumePosition()!!
        // The first page of c3 is flat 20 of 40 now (it was 40 before c1 went): never an index past the strip.
        assertEquals(20, resume.index)
        assertTrue(resume.index in r.pages.indices)
        assertTrue(r.startIndex in 0..r.pages.lastIndex)
    }

    @Test
    fun explicitDownloadTicksTheLiveDownloadedIds() = runBlocking {
        val seen = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val job = kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            db.chapterDao().observeDownloadedChapterIds("p_1").collect { seen += it }
        }
        await("initial emission") { seen.isNotEmpty() }
        assertTrue(downloader.download("p_1", "c1", "ch1").ok)
        await("c1 ticked") { seen.lastOrNull()?.contains("c1") == true }
        job.cancel()
    }

    @Test
    fun reconnectDoesNotRetryTheTailOnMeteredWhenWifiOnlyIsOn() {
        val prefs = MangaPreferences(context)
        prefs.view = prefs.view.copy(loadAheadWifiOnly = true)
        val online = kotlinx.coroutines.flow.MutableStateFlow(true)
        val unmetered = java.util.concurrent.atomic.AtomicBoolean(false)
        gate[0] = CountDownLatch(1)
        val vm = MangaReaderViewModel("p_1", "c1", -1, repo, null, prefs, downloader, null, { unmetered.get() }, online)
        await("c1 on placeholders") { ready(vm) != null }
        listFails = true
        vm.onPosition("c1", 2, 1f, atEnd = true, tailVisible = true)
        await("tail failed") { ready(vm)?.tail is TailState.Failed }
        gate[0].countDown()
        listFails = false
        online.value = false
        shadowOf(Looper.getMainLooper()).idle()
        online.value = true
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(ready(vm)?.tail is TailState.Failed)
        assertEquals(listOf("c1"), stripIds(vm))
        // Back on an unmetered network the reconnect retries as before.
        unmetered.set(true)
        online.value = false
        shadowOf(Looper.getMainLooper()).idle()
        online.value = true
        await("c2 appended") { stripIds(vm) == listOf("c1", "c2") }
    }

    @Test
    fun hardJumpDuringAnAppendCleansTheAbandonedChapter() {
        runBlocking { db.chapterDao().insertChapters((4..5).map { ChapterEntity("c$it", "p_1", it, "Ch $it", "ch$it") }) }
        gate[0] = CountDownLatch(1)
        val vm = vm()
        await("c1 on placeholders") { ready(vm) != null }
        listDelayMs = 500
        vm.onPosition("c1", 2, 1f, atEnd = true, tailVisible = true)
        await("c2 listing") { ready(vm)?.tail is TailState.Loading }
        listDelayMs = 0
        vm.openChapterById("c5")
        await("c5 open") { ready(vm)?.visibleChapterId == "c5" }
        // The abandoned open finishes after the jump; its session must be let go and its files cleared.
        await("c2 released") { RemoteChapterDownloader.holdersForTests("c2") == 0 }
        gate[0].countDown()
        await("c2 not cached") { !cached("c2") && filesDir.walk().none { it.isDirectory && it.name == "c2" } }
        assertEquals(listOf("c5"), stripIds(vm)?.filter { it == "c5" })
    }

    @Test
    fun clearingTheViewModelStoreReleasesSessionsAndSweepsTheCache() {
        for (n in 1..3) runBlocking { downloader.open("p_1", "c$n", "ch$n").let { s -> s.await(); s.release() } }
        await("all cached") { cached("c1") && cached("c2") && cached("c3") }
        val vm = vm("c2")
        await("Ready") { ready(vm) != null }
        // The real order: the scope is cancelled first, then onCleared runs.
        androidx.lifecycle.ViewModelStore().also { it.put("k", vm) }.clear()
        await("c1 deleted") { !cached("c1") }
        assertTrue(cached("c2"))
        assertTrue(cached("c3"))
        await("sessions released") { RemoteChapterDownloader.holdersForTests("c2") == 0 && RemoteChapterDownloader.holdersForTests("c3") == 0 }
    }
}
