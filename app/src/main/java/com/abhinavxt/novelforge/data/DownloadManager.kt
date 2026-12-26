package com.abhinavxt.novelforge.data

import android.content.Context
import com.abhinavxt.novelforge.data.manga.HostLimitedImageHttp
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterDao
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader
import com.abhinavxt.novelforge.data.manga.isRemoteComic
import com.abhinavxt.novelforge.data.database.DownloadQueueDao
import com.abhinavxt.novelforge.data.database.DownloadQueueEntity
import com.abhinavxt.novelforge.data.database.DownloadQueueStatus
import com.abhinavxt.novelforge.data.database.HeldRow
import com.abhinavxt.novelforge.ui.viewmodel.BROWSER_CHECK_MESSAGE
import com.abhinavxt.novelforge.ui.viewmodel.isBrowserCheckMessage
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.util.Logger
import com.abhinavxt.novelforge.worker.ChapterDownloadWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Download state for a single chapter
data class ChapterDownloadState(
    val chapterId: String,
    val status: DownloadStatus,
    val progress: Float = 0f
)

enum class DownloadStatus {
    NOT_DOWNLOADED,
    QUEUED,
    DOWNLOADING,
    DOWNLOADED,
    FAILED
}

// Download state for a novel (bulk download)
data class NovelDownloadState(
    val novelId: String,
    val totalChapters: Int,
    val downloadedChapters: Int,
    val isDownloading: Boolean,
    val currentChapter: String? = null
)

// Download counts for the queue, as the downloads screen summarises them
data class DownloadSummary(
    val queued: Int,
    val downloading: Int,
    val failed: Int,
    val paused: Boolean
) {
    val pending: Int get() = queued + downloading
    val isEmpty: Boolean get() = pending + failed == 0
}

private fun String.toDownloadStatus(): DownloadStatus = when (this) {
    DownloadQueueStatus.DOWNLOADING -> DownloadStatus.DOWNLOADING
    DownloadQueueStatus.FAILED -> DownloadStatus.FAILED
    else -> DownloadStatus.QUEUED
}

/**
 * The queue's rules, apart from any scheduling, so they can be tested against a plain database.
 */
