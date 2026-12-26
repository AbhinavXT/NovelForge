package com.abhinavxt.novelforge.data.manga

import android.content.Context
import android.graphics.BitmapFactory
import androidx.room.withTransaction
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.MangaPageEntity
import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.PageSource
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceHttp
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.plugin.DEFAULT_USER_AGENT
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.ui.viewmodel.networkErrorMessage
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Result of one image request. The body is in the destination file when [status] is 2xx. */
class ImageResult(val status: Int, val retryAfterSeconds: Long? = null)

/** Coroutine-context element an [ImageHttp] may use to report `(bytesSoFar, contentLength or null)`. */
class PageProgress(val report: (Long, Long?) -> Unit) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<PageProgress>
}

/** Transport for page images; the app backs it with the plugin OkHttp client, tests with a stub. */
fun interface ImageHttp {
    /** Writes the body to [dest] (at most [maxBytes], else throws IOException) and returns the status. */
    @Throws(IOException::class)
    suspend fun fetch(request: PageRequest, dest: File, maxBytes: Long): ImageResult
}

/**
 * Marks a page request's place in the queue for a [HostLimitedImageHttp] permit. [urgent] is asked each time a
 * permit frees up, so a page the reader scrolls to while it waits moves ahead of downloads and prefetch.
 */
class PagePriority(val urgent: () -> Boolean) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<PagePriority>
}

/**
 * A semaphore that hands a freed permit to the first urgent waiter, else to the oldest one. [cap] is read on
 * every grant, so it may change while permits are held: nothing new starts until the count is back under it.
 * Call [grant] after raising it.
 */
internal class PriorityGate(private val cap: () -> Int) {
    private class Waiter(val urgent: () -> Boolean) { val granted = CompletableDeferred<Unit>() }
    private val waiters = ArrayList<Waiter>()
    private var held = 0

    suspend fun <T> withPermit(urgent: () -> Boolean, block: suspend () -> T): T {
        acquire(urgent)
        try { return block() } finally { release() }
    }

    private suspend fun acquire(urgent: () -> Boolean) {
        val waiter = Waiter(urgent)
        synchronized(this) { waiters += waiter }
        grant()
        try {
            waiter.granted.await()
        } catch (e: CancellationException) {
            // Already off the list means the permit was handed over just as we were cancelled: pass it on.
            if (!synchronized(this) { waiters.remove(waiter) }) release()
            throw e
        }
    }

    private fun release() {
        synchronized(this) { held-- }
        grant()
    }

    /** Hands out every permit the cap currently allows. */
    fun grant() {
        val next = ArrayList<Waiter>()
        synchronized(this) {
            while (held < cap() && waiters.isNotEmpty()) {
                next += waiters.removeAt(waiters.indexOfFirst { it.urgent() }.coerceAtLeast(0))
                held++
            }
        }
        next.forEach { it.granted.complete(Unit) }
    }
}

/**
 * Caps in-flight requests per image host, process-wide (sessions for reader, prefetch and downloads share it).
 * The cap is [cap], the user's "Pages at once per site"; [permits] fixes it instead (tests).
 */
class HostLimitedImageHttp(private val inner: ImageHttp, private val permits: Int? = null) : ImageHttp {
    override suspend fun fetch(request: PageRequest, dest: File, maxBytes: Long): ImageResult {
        val host = request.url.toHttpUrlOrNull()?.host ?: return inner.fetch(request, dest, maxBytes)
        val urgent = currentCoroutineContext()[PagePriority]?.urgent ?: { false }
        val gate = if (permits == null) gates.getOrPut(host) { PriorityGate { cap } }
        else gates.getOrPut("$permits@$host") { PriorityGate { permits } }
        return gate.withPermit(urgent) { inner.fetch(request, dest, maxBytes) }
    }

    companion object {
        const val MIN_PER_HOST = 1
        const val MAX_PER_HOST = 8
        const val DEFAULT_PER_HOST = 4
        // Shared by every instance: the reader, the download worker and DownloadManager each build their own downloader.
        private val gates = ConcurrentHashMap<String, PriorityGate>()

        /** Current cap, also how many pages one chapter fetches at once. Applies to requests not yet started. */
        @Volatile
        var cap: Int = DEFAULT_PER_HOST
            set(value) {
                field = value.coerceIn(MIN_PER_HOST, MAX_PER_HOST)
                gates.values.forEach { it.grant() }
            }
    }
}

