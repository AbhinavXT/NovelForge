package com.abhinavxt.novelforge.data.manga

import androidx.room.withTransaction
import com.abhinavxt.novelforge.data.database.MangaPageEntity
import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.PageSource
import com.abhinavxt.novelforge.ui.viewmodel.networkErrorMessage
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Load state of one page of a chapter session. */
sealed interface PageLoad {
    data object Queued : PageLoad
    /** [progress] is 0..1, or null until the content length is known. */
    data class Loading(val progress: Float?) : PageLoad
    /** [fileName] is relative to the book directory, like [MangaPageEntity.fileName]. */
    data class Ready(val fileName: String, val width: Int, val height: Int) : PageLoad
    data class Failed(val message: String, val retryable: Boolean) : PageLoad
}

enum class SessionStatus {
    RESOLVING, LOADING, COMPLETE,
    /** Every page was tried; some failed. [ChapterSession.retry] continues. */
    INCOMPLETE,
    /** No page list (or the chapter changed or was deleted). */
    FAILED
}

/**
 * One remote chapter being fetched, shared app-wide (see [RemoteChapterDownloader.open]).
 * The page list is resolved first and exposed at once; pages are then fetched current page first,
 * outward with a forward bias, [RemoteChapterDownloader.PARALLEL] at a time. Pages land in the final
 * chapter directory; rows and the downloaded flag are written once, when every page is on disk.
 * Holders (reader, worker) are ref-counted by the registry; when the last one leaves, fetching stops.
 */