class DownloadQueue(
    private val queueDao: DownloadQueueDao,
    private val chapterDao: ChapterDao
) {
    sealed interface Outcome {
        data object Done : Outcome
        data object WillRetry : Outcome
        data class GaveUp(val error: String) : Outcome
        /** The site wants a browser check: no attempt was used, and the caller should stop asking this source this run. */
        data object BrowserCheck : Outcome
    }

    /**
     * Adds the chapters that are neither downloaded nor already queued, in one batch
     * that keeps chapter order. Returns how many were added.
     */
    suspend fun enqueue(
        novelId: String,
        novelTitle: String,
        chapters: List<Chapter>,
        now: Long = System.currentTimeMillis(),
        releaseHolds: Boolean = false
    ): Int {
        // An explicit download lifts the browser-check hold on the rows it covers; automatic ones never do.
        val released = if (releaseHolds) {
            chapters.map { it.id }.distinct().chunked(500).sumOf { queueDao.releaseHeld(it, BROWSER_CHECK_MESSAGE) }
        } else 0
        val downloaded = chapterDao.getDownloadedChapterIds(novelId).toSet()
        val queued = queueDao.getQueuedIds().toSet()
        val fresh = chapters
            .filter { !it.isDownloaded && it.id !in downloaded && it.id !in queued }
            .distinctBy { it.id }
        if (fresh.isEmpty()) return released

        // Saving the text is an UPDATE, so each chapter needs its row. Rows that exist are kept:
        // replacing one would throw away the text it already holds.
        val now = System.currentTimeMillis()
        chapterDao.insertChaptersIfAbsent(
            fresh.map { ChapterEntity(id = it.id, novelId = novelId, number = it.number, title = it.title, url = it.url, fetchedAt = now, chapterNumber = it.chapterNumber, uploadDate = it.uploadDate) }
        )
        return queueDao.insertAll(
            fresh.map {
                DownloadQueueEntity(
                    chapterId = it.id,
                    novelId = novelId,
                    novelTitle = novelTitle,
                    chapterNumber = it.number,
                    chapterTitle = it.title,
                    chapterUrl = it.url,
                    addedAt = now
                )
            }
        ).count { it != -1L } + released
    }

    suspend fun next(): DownloadQueueEntity? = nextExcluding(emptySet())

    /** The first waiting row whose source is not in [sources]; rows held on a browser check are never returned. */
    suspend fun nextExcluding(sources: Set<String>): DownloadQueueEntity? =
        queueDao.nextQueuedExcluding(sources.toList(), BROWSER_CHECK_MESSAGE)

    /** Every row held on a browser check, with the novel whose source serves it (one query). */
    suspend fun heldRows(): List<HeldRow> = queueDao.heldRows(BROWSER_CHECK_MESSAGE)

    /** How many rows held on a browser check belong to the sources in [sources]. */
    suspend fun waitingFor(sources: Set<String>): Int =
        if (sources.isEmpty()) 0 else heldRows().count { sourceKey(it.sourceNovelId) in sources }

    /** Holds every waiting row of [sourceKey] on the browser check; only [retryBrowserCheck] lets them go. */
    suspend fun holdSource(sourceKey: String) = queueDao.holdSource(sourceKey, BROWSER_CHECK_MESSAGE)

    /**
     * Puts back in line every row of [sourceKey] that is held on a browser check (waiting or given up), with fresh
     * attempts. Returns how many were reset.
     */
    suspend fun retryBrowserCheck(sourceKey: String): Int {
        val ids = heldRows().filter { sourceKey(it.sourceNovelId) == sourceKey }.map { it.chapterId }
        if (ids.isNotEmpty()) queueDao.requeue(ids)
        return ids.size
    }

    /** The novel whose source serves [row]'s chapter: its merge origin, else the row's own novel. */
    suspend fun sourceNovelId(row: DownloadQueueEntity): String =
        chapterDao.getOriginNovelId(row.chapterId) ?: row.novelId

    /** Throttling key of [row]: the source that will actually be asked for it. */
    suspend fun sourceKeyOf(row: DownloadQueueEntity): String = sourceKey(sourceNovelId(row))

    /** Fetches [row]'s text from the source serving it (the merge origin when set). */
    suspend fun fetchText(
        row: DownloadQueueEntity,
        sourceFor: (String) -> com.abhinavxt.novelforge.data.source.Source? = com.abhinavxt.novelforge.data.source.SourceManager::getSourceFromNovelId
    ): String? = sourceFor(sourceNovelId(row))?.getChapterContent(row.chapterUrl)

    /**
     * Picks the first waiting row whose source is not in [busySources] and marks it DOWNLOADING.
     * Callers that run several lanes must hold one lock around this and their busy-set update, so
     * two lanes can never take the same row.
     */
    suspend fun claimNext(busySources: Set<String>): DownloadQueueEntity? {
        val row = nextExcluding(busySources) ?: return null
        queueDao.markDownloading(row.chapterId)
        return row
    }

    /** Puts a series' waiting and failed rows ahead of everything else. */
    suspend fun moveToTop(novelId: String) {
        val first = queueDao.minAddedAt() ?: return
        queueDao.setAddedAtForNovel(novelId, first - 1)
    }

    suspend fun retryOne(chapterId: String) = queueDao.retryOne(chapterId)

    /** Rows the worker can act on: waiting rows held on a browser check do not count. */
    suspend fun pendingCount(): Int = queueDao.countPending(BROWSER_CHECK_MESSAGE)

    suspend fun requeueInterrupted() = queueDao.requeueInterrupted()

    /**
     * The reason stored for a failed attempt. Only a browser-check error, or a Cloudflare challenge that arrived
     * for a request since [attemptStart], is the browser-check reason (and holds the source); any other failure
     * keeps its own message and counts as an attempt, even if the host was challenged a moment earlier.
     */
    internal fun failureReason(e: Exception, url: String, attemptStart: Long = Long.MAX_VALUE): String =
        if (com.abhinavxt.novelforge.ui.viewmodel.isBrowserCheckError(e) ||
            com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.wasChallengedSince(url, attemptStart)
        ) BROWSER_CHECK_MESSAGE
        else com.abhinavxt.novelforge.ui.viewmodel.networkErrorMessage(e) ?: e.message ?: e.javaClass.simpleName

    /** Holds [row] and every other waiting row of its source on [reason]; no attempt is used. */
    private suspend fun hold(row: DownloadQueueEntity, reason: String) {
        queueDao.markHeld(row.chapterId, reason)
        queueDao.holdSource(sourceKeyOf(row), reason)
    }

    /** Fetches one row's chapter with [fetch], saves it and drops the row, or records the failure. */
    suspend fun attempt(row: DownloadQueueEntity, fetch: suspend (DownloadQueueEntity) -> String?): Outcome {
        queueDao.markDownloading(row.chapterId)
        val started = System.currentTimeMillis()
        val content = try {
            fetch(row)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = failureReason(e, row.chapterUrl, started)
            if (isBrowserCheckMessage(reason)) {
                // Not the chapter's fault and not fixed by trying again: keep the attempts and let the worker hold the source.
                hold(row, reason)
                return Outcome.BrowserCheck
            }
            return recordFailure(row, reason)
        } ?: return recordFailure(row, "The source returned no text")
        chapterDao.markChapterDownloaded(row.chapterId, content, System.currentTimeMillis())
        queueDao.delete(row.chapterId)
        return Outcome.Done
    }

    /**
     * Like [attempt] for a plugin manga chapter: [download] stores the pages and flags the chapter itself,
     * so a success only drops the row; a failure counts against the same retry budget.
     */
    suspend fun attemptRemote(
        row: DownloadQueueEntity,
        download: suspend (DownloadQueueEntity) -> RemoteChapterDownloader.Outcome
    ): Outcome {
        queueDao.markDownloading(row.chapterId)
        val started = System.currentTimeMillis()
        val result = try {
            download(row)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return recordFailure(row, com.abhinavxt.novelforge.ui.viewmodel.networkErrorMessage(e) ?: e.message ?: e.javaClass.simpleName)
        }
        if (!result.ok) {
            // A page image still behind a browser check holds the source like a novel chapter does.
            val reason = if (result.browserCheck) BROWSER_CHECK_MESSAGE
            else failureReason(java.io.IOException(result.error), row.chapterUrl, started)
            if (isBrowserCheckMessage(reason)) {
                hold(row, reason)
                return Outcome.BrowserCheck
            }
            return recordFailure(row, result.error ?: "Download failed")
        }
        queueDao.delete(row.chapterId)
        return Outcome.Done
    }

    /** A chapter gets [MAX_ATTEMPTS] tries; after that it stays FAILED until retried by hand. */
    suspend fun recordFailure(row: DownloadQueueEntity, message: String): Outcome {
        val attempts = row.attempts + 1
        // Some callers only have the text; a raw socket message must not reach the Downloads screen.
        val error = if (com.abhinavxt.novelforge.ui.viewmodel.isConnectionDroppedText(message))
            com.abhinavxt.novelforge.ui.viewmodel.CONNECTION_DROPPED_MESSAGE else message.take(200)
        return if (attempts >= MAX_ATTEMPTS) {
            queueDao.markFailed(row.chapterId, attempts, error)
            Outcome.GaveUp(error)
        } else {
            queueDao.markRetry(row.chapterId, attempts, error)
            Outcome.WillRetry
        }
    }

    suspend fun retryFailed() = queueDao.retryFailed()
    suspend fun remove(chapterId: String) = queueDao.delete(chapterId)
    suspend fun removeNovel(novelId: String) = queueDao.deleteForNovel(novelId)
    suspend fun clear() = queueDao.deleteAll()

    companion object {
        const val MAX_ATTEMPTS = 3
    }
}