class OkHttpImageHttp(private val client: () -> OkHttpClient) : ImageHttp {
    /** The interceptors of the shared source client, which is only its retry. */
    private val sharedRetry = SourceHttp.client.interceptors.map { it.javaClass }.toSet()

    override suspend fun fetch(request: PageRequest, dest: File, maxBytes: Long): ImageResult {
        val builder = Request.Builder().url(request.url)
        request.headers.forEach { (k, v) -> builder.header(k, v) }
        if (request.headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            builder.header("User-Agent", DEFAULT_USER_AGENT)
        }
        // A stalled transfer must give its host permit back quickly; callTimeout also bounds a server trickling bytes.
        val call = client().newBuilder()
            .readTimeout(RemoteChapterDownloader.READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(RemoteChapterDownloader.CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            // ChapterSession retries pages with the host permit released; the shared retry would sleep while holding it.
            .apply { interceptors().removeAll { it.javaClass in sharedRetry } }
            .build().newCall(builder.build())
        // A blocked socket read ignores thread interrupts; cancelling the call is what unblocks it.
        return coroutineScope {
            // UNDISPATCHED: a watcher cancelled before its first run would skip the finally and never cancel the call.
            val watcher = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
            try {
                val progress = currentCoroutineContext()[PageProgress]
                call.execute().use { response -> readResponse(response, dest, maxBytes, progress) }
            } finally {
                watcher.cancel()
            }
        }
    }

    private fun readResponse(response: okhttp3.Response, dest: File, maxBytes: Long, progress: PageProgress?): ImageResult {
        val body = response.body
        if (!response.isSuccessful || body == null) {
            return ImageResult(response.code, response.header("Retry-After")?.trim()?.toLongOrNull())
        }
        if (body.contentLength() > maxBytes) throw IOException("page larger than ${maxBytes / 1024 / 1024} MB")
        dest.outputStream().use { out ->
            body.byteStream().use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw IOException("page larger than ${maxBytes / 1024 / 1024} MB")
                    out.write(buf, 0, n)
                    progress?.report(total, body.contentLength().takeIf { it > 0 })
                }
            }
        }
        return ImageResult(response.code)
    }
}

/**
 * Fetches plugin manga chapters into the local comic layout so the reader treats them like
 * imported ones: `filesDir/manga/<novelId>/r/<chapterKey>/<0001>.<ext>`, one [MangaPageEntity]
 * per page (fileName relative to the book dir), chapter flagged downloaded with `content = null`.
 * The work is done by one process-wide [ChapterSession] per chapter; the reader ([open]), the
 * worker ([download]) and [delete] all share it. Rows and flag are written only once every page
 * is on disk, so a chapter is either complete or absent.
 */