open class ChapterSession internal constructor(
    private val d: RemoteChapterDownloader,
    val novelId: String,
    val chapterId: String,
    private val chapterUrl: String,
) {
    private class Expired : Exception()
    private class PageFailure(message: String) : Exception(message)
    /** Chapter-wide limit (storage, size cap): no further pages are started. */
    private class Fatal(message: String) : Exception(message)

    private val _pages = MutableStateFlow<List<PageLoad>>(emptyList())
    open val pages: StateFlow<List<PageLoad>> get() = _pages
    private val _status = MutableStateFlow(SessionStatus.RESOLVING)
    open val status: StateFlow<SessionStatus> get() = _status
    /** Short user-facing reason once [status] is INCOMPLETE or FAILED. */
    open val error: String? get() = errorText
    @Volatile private var errorText: String? = null
    /** Some page failed with a browser check (by exception type); the chapter is held rather than counted as failed. */
    private val browserCheckPages: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    internal open val browserCheck: Boolean get() = browserCheckPages.isNotEmpty()

    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Logger.e(TAG, "Session task failed", e) })
    private val lock = Any()

    // Guarded by the registry lock in RemoteChapterDownloader.
    @Volatile internal var holders = 0
    internal var readerSeen = false
    /** Workers (explicit holders) currently attached; guarded by the registry lock like [holders]. */
    @Volatile internal var explicitHolders = 0
    /** True while a worker is attached at commit time: the commit is then an explicit download, not reader cache. */
    internal val keep get() = explicitHolders > 0
    /** Set on a finished session whose open() registered a live-use hold; cleared by [release]. */
    internal val localHeld = AtomicBoolean()
    internal var closing = false
    internal val closed = CompletableDeferred<Unit>()
    internal var local = false

    // Guarded by [lock].
    private var requests: List<PageRequest> = emptyList()
    private var states = ArrayList<PageLoad>()
    @Volatile private var focus = 0
    private var inFlight = 0
    private var paused = 0
    private var expired = false
    private var resolving = false
    private var reResolved = false
    private var fatal: String? = null
    private var committed = false
    /** A commit is in flight: concurrent finish() calls (two pumps seeing the last page) must not each commit. */
    private var committing = false
    private var stopped = false
    private var lastReady = -1
    private var lastTotal = -1
    private val total = AtomicLong()
    private val listeners = CopyOnWriteArrayList<(Int, Int) -> Unit>()

    private val key = RemoteChapterDownloader.chapterKey(chapterId)
    private val finalDir get() = d.chapterDir(novelId, chapterId)

    /** Called with `(readyPages, totalPages)` now (once the list is known) and on every change. Exact, not conflated. */
    internal fun addListener(l: (Int, Int) -> Unit) = synchronized(lock) {
        listeners += l
        if (states.isNotEmpty()) l(states.count { it is PageLoad.Ready }, states.size)
    }

    internal fun removeListener(l: (Int, Int) -> Unit) { listeners -= l }

    /** Suspends until the session reaches a final state (COMPLETE, INCOMPLETE or FAILED). */
    open suspend fun await(): SessionStatus =
        _status.first { it == SessionStatus.COMPLETE || it == SessionStatus.INCOMPLETE || it == SessionStatus.FAILED }

    /** The reader reports the page on screen; the next page to start is the nearest one (forward first). */
    open fun focus(index: Int) = synchronized(lock) {
        focus = index
        onScreen = this
    }

    /** True while a reader is looking at (or just ahead of) page [index]: it jumps the host queue. */
    private fun isOnScreen(index: Int): Boolean =
        onScreen === this && holders > explicitHolders && index - focus in -1..URGENT_AHEAD

    /** Re-queues one failed page, or every failed page when [index] is null, and re-arms one more link re-resolve. */
    open fun retry(index: Int? = null) {
        var restart = false
        var recommit = false
        synchronized(lock) {
            if (stopped || local) return
            when (_status.value) {
                SessionStatus.FAILED -> { restart = true; fatal = null; browserCheckPages.clear() }
                SessionStatus.INCOMPLETE, SessionStatus.LOADING -> {
                    val targets = states.indices.filter { states[it] is PageLoad.Failed && (index == null || it == index) }
                    if (targets.isEmpty()) {
                        recommit = index == null && _status.value == SessionStatus.INCOMPLETE && states.all { it is PageLoad.Ready }
                    } else {
                        targets.forEach { states[it] = PageLoad.Queued }
                        fatal = null
                        // Only the retried pages stop counting; others may still be held on a browser check.
                        browserCheckPages.removeAll(targets.toSet())
                        reResolved = false
                        publish()
                    }
                    if (recommit || targets.isNotEmpty()) _status.value = SessionStatus.LOADING
                }
                else -> return
            }
        }
        when {
            restart -> { _status.value = SessionStatus.RESOLVING; scope.launch { init() } }
            recommit -> scope.launch { finish() }
            else -> pump()
        }
    }

    internal fun start() { scope.launch { init() } }

    /** Cancels everything in flight and waits for it; optionally removes the files (delete, or a headless download that failed). */
    internal suspend fun stop(removeFiles: Boolean) {
        synchronized(lock) { stopped = true }
        if (onScreen === this) onScreen = null
        job.cancelAndJoin()
        // A final status, so anyone awaiting this session is released.
        synchronized(lock) {
            if (_status.value != SessionStatus.COMPLETE && _status.value != SessionStatus.INCOMPLETE && _status.value != SessionStatus.FAILED) {
                errorText = if (removeFiles) "Chapter was deleted" else "Stopped"
                _status.value = SessionStatus.FAILED
            }
        }
        withContext(NonCancellable) {
            if (removeFiles || (!committed && !readerSeen)) {
                finalDir.deleteRecursively()
                d.pruneBookDirs(novelId)
            }
        }
    }

    private suspend fun init() {
        try {
            val source = d.sourceFor(novelId) as? PageSource ?: return fail("This source does not provide comic pages")
            val list = source.getChapterPages(chapterUrl)
            if (list.isNullOrEmpty()) return fail("No pages found for this chapter")
            total.set(0)
            val onDisk = withContext(Dispatchers.IO) { scanDisk(list.size) }
            synchronized(lock) {
                requests = list
                states = ArrayList(onDisk)
                publish()
                _status.value = SessionStatus.LOADING
            }
            pump()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Logger.e(TAG, "Could not resolve pages", e)
            fail(networkErrorMessage(e) ?: e.message ?: "Could not load the chapter")
        }
    }

    private fun fail(message: String) {
        errorText = message
        _status.value = SessionStatus.FAILED
    }

    /** Pages left by an earlier session of this process that are still valid images: resume for free. */
    private fun scanDisk(count: Int): List<PageLoad> {
        val dir = finalDir
        dir.listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
        val byIndex = (dir.listFiles { x -> x.isFile } ?: emptyArray()).groupBy { it.name.substringBefore('.') }
        return (0 until count).map { i ->
            val files = byIndex["%04d".format(i + 1)].orEmpty()
            var good: File? = null
            var size: Pair<Int, Int>? = null
            for (f in files) {
                val sz = (if (RemoteChapterDownloader.sniffExtension(f) != null) d.imageSize(f) else null)
                    ?.takeIf { it.first > 0 && it.second > 0 }
                if (good == null && sz != null) { good = f; size = sz } else f.delete() // stale or duplicate
            }
            if (good != null && size != null) {
                total.addAndGet(good.length())
                PageLoad.Ready("r/$key/${good.name}", size.first, size.second)
            } else PageLoad.Queued
        }
    }

    // Call with [lock] held.
    private fun publish() {
        _pages.value = states.toList()
        val ready = states.count { it is PageLoad.Ready }
        if (ready == lastReady && states.size == lastTotal) return
        lastReady = ready; lastTotal = states.size
        listeners.forEach { it(ready, states.size) }
    }

    // Call with [lock] held. Nearest page at or after focus, else behind it at double distance.
    private fun pick(): Int? {
        var best: Int? = null
        var bestD = Int.MAX_VALUE
        for (i in states.indices) {
            if (states[i] != PageLoad.Queued) continue
            val dist = if (i >= focus) i - focus else 2 * (focus - i)
            if (dist < bestD || (dist == bestD && i >= focus)) { bestD = dist; best = i }
        }
        return best
    }

    private fun pump() {
        val start = ArrayList<Int>()
        var reResolve = false
        var finish = false
        synchronized(lock) {
            if (stopped || _status.value != SessionStatus.LOADING) return
            while (inFlight < RemoteChapterDownloader.PARALLEL && paused == 0 && !expired && fatal == null) {
                val i = pick() ?: break
                states[i] = PageLoad.Loading(null)
                inFlight++
                start += i
            }
            if (start.isNotEmpty()) publish()
            if (inFlight == 0 && !resolving) {
                if (expired) {
                    if (reResolved) {
                        // Second expiry: what is left is failed; the user may retry.
                        expired = false
                        for (i in states.indices) if (states[i] == PageLoad.Queued) states[i] = PageLoad.Failed("Page links expired again", true)
                        publish()
                        finish = true
                    } else {
                        resolving = true
                        reResolve = true
                    }
                } else if (states.none { it == PageLoad.Queued }) {
                    finish = true
                }
            }
        }
        start.forEach { i -> scope.launch { fetch(i) } }
        if (reResolve) scope.launch { resolveAgain() }
        if (finish) scope.launch { finish() }
    }

    private suspend fun resolveAgain() {
        // Image links are short-lived: ask the plugin for fresh ones, keep every page already Ready.
        val fresh = try {
            (d.sourceFor(novelId) as? PageSource)?.getChapterPages(chapterUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
        synchronized(lock) {
            resolving = false
            reResolved = true
            expired = false
            when {
                fresh == null -> failQueued("Page links expired")
                fresh.size != requests.size -> {
                    errorText = "Chapter changed on the source, reopen it"
                    states.indices.forEach { if (states[it] !is PageLoad.Ready) states[it] = PageLoad.Failed(errorText!!, false) }
                    publish()
                    _status.value = SessionStatus.FAILED
                    return
                }
                else -> requests = fresh
            }
        }
        pump()
    }

    // Call with [lock] held.
    private fun failQueued(message: String) {
        for (i in states.indices) if (states[i] == PageLoad.Queued) states[i] = PageLoad.Failed(message, true)
        publish()
    }

    private suspend fun fetch(i: Int) {
        val req = synchronized(lock) { requests[i] }
        var result: PageLoad? = null
        var markExpired = false
        var fatalMessage: String? = null
        try {
            result = fetchPage(req, i)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Expired) {
            markExpired = true
        } catch (e: Fatal) {
            fatalMessage = e.message
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (e is com.abhinavxt.novelforge.data.source.net.BrowserCheckRequiredException) browserCheckPages.add(i)
            Logger.e(TAG, "Page ${i + 1} failed", e)
            result = PageLoad.Failed(networkErrorMessage(e) ?: e.message ?: "Page ${i + 1} failed", true)
        }
        synchronized(lock) {
            inFlight--
            when {
                markExpired -> { states[i] = PageLoad.Queued; expired = true }
                fatalMessage != null -> {
                    fatal = fatalMessage
                    states[i] = PageLoad.Failed(fatalMessage, false)
                    for (j in states.indices) if (states[j] == PageLoad.Queued) states[j] = PageLoad.Failed(fatalMessage, false)
                }
                else -> states[i] = result!!
            }
            publish()
        }
        pump()
    }

    /** Marks page fetches of a "Load through browser" plugin source, so images the app client cannot get may go through the browser. */
    private fun browserMode(): kotlin.coroutines.CoroutineContext =
        if ((d.sourceFor(novelId) as? com.abhinavxt.novelforge.data.source.plugin.JsPluginSource)?.browserFetchEnabled() == true) BrowserImageMode()
        else kotlin.coroutines.EmptyCoroutineContext

    /** Downloads one page into the chapter directory; returns Ready, or Failed for a bad page. */
    private suspend fun fetchPage(request: PageRequest, index: Int): PageLoad {
        val dir = finalDir
        dir.mkdirs()
        val part = File(dir, "%04d.part".format(index + 1))
        try {
            if (d.freeSpace() < RemoteChapterDownloader.STORAGE_RESERVE_BYTES + d.maxPageBytes) throw Fatal("Not enough free storage")
            var last = -1f
            val progress = PageProgress { done, len ->
                val f = len?.let { (done.toFloat() / it).coerceIn(0f, 1f) }
                if (f != null && f - last >= 0.02f) {
                    last = f
                    synchronized(lock) { if (!stopped && states[index] is PageLoad.Loading) { states[index] = PageLoad.Loading(f); _pages.value = states.toList() } }
                }
            }
            val context = progress + browserMode() + PagePriority { isOnScreen(index) }
            // A dropped or stalled transfer is tried again; the wait is outside the fetch, so no host permit is held.
            suspend fun attempt(): ImageResult {
                var retries = 0
                while (true) {
                    try {
                        val result = withContext(context) { d.http.fetch(request, part, d.maxPageBytes) }
                        if (retries >= RETRY_BACKOFF_MS.size || result.status !in TRANSIENT_STATUSES) return result
                        Logger.d(TAG, "Page ${index + 1} retrying after HTTP ${result.status}")
                    } catch (e: IOException) {
                        currentCoroutineContext().ensureActive()
                        if (retries >= RETRY_BACKOFF_MS.size || !isTransient(e)) throw e
                        Logger.d(TAG, "Page ${index + 1} retrying after ${e.javaClass.simpleName}")
                    }
                    d.pause(RETRY_BACKOFF_MS[retries++])
                    last = -1f
                }
            }
            var result = attempt()
            if (result.status == 429) {
                // Shared back-off: no new pages start while one waits.
                last = -1f
                synchronized(lock) { paused++ }
                try { d.pause((result.retryAfterSeconds ?: 5).coerceIn(1, 30) * 1000) } finally { synchronized(lock) { paused-- } }
                result = attempt()
            }
            when (result.status) {
                in 200..299 -> Unit
                403, 404, 410 -> throw Expired()
                else -> throw PageFailure("Page ${index + 1} failed (HTTP ${result.status})")
            }
            val len = part.length()
            if (len > d.maxPageBytes) throw PageFailure("Page ${index + 1} is too large")
            if (total.addAndGet(len) > d.maxChapterBytes) { total.addAndGet(-len); throw Fatal("Chapter is too large") }
            try {
                val ext = RemoteChapterDownloader.sniffExtension(part) ?: throw PageFailure("Page ${index + 1} is not a supported image")
                val size = d.imageSize(part)?.takeIf { it.first > 0 && it.second > 0 }
                    ?: throw PageFailure("Page ${index + 1} could not be read as an image")
                val name = "%04d.%s".format(index + 1, ext)
                if (!part.renameTo(File(dir, name))) throw IOException("Could not store page ${index + 1}")
                return PageLoad.Ready("r/$key/$name", size.first, size.second)
            } catch (e: Exception) {
                total.addAndGet(-len)
                throw e
            }
        } catch (e: PageFailure) {
            return PageLoad.Failed(e.message!!, true)
        } finally {
            part.delete()
        }
    }

    /** All pages tried: commit rows and flag once if everything is on disk, else report INCOMPLETE. */
    private suspend fun finish() {
        // Decided under the lock from current state: a retry that re-queued a page wins, and its own pump finishes later.
        val rows = synchronized(lock) {
            if (stopped || committed || committing || states.any { it is PageLoad.Queued || it is PageLoad.Loading }) return
            if (states.any { it !is PageLoad.Ready }) {
                errorText = if (browserCheck) com.abhinavxt.novelforge.ui.viewmodel.BROWSER_CHECK_MESSAGE
                else fatal ?: states.filterIsInstance<PageLoad.Failed>().firstOrNull()?.message ?: "Some pages failed"
                _status.value = SessionStatus.INCOMPLETE
                return
            }
            committing = true
            states.mapIndexed { i, p ->
                val r = p as PageLoad.Ready
                MangaPageEntity(chapterId, i, novelId, r.fileName, r.width, r.height)
            }
        }
        try {
            // Commit and flag together: a cancellation after commit must not delete the files.
            withContext(NonCancellable) {
                d.database.withTransaction {
                    d.pageDao.deleteForChapter(chapterId)
                    d.pageDao.insertAll(rows)
                    val now = System.currentTimeMillis()
                    if (keep) {
                        d.chapterDao.markExplicit(chapterId, now)
                    } else d.chapterDao.markCached(chapterId, now)
                }
                synchronized(lock) { committed = true }
            }
            _status.value = SessionStatus.COMPLETE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Could not commit chapter", e)
            synchronized(lock) { committing = false; errorText = "Could not store the chapter"; _status.value = SessionStatus.INCOMPLETE }
        }
    }

    internal fun markDeleted() {
        errorText = "Chapter was deleted"
        _status.value = SessionStatus.FAILED
    }

    /** Stop reading from this session (reader). Call once per [RemoteChapterDownloader.open]; extra calls on the same object are ignored. */
    open fun release() {
        if (!local) RemoteChapterDownloader.releaseAsync(this)
        else if (localHeld.compareAndSet(true, false)) RemoteChapterDownloader.dropLocalHold(chapterId)
    }

    /** What [RemoteChapterDownloader.open] hands each reader: shares the session, but its own release counts once. */
    private class Handle(private val core: ChapterSession) : ChapterSession(core.d, core.novelId, core.chapterId, "") {
        private val released = AtomicBoolean()
        override val pages get() = core.pages
        override val status get() = core.status
        override val error get() = core.error
        override val browserCheck get() = core.browserCheck
        override suspend fun await() = core.await()
        override fun focus(index: Int) = core.focus(index)
        override fun retry(index: Int?) = core.retry(index)
        override fun release() { if (released.compareAndSet(false, true)) core.release() }
    }

    internal fun newHandle(): ChapterSession = Handle(this)

    companion object {
        private const val TAG = "ChapterSession"
        private const val URGENT_AHEAD = 4
        private val RETRY_BACKOFF_MS = longArrayOf(500, 1500)
        private val TRANSIENT_STATUSES = setOf(500, 502, 503, 504)

        /** The session the reader focused last. */
        @Volatile private var onScreen: ChapterSession? = null

        /** Network trouble that a second try can get past. */
        private fun isTransient(e: IOException): Boolean =
            e is SocketException || e is InterruptedIOException || e is EOFException ||
                // OkHttp's HTTP/2 failures live in an internal package.
                e.javaClass.simpleName.let { it == "StreamResetException" || it == "ConnectionShutdownException" } ||
                e.message?.contains("unexpected end of stream", ignoreCase = true) == true

        /** A finished session over rows already in the database: no network, no registry. */
        internal fun completed(d: RemoteChapterDownloader, novelId: String, chapterId: String, rows: List<MangaPageEntity>) =
            ChapterSession(d, novelId, chapterId, "").apply {
                local = true
                states = ArrayList(rows.map { PageLoad.Ready(it.fileName, it.width, it.height) })
                _pages.value = states.toList()
                _status.value = SessionStatus.COMPLETE
            }
    }
}