/**
 * Whether a chapter the reader has moved past should lose its stored text. Each rule protects text
 * that cannot simply be fetched again: local books have no other copy, a translation cost the
 * reader something, and highlights and bookmarks point into the text by offset.
 */
fun shouldDeleteAfterReading(
    enabled: Boolean,
    isLocalBook: Boolean,
    isDownloaded: Boolean,
    hasTranslationOriginal: Boolean,
    hasHighlightOrBookmark: Boolean,
    isBeingRead: Boolean
): Boolean = enabled && !isLocalBook && isDownloaded && !hasTranslationOriginal &&
    !hasHighlightOrBookmark && !isBeingRead

/** Applies [shouldDeleteAfterReading] to a chapter in the database. */
class ReadChapterCleanup(
    private val database: AppDatabase,
    private val remoteDownloader: RemoteChapterDownloader? = null
) {

    /** True when [chapterId] holds something the reader added that clearing its text would lose: a translation original, a highlight or a bookmark. */
    suspend fun isProtected(chapterId: String): Boolean =
        database.translationDao().hasOriginal(chapterId) ||
            database.highlightDao().hasHighlights(chapterId) ||
            database.bookmarkDao().hasBookmarks(chapterId)

    /** Clears [chapterId]'s stored text if the rule allows; true when it did. */
    suspend fun clean(novelId: String, chapterId: String, readingChapterId: String, enabled: Boolean): Boolean {
        // The setting is checked first, so with it off nothing else is queried.
        if (!enabled) return false
        val chapters = database.chapterDao()
        val delete = shouldDeleteAfterReading(
            enabled = enabled,
            isLocalBook = novelId.startsWith("local_"),
            isDownloaded = chapters.isDownloaded(chapterId) == true,
            hasTranslationOriginal = database.translationDao().hasOriginal(chapterId),
            hasHighlightOrBookmark = database.highlightDao().hasHighlights(chapterId) ||
                database.bookmarkDao().hasBookmarks(chapterId),
            isBeingRead = chapterId == readingChapterId
        )
        if (delete) {
            val manga = remoteDownloader != null && database.novelDao().getNovelById(novelId)?.contentType == ContentType.MANGA
            // Remote manga chapters are page files plus rows, not text.
            if (manga) remoteDownloader!!.delete(novelId, chapterId) else chapters.deleteDownload(chapterId)
        }
        return delete
    }
}