class RemoteChapterDownloader(
    private val filesDir: File,
    internal val database: AppDatabase,
    internal val sourceFor: (novelId: String) -> Source? = SourceManager::getSourceFromNovelId,
    internal val http: ImageHttp = ShrinkingImageHttp(HostLimitedImageHttp(PluginManager.browserImageHttp(OkHttpImageHttp { PluginManager.imageClient }))),
    internal val imageSize: (File) -> Pair<Int, Int>? = ::decodeBounds,
    internal val maxPageBytes: Long = MAX_PAGE_BYTES,
    internal val maxChapterBytes: Long = MAX_CHAPTER_BYTES,
    internal val freeSpace: () -> Long = { MangaPaths.usableSpace(filesDir) },
    internal val pause: suspend (Long) -> Unit = { delay(it) },
    /** True while an interrupted storage move is waiting to resume; startup cleanup then leaves the tree alone. */
    internal val movePending: () -> Boolean = { false },
) {
    constructor(context: Context) : this(
        context.filesDir, AppDatabase.getDatabase(context),
        movePending = { ComicStoragePrefs(context).pendingMove != null }
    )

    /** [error] is a short user-facing reason when [ok] is false. */
    class Outcome(val ok: Boolean, val error: String? = null, val browserCheck: Boolean = false)

    internal val pageDao = database.mangaPageDao()
    internal val chapterDao = database.chapterDao()

    /**
     * Opens (or attaches to) the chapter's session for the reader. The page list is exposed as soon
     * as it resolves. The caller must call [ChapterSession.release] once; when the last holder
     * leaves mid-chapter, fetching stops. A chapter already downloaded gets a finished session.
     */
    suspend fun open(novelId: String, chapterId: String, chapterUrl: String): ChapterSession {
        var handle: ChapterSession? = null
        try {
            return withContext(Dispatchers.IO) {
                while (chapterDao.isDownloaded(chapterId) == true || chapterDao.readerCacheAt(chapterId) != null) {
                    if (pageDao.pagesForChapter(chapterId).isEmpty()) break
                    // Register as a live user before reading the rows, so deleteTransient cannot remove them underneath.
                    val wait = synchronized(sessions) {
                        val ex = sessions[chapterId]
                        if (ex != null && ex.closing) ex else { localHolds.merge(chapterId, 1, Int::plus); null }
                    }
                    if (wait != null) { wait.closed.await(); continue }
                    val rows = pageDao.pagesForChapter(chapterId)
                    if (rows.isEmpty()) { dropLocalHold(chapterId); break }
                    return@withContext ChapterSession.completed(this@RemoteChapterDownloader, novelId, chapterId, rows)
                        .also { it.localHeld.set(true) }
                }
                acquire(this@RemoteChapterDownloader, filesDir, novelId, chapterId, chapterUrl, explicit = false)
                    .newHandle().also { handle = it }
            }
        } catch (e: CancellationException) {
            // Cancelled as withContext returned: the caller never gets the session, so give the hold back.
            handle?.release()
            throw e
        }
    }

    /**
     * Downloads the chapter unless it is already complete, attaching to a running session (a reader's)
     * instead of waiting for it. Never throws except for cancellation.
     */
    suspend fun download(
        novelId: String,
        chapterId: String,
        chapterUrl: String,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): Outcome =
        withContext(Dispatchers.IO) {
            if (chapterDao.isDownloaded(chapterId) == true && pageDao.pagesForChapter(chapterId).isNotEmpty()) {
                return@withContext Outcome(true)
            }
            if (!MangaPaths.isRootAvailable()) return@withContext Outcome(false, MangaPaths.UNAVAILABLE_MESSAGE)
            // A reader-fetched chapter with its pages on disk: promote, no refetch.
            if (chapterDao.readerCacheAt(chapterId) != null && pageDao.pagesForChapter(chapterId).isNotEmpty()) {
                // Under the slot claim, so a concurrent deleteTransient cannot remove the pages mid-promotion.
                val claimed = claim(novelId, chapterId, blockOnLocal = false)
                if (claimed != null) {
                    try {
                        if (chapterDao.promoteCached(chapterId, System.currentTimeMillis()) == 1 && pageDao.pagesForChapter(chapterId).isNotEmpty()) {
                            return@withContext Outcome(true)
                        }
                        if (chapterDao.isDownloaded(chapterId) == true && pageDao.pagesForChapter(chapterId).isNotEmpty()) return@withContext Outcome(true)
                    } finally {
                        unclaim(chapterId, claimed)
                    }
                }
                // Busy or gone: fall through to a real (attaching) download.
            }
            var session: ChapterSession? = null
            val listener: ((Int, Int) -> Unit)? = onProgress?.let { cb -> { done: Int, total: Int -> cb(done, total) } }
            try {
                session = acquire(this@RemoteChapterDownloader, filesDir, novelId, chapterId, chapterUrl, explicit = true)
                if (session.status.value == SessionStatus.INCOMPLETE || session.status.value == SessionStatus.FAILED) session.retry()
                listener?.let { session.addListener(it) }
                val status = session.await()
                if (status == SessionStatus.COMPLETE) { promote(chapterId); Outcome(true) } else Outcome(false, session.error ?: "Download failed", session.browserCheck)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Chapter download failed", e)
                Outcome(false, networkErrorMessage(e) ?: e.message ?: "Download failed")
            } finally {
                if (session != null) {
                    listener?.let { session.removeListener(it) }
                    withContext(NonCancellable) { detach(session, explicit = true) }
                }
            }
        }

    /** Makes a reader-cached chapter an explicit download. Idempotent; no network. */
    suspend fun promote(chapterId: String) {
        withContext(Dispatchers.IO) { chapterDao.promoteCached(chapterId, System.currentTimeMillis()) }
    }

    /**
     * Deletes reader-cached chapters of [novelId] among [chapterIds] (rows, files). Skips explicit downloads,
     * queued chapters and chapters a live session holds. Returns the ids actually removed.
     */
    suspend fun deleteTransient(novelId: String, chapterIds: Collection<String>): List<String> {
        val removed = ArrayList<String>()
        withContext(Dispatchers.IO + NonCancellable) {
            for (chapterId in chapterIds.distinct()) {
                if (deleteTransientOne(novelId, chapterId)) removed += chapterId
            }
        }
        return removed
    }

    /** Deletes every reader-cached chapter of [novelId] except [keep]. */
    suspend fun deleteTransientExcept(novelId: String, keep: Set<String>): List<String> =
        deleteTransient(novelId, chapterDao.getCachedChapterIds(novelId).filter { it !in keep })

    /**
     * Startup cleanup: per book with cached chapters, keeps the reading-progress chapter and the one after,
     * deletes the rest.
     */
    suspend fun sweepTransient() {
        withContext(Dispatchers.IO) {
            // The move worker is about to (re)start at launch; deleting mid-copy would race it. Next launch sweeps.
            if (movePending()) return@withContext
            for (novelId in chapterDao.novelIdsWithCachedChapters()) {
                val progress = database.readingProgressDao().getProgress(novelId)
                val keep = HashSet<String>()
                if (progress != null) {
                    keep += progress.currentChapterId
                    chapterDao.getNextChapterId(novelId, progress.currentChapterNumber)?.let { keep += it }
                }
                deleteTransientExcept(novelId, keep)
            }
        }
    }

    /**
     * Claims the chapter's registry slot with a closing placeholder (waiting out any closing session).
     * Returns null when a live session holds it, or, with [blockOnLocal], when a reader shows it.
     */
    private suspend fun claim(novelId: String, chapterId: String, blockOnLocal: Boolean): ChapterSession? {
        while (true) {
            var wait: ChapterSession? = null
            var busy = false
            var gate: CompletableDeferred<Unit>? = null
            val claimed = synchronized(sessions) {
                val ex = sessions[chapterId]
                when {
                    moveGate != null -> { gate = moveGate; null }
                    ex != null && ex.closing -> { wait = ex; ex }
                    ex != null || (blockOnLocal && (localHolds[chapterId] ?: 0) > 0) -> { busy = true; ex }
                    else -> ChapterSession(this@RemoteChapterDownloader, novelId, chapterId, "").also { it.closing = true; sessions[chapterId] = it }
                }
            }
            val g = gate
            if (g != null) { g.await(); continue }
            if (busy) return null
            val w = wait ?: return claimed
            w.closed.await()
        }
    }

    private fun unclaim(chapterId: String, claimed: ChapterSession) {
        synchronized(sessions) { sessions.remove(chapterId, claimed) }
        claimed.closed.complete(Unit)
    }

    private suspend fun deleteTransientOne(novelId: String, chapterId: String): Boolean {
        val claimed = claim(novelId, chapterId, blockOnLocal = true) ?: return false
        try {
            // Read under the claim: a worker may have promoted or enqueued it meanwhile.
            if (chapterId in database.downloadQueueDao().getQueuedIds()) return false
            if (chapterDao.isDownloaded(chapterId) == true || chapterDao.readerCacheAt(chapterId) == null && !hasPartialFiles(novelId, chapterId)) return false
            claimed.stop(removeFiles = true)
            claimed.markDeleted()
            database.withTransaction {
                pageDao.deleteForChapter(chapterId)
                chapterDao.deleteDownload(chapterId)
            }
            chapterDir(novelId, chapterId).deleteRecursively()
            pruneBookDirs(novelId)
            return true
        } finally {
            unclaim(chapterId, claimed)
        }
    }

    private fun hasPartialFiles(novelId: String, chapterId: String) = chapterDir(novelId, chapterId).exists()

    /** Cancels and joins any live session, then removes rows, files and the downloaded flag of one chapter. */
    suspend fun delete(novelId: String, chapterId: String) {
        withContext(Dispatchers.IO + NonCancellable) {
            // Claim the slot (a closing placeholder when no session exists) so an open() waits until the files are gone.
            var claimed: ChapterSession
            while (true) {
                var wait: ChapterSession? = null
                var gate: CompletableDeferred<Unit>? = null
                claimed = synchronized(sessions) {
                    val ex = sessions[chapterId]
                    if (moveGate != null) { gate = moveGate; ChapterSession(this@RemoteChapterDownloader, novelId, chapterId, "") }
                    else if (ex != null && ex.closing) { wait = ex; ex }
                    else (ex ?: ChapterSession(this@RemoteChapterDownloader, novelId, chapterId, "").also { sessions[chapterId] = it })
                        .also { it.closing = true }
                }
                // A storage move is copying the tree: wait it out so no file vanishes under the copy.
                val g = gate
                if (g != null) { g.await(); continue }
                val w = wait ?: break
                w.closed.await()
            }
            try {
                claimed.stop(removeFiles = true)
                claimed.markDeleted()
                database.withTransaction {
                    pageDao.deleteForChapter(chapterId)
                    chapterDao.deleteDownload(chapterId)
                }
                chapterDir(novelId, chapterId).deleteRecursively()
                pruneBookDirs(novelId)
            } finally {
                synchronized(sessions) { sessions.remove(chapterId, claimed) }
                claimed.closed.complete(Unit)
            }
        }
    }

    /**
     * Removes a book's remote page files after the book left the library: stops and joins every live
     * session of the book (so no page or row is written afterwards), then deletes its page rows and
     * `manga/<novelId>`. Sessions of other books are untouched.
     */
    suspend fun deleteBook(novelId: String) {
        withContext(Dispatchers.IO + NonCancellable) {
            // Gate: acquire() for this book waits until the deletion is over, so no session starts mid-wipe.
            val gate = CompletableDeferred<Unit>()
            while (true) {
                val other = synchronized(sessions) { moveGate ?: deleting[novelId] ?: run { deleting[novelId] = gate; null } }
                other?.await() ?: break
            }
            try {
            while (true) {
                val mine = ArrayList<ChapterSession>()
                val wait = synchronized(sessions) {
                    val all = sessions.values.filter { it.novelId == novelId }
                    val busy = all.firstOrNull { it.closing }
                    if (busy == null) all.forEach { it.closing = true; mine += it }
                    busy
                }
                if (wait != null) { wait.closed.await(); continue }
                for (s in mine) {
                    try {
                        s.stop(removeFiles = true)
                        s.markDeleted()
                    } finally {
                        synchronized(sessions) { sessions.remove(s.chapterId, s) }
                        s.closed.complete(Unit)
                    }
                }
                if (mine.isEmpty()) break
            }
            // A session that committed between the row delete and its stop may have left rows behind.
            pageDao.deleteForNovel(novelId)
            MangaPaths.dirFor(filesDir, novelId).deleteRecursively()
            } finally {
                synchronized(sessions) { deleting.remove(novelId, gate) }
                gate.complete(Unit)
            }
        }
    }

    internal fun chapterDir(novelId: String, chapterId: String) =
        File(File(MangaPaths.dirFor(filesDir, novelId), "r"), chapterKey(chapterId))

    /** Succeeds only when empty: drops the "r" folder and the book folder once the last chapter is gone. */
    internal fun pruneBookDirs(novelId: String) {
        File(MangaPaths.dirFor(filesDir, novelId), "r").delete()
        MangaPaths.dirFor(filesDir, novelId).delete()
    }

    companion object {
        private const val TAG = "RemoteChapterDownloader"
        const val MAX_PAGE_BYTES = 25L * 1024 * 1024
        const val MAX_CHAPTER_BYTES = 500L * 1024 * 1024
        /** Free space that must remain after a page, so the device is never filled to the brim. */
        const val STORAGE_RESERVE_BYTES = 100L * 1024 * 1024
        const val READ_TIMEOUT_SECONDS = 15L
        const val CALL_TIMEOUT_SECONDS = 60L

        // Process-wide, so the reader, the worker and delete() share one session per chapter
        // whichever downloader instance they use. Guarded by its own monitor.
        private val sessions = HashMap<String, ChapterSession>()
        /** Readers showing a chapter from finished (unregistered) sessions; guarded by the [sessions] monitor. */
        private val localHolds = HashMap<String, Int>()
        /** Books whose [deleteBook] is running; [acquire] waits for the entry to complete. Guarded by the [sessions] monitor. */
        private val deleting = HashMap<String, CompletableDeferred<Unit>>()
        /** Set while the storage move worker copies the comic tree; [acquire] waits on it. Guarded by the [sessions] monitor. */
        private var moveGate: CompletableDeferred<Unit>? = null
        private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val sweepLock = Mutex()
        private var swept = false

        /** Tests share this static state; a session left running by one test must not leak into the next. */
        internal fun resetLocksForTests() {
            val live = synchronized(sessions) { localHolds.clear(); sessions.values.toList().also { sessions.clear() } }
            runBlocking { live.forEach { it.stop(removeFiles = false) } }
            swept = false
        }

        /**
         * Blocks new sessions and waits (up to [timeoutMs]) for live ones to end, so the comic tree is
         * quiet while it is copied. Returns false (gate released) when it could not get quiet or another
         * move holds the gate. Pair with [endMove].
         */
        suspend fun beginMove(timeoutMs: Long = 60_000): Boolean {
            val mine = CompletableDeferred<Unit>()
            val got = synchronized(sessions) { if (moveGate != null || exportHolds > 0) false else { moveGate = mine; true } }
            if (!got) return false
            try {
                var waited = 0L
                while (synchronized(sessions) { sessions.isNotEmpty() || deleting.isNotEmpty() }) {
                    if (waited >= timeoutMs) { releaseMove(mine); return false }
                    delay(250); waited += 250
                }
                return true
            } catch (t: Throwable) {
                // Cancelled (or failed) while waiting: the caller's finally has not started, so release here.
                releaseMove(mine)
                throw t
            }
        }

        private fun releaseMove(mine: CompletableDeferred<Unit>) {
            synchronized(sessions) { if (moveGate === mine) moveGate = null }
            mine.complete(Unit)
        }

        fun endMove() {
            val g = synchronized(sessions) { moveGate.also { moveGate = null } }
            g?.complete(Unit)
        }

        private var exportHolds = 0

        /** A CBZ export reads page files for a long time: false when a move is running, else a hold that makes a move wait. Pair with [endExport]. */
        fun tryBeginExport(): Boolean = synchronized(sessions) { if (moveGate != null) false else { exportHolds++; true } }

        fun endExport() { synchronized(sessions) { if (exportHolds > 0) exportHolds-- } }

        /** True while a storage move holds the gate. */
        fun isMoving(): Boolean = synchronized(sessions) { moveGate != null }

        /** Registers an idle session so tests can make [beginMove] wait. */
        internal fun registerSessionForTests(d: RemoteChapterDownloader, novelId: String, chapterId: String) {
            synchronized(sessions) { sessions[chapterId] = ChapterSession(d, novelId, chapterId, "") }
        }

        /** Readers and workers currently holding the chapter's session; 0 when none is open. */
        internal fun holdersForTests(chapterId: String): Int = synchronized(sessions) { sessions[chapterId]?.holders ?: 0 }

        private suspend fun acquire(
            d: RemoteChapterDownloader, filesDir: File, novelId: String, chapterId: String, chapterUrl: String, explicit: Boolean
        ): ChapterSession {
            sweepLock.withLock {
                // Leftovers of a killed process are swept once, before the first session of this one writes.
                if (!swept && synchronized(sessions) { sessions.isEmpty() }) {
                    withContext(Dispatchers.IO) { sweepStaging(filesDir); sweepOrphans(filesDir, d.pageDao.chapterIdsWithPages()) }
                    swept = true
                }
            }
            while (true) {
                var created: ChapterSession? = null
                var closing: ChapterSession? = null
                var gate: CompletableDeferred<Unit>? = null
                val found = synchronized(sessions) {
                    val ex = sessions[chapterId]
                    when {
                        deleting[novelId] != null || moveGate != null -> { gate = deleting[novelId] ?: moveGate; null }
                        ex == null -> ChapterSession(d, novelId, chapterId, chapterUrl).also { created = it; sessions[chapterId] = it }
                        ex.closing -> { closing = ex; null }
                        else -> ex
                    }?.also { it.holders++; if (explicit) it.explicitHolders++ else it.readerSeen = true }
                }
                val g = gate
                if (g != null) { g.await(); continue }
                // A chapter whose row is gone belongs to a removed book: a stale worker or reader must not recreate its files.
                if (created != null && d.chapterDao.isDownloaded(chapterId) == null) {
                    created!!.let { s ->
                        withContext(NonCancellable) {
                            synchronized(sessions) { s.closing = true }
                            s.stop(removeFiles = true)
                            synchronized(sessions) { sessions.remove(chapterId, s) }
                            s.closed.complete(Unit)
                        }
                    }
                    throw IllegalStateException("Chapter no longer exists")
                }
                closing?.let { it.closed.await(); return@let }
                if (found != null) { created?.start(); return found }
            }
        }

        /** Drops one holder; the last one stops the session (a worker-held session continues until the worker leaves). */
        internal suspend fun detach(s: ChapterSession, explicit: Boolean = false) {
            val last = synchronized(sessions) {
                if (explicit && s.explicitHolders > 0) s.explicitHolders--
                if (s.closing) false else (--s.holders == 0).also { if (it) s.closing = true }
            }
            if (!last) return
            withContext(NonCancellable) {
                s.stop(removeFiles = false)
                synchronized(sessions) { sessions.remove(s.chapterId, s) }
                s.closed.complete(Unit)
            }
        }

        internal fun dropLocalHold(chapterId: String) {
            synchronized(sessions) { localHolds.computeIfPresent(chapterId) { _, n -> if (n <= 1) null else n - 1 } }
        }

        internal fun releaseAsync(s: ChapterSession) { cleanupScope.launch { detach(s) } }

        internal fun remoteStagingRoot(filesDir: File) = File(filesDir, "manga/.staging/remote")

        internal fun sweepStaging(filesDir: File) {
            // Only this downloader's own subfolder: MangaImporter keeps its working dirs beside it.
            MangaImporter.cleanStaleStaging(remoteStagingRoot(filesDir), System.currentTimeMillis(), -1)
            remoteStagingRoot(filesDir).delete()
            File(filesDir, "manga/.staging").delete()
        }

        /** Deletes `r/<key>` dirs whose chapter has no committed rows (partial pages of an earlier process). */
        internal fun sweepOrphans(filesDir: File, chapterIdsWithPages: List<String>) {
            val keep = chapterIdsWithPages.map { chapterKey(it) }.toSet()
            MangaPaths.root(filesDir).listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.forEach { book ->
                val r = File(book, "r")
                r.listFiles { f -> f.isDirectory && f.name !in keep }?.forEach { it.deleteRecursively() }
                r.delete()
                book.delete()
            }
        }

        /** First 12 hex of sha1(chapterId): ids with odd characters never become paths. */
        fun chapterKey(chapterId: String): String =
            MessageDigest.getInstance("SHA-1").digest(chapterId.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }.take(12)

        /** Extension from the file's magic bytes, or null when it is not a supported image. */
        internal fun sniffExtension(file: File): String? {
            val h = ByteArray(12)
            val n = file.inputStream().use { it.read(h) }
            if (n < 12) return null
            return BrowserImageLogic.imageExtension(h)
        }

        internal fun decodeBounds(file: File): Pair<Int, Int>? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, o)
            return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
        }
    }
}