/**
 * The single entry point for downloading chapters. The work is a table of rows
 * drained by [ChapterDownloadWorker], so it outlives any screen and the process.
 */
class DownloadManager(
    private val context: Context,
    database: AppDatabase,
    private val scope: CoroutineScope,
    private val remote: RemoteChapterDownloader = RemoteChapterDownloader(context)
) {

    private val chapterDao = database.chapterDao()
    private val novelDao = database.novelDao()
    private val cleanup = ReadChapterCleanup(database, remote)
    private val queueDao = database.downloadQueueDao()
    val queue = DownloadQueue(queueDao, chapterDao)

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _paused = MutableStateFlow(prefs.getBoolean(PREF_PAUSED, false))
    val paused: StateFlow<Boolean> = _paused.asStateFlow()
    val isPaused: Boolean get() = _paused.value

    private val _deleteAfterReading = MutableStateFlow(prefs.getBoolean(PREF_DELETE_AFTER_READING, false))
    val deleteAfterReading: StateFlow<Boolean> = _deleteAfterReading.asStateFlow()

    private val _wifiOnly = MutableStateFlow(prefs.getBoolean(PREF_WIFI_ONLY, false))
    val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()

    /** Rows held on a browser check and the novel whose source serves each, live. */
    val heldRows: Flow<List<HeldRow>> = queueDao.observeHeldRows(BROWSER_CHECK_MESSAGE)

    /** Every queued row, oldest first. */
    val queueItems: Flow<List<DownloadQueueEntity>> = queueDao.observeAll()

    val summary: Flow<DownloadSummary> =
        combine(queueDao.observeCounts(BROWSER_CHECK_MESSAGE), _paused) { c, paused ->
            DownloadSummary(c.queued, c.downloading, c.failed, paused)
        }

    // Chapters finished since each novel's batch began, so "3 of 20" survives rows being deleted
    private val completed = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** Per-chapter state for chapters still in the queue; finished ones leave it. */
    val activeDownloads: StateFlow<Map<String, ChapterDownloadState>> = queueDao.observeAll()
        .map { rows ->
            rows.associate { row ->
                row.chapterId to ChapterDownloadState(row.chapterId, row.status.toDownloadStatus())
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private val novelStates: StateFlow<Map<String, NovelDownloadState>> =
        combine(queueDao.observeAll(), completed, _paused) { rows, done, paused ->
            rows.filter { it.status != DownloadQueueStatus.FAILED && !(it.status == DownloadQueueStatus.QUEUED && it.error == BROWSER_CHECK_MESSAGE) }
                .groupBy { it.novelId }
                .mapValues { (novelId, pending) ->
                    val finished = done[novelId] ?: 0
                    NovelDownloadState(
                        novelId = novelId,
                        totalChapters = finished + pending.size,
                        downloadedChapters = finished,
                        isDownloading = !paused,
                        currentChapter = pending.firstOrNull { it.status == DownloadQueueStatus.DOWNLOADING }?.chapterTitle
                    )
                }
        }
            .onEach { states ->
                // A novel with nothing pending starts its next batch from zero.
                val stale = completed.value.keys.filter { it !in states }
                if (stale.isNotEmpty()) completed.update { it - stale.toSet() }
            }
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** The novel first in line, or null when nothing is downloading. */
    val novelDownloadState: StateFlow<NovelDownloadState?> = novelStates
        .map { it.values.firstOrNull() }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Bulk progress for one novel, so its screen shows its own even while another novel downloads. */
    fun novelDownloadState(novelId: String): Flow<NovelDownloadState?> =
        novelStates.map { it[novelId] }.distinctUntilChanged()

    /**
     * Queues the chapters that aren't downloaded or queued yet and starts the worker.
     * Asking for a download is an explicit act, so it also lifts a pause; with [explicit] it also lifts the browser-check
     * hold on the chapters asked for (automatic callers leave holds alone). With [keepPaused] a pause the user set stays:
     * the chapters are queued and wait for the user to resume (used by automatic callers such as auto-export).
     */
    suspend fun enqueue(
        novelId: String, novelTitle: String, chapters: List<Chapter>, explicit: Boolean = false, keepPaused: Boolean = false,
    ): Int {
        val (added, pending) = withContext(Dispatchers.IO) {
            queue.enqueue(novelId, novelTitle, chapters, releaseHolds = explicit) to queue.pendingCount()
        }
        // Even when everything asked for was already queued, pressing Download should get a paused queue going.
        if (added > 0 || pending > 0) {
            if (!keepPaused) setPaused(false)
            if (!isPaused) {
                schedule(ExistingWorkPolicy.KEEP)
                signalWork()
            }
        }
        return added
    }

    fun pause() {
        setPaused(true)
        WorkManager.getInstance(context).cancelUniqueWork(ChapterDownloadWorker.WORK_NAME)
        // The chapter in flight is abandoned; show it as waiting rather than spinning.
        scope.launch(Dispatchers.IO) { queue.requeueInterrupted() }
    }

    fun resume() {
        setPaused(false)
        resumeIfPending()
    }

    fun cancelAll() {
        WorkManager.getInstance(context).cancelUniqueWork(ChapterDownloadWorker.WORK_NAME)
        scope.launch(Dispatchers.IO) { queue.clear() }
    }

    fun cancelNovel(novelId: String) {
        scope.launch(Dispatchers.IO) { queue.removeNovel(novelId) }
    }

    fun remove(chapterId: String) {
        scope.launch(Dispatchers.IO) { queue.remove(chapterId) }
    }

    fun retryFailed() {
        scope.launch(Dispatchers.IO) {
            queue.retryFailed()
            setPaused(false)
            schedule(ExistingWorkPolicy.KEEP)
            signalWork()
        }
    }

    /** Re-queues one failed chapter. A paused queue stays paused; the row waits for the user to resume. */
    fun retryOne(chapterId: String) {
        scope.launch(Dispatchers.IO) {
            queue.retryOne(chapterId)
            if (!isPaused) {
                schedule(ExistingWorkPolicy.KEEP)
                signalWork()
            }
        }
    }

    /** Re-queues a source's chapters that stopped on a browser check and starts the worker. */
    fun retryBrowserCheck(sourceKey: String) {
        scope.launch(Dispatchers.IO) {
            queue.retryBrowserCheck(sourceKey)
            setPaused(false)
            // Not KEEP: a run already finishing would swallow this. APPEND_OR_REPLACE runs after it if one is active.
            schedule(ExistingWorkPolicy.APPEND_OR_REPLACE)
            signalWork()
        }
    }

    fun moveToTop(novelId: String) {
        scope.launch(Dispatchers.IO) { queue.moveToTop(novelId) }
    }

    private val _sourcesAtOnce = MutableStateFlow(
        prefs.getInt(PREF_SOURCES_AT_ONCE, MIN_SOURCES_AT_ONCE).coerceIn(MIN_SOURCES_AT_ONCE, MAX_SOURCES_AT_ONCE)
    )
    val sourcesAtOnce: StateFlow<Int> = _sourcesAtOnce.asStateFlow()

    /** Takes effect the next time the worker starts. */
    fun setSourcesAtOnce(count: Int) {
        val value = count.coerceIn(MIN_SOURCES_AT_ONCE, MAX_SOURCES_AT_ONCE)
        prefs.edit().putInt(PREF_SOURCES_AT_ONCE, value).apply()
        _sourcesAtOnce.value = value
    }

    private val _pagesPerSite = MutableStateFlow(readPagesPerSite(context))
    val pagesPerSite: StateFlow<Int> = _pagesPerSite.asStateFlow()

    /** Takes effect for page requests that have not started yet, reader and downloads alike. */
    fun setPagesPerSite(count: Int) {
        val value = count.coerceIn(HostLimitedImageHttp.MIN_PER_HOST, HostLimitedImageHttp.MAX_PER_HOST)
        prefs.edit().putInt(PREF_PAGES_PER_SITE, value).apply()
        HostLimitedImageHttp.cap = value
        _pagesPerSite.value = value
    }

    /** Chapters read without downloading that are kept only temporarily. */
    suspend fun tempCacheChapterCount(): Int = withContext(Dispatchers.IO) {
        chapterDao.novelIdsWithCachedChapters().sumOf { chapterDao.getCachedChapterIds(it).size }
    }

    /** Deletes every temporary reader-cache chapter; call only when no reader is open. */
    suspend fun clearTempCache() = withContext(Dispatchers.IO) {
        for (novelId in chapterDao.novelIdsWithCachedChapters()) remote.deleteTransientExcept(novelId, emptySet())
    }

    /** Called by the worker for each chapter it saves. */
    internal fun noteCompleted(novelId: String) {
        completed.update { it + (novelId to ((it[novelId] ?: 0) + 1)) }
    }

    private val _wake = MutableStateFlow(0)

    /** Ticks whenever rows are added or a source is released, so idle download lanes wake without polling. */
    val wake: StateFlow<Int> = _wake.asStateFlow()

    /** Tells waiting download lanes to look for work again. */
    fun signalWork() {
        _wake.update { it + 1 }
    }

    fun setWifiOnly(enabled: Boolean) {
        if (_wifiOnly.value == enabled) return
        prefs.edit().putBoolean(PREF_WIFI_ONLY, enabled).apply()
        _wifiOnly.value = enabled
        // Work already waiting was built with the old constraint.
        scope.launch(Dispatchers.IO) {
            if (!isPaused && queue.pendingCount() > 0) schedule(ExistingWorkPolicy.REPLACE)
        }
    }

    fun setDeleteAfterReading(enabled: Boolean) {
        if (_deleteAfterReading.value == enabled) return
        prefs.edit().putBoolean(PREF_DELETE_AFTER_READING, enabled).apply()
        _deleteAfterReading.value = enabled
    }

    /**
     * The reader moved forward and [chapterId], one behind the chapter just finished, may now go.
     * One behind rather than the finished chapter itself, so a step back still works offline.
     * Runs on the app's scope so it outlives the reader, and never throws into it.
     */
    fun onChapterFinished(novelId: String, chapterId: String, readingChapterId: String) {
        if (!_deleteAfterReading.value) return
        scope.launch(Dispatchers.IO) {
            try {
                cleanup.clean(novelId, chapterId, readingChapterId, _deleteAfterReading.value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Could not delete a read chapter", e)
            }
        }
    }

    /** Starts the worker if rows are waiting and the user hasn't paused; used at launch and on resume. */
    fun resumeIfPending() {
        scope.launch(Dispatchers.IO) {
            if (!isPaused && queue.pendingCount() > 0) schedule(ExistingWorkPolicy.KEEP)
        }
    }

    private fun setPaused(paused: Boolean) {
        prefs.edit().putBoolean(PREF_PAUSED, paused).apply()
        _paused.value = paused
    }

    private fun schedule(policy: ExistingWorkPolicy) {
        val request = ChapterDownloadWorker.request(_wifiOnly.value)
        WorkManager.getInstance(context).enqueueUniqueWork(ChapterDownloadWorker.WORK_NAME, policy, request)
    }

    /** Ids of this novel's downloaded chapters, live, so ticks appear as the worker saves each one. */
    fun downloadedChapterIds(novelId: String): Flow<Set<String>> =
        chapterDao.observeDownloadedChapterIds(novelId).map { it.toSet() }

    // Get downloaded chapter content
    suspend fun getDownloadedContent(chapterId: String): String? {
        return withContext(Dispatchers.IO) {
            chapterDao.getChapterById(chapterId)?.content
        }
    }

    // Check if chapter is downloaded
    suspend fun isChapterDownloaded(chapterId: String): Boolean {
        return withContext(Dispatchers.IO) {
            chapterDao.getChapterById(chapterId)?.isDownloaded == true
        }
    }

    // Get download count for a novel
    fun getDownloadedChapterCount(novelId: String): Flow<Int> {
        return chapterDao.getDownloadedChapterCount(novelId)
    }

    // Delete a single chapter download
    suspend fun deleteChapterDownload(chapterId: String) {
        withContext(Dispatchers.IO) {
            val novelId = chapterDao.getChapterById(chapterId)?.novelId
            if (novelId != null && isRemoteBook(novelId)) remote.delete(novelId, chapterId)
            else chapterDao.deleteDownload(chapterId)
        }
    }

    // Delete all downloads for a novel
    suspend fun deleteAllDownloads(novelId: String) {
        withContext(Dispatchers.IO) {
            // A source comic's pages are rows and files: clear them chapter by chapter to free the space.
            if (isRemoteBook(novelId)) (chapterDao.getDownloadedChapterIds(novelId) + chapterDao.getCachedChapterIds(novelId)).forEach { remote.delete(novelId, it) }
            chapterDao.deleteAllDownloadsForNovel(novelId)
        }
    }

    private suspend fun isRemoteBook(novelId: String) =
        isRemoteComic(novelId, novelDao.getNovelById(novelId)?.contentType)

    companion object {
        const val PREFS_NAME = "chapter_downloads"
        const val PREF_PAUSED = "paused"
        const val PREF_WIFI_ONLY = "wifi_only"
        const val PREF_SOURCES_AT_ONCE = "sources_at_once"
        const val PREF_DELETE_AFTER_READING = "delete_after_reading"
        const val PREF_PAGES_PER_SITE = "pages_per_site"

        fun readPagesPerSite(context: Context): Int =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(PREF_PAGES_PER_SITE, HostLimitedImageHttp.DEFAULT_PER_HOST)
                .coerceIn(HostLimitedImageHttp.MIN_PER_HOST, HostLimitedImageHttp.MAX_PER_HOST)

        /** Applies the saved "Pages at once per site". Call at startup. */
        fun applyPagesPerSite(context: Context) { HostLimitedImageHttp.cap = readPagesPerSite(context) }
    }
}
