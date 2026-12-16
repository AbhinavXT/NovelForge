package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.DownloadManager
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.GroupPrefs
import com.abhinavxt.novelforge.data.visibleChapters
import com.abhinavxt.novelforge.data.manga.visibleNeighbour
import com.abhinavxt.novelforge.data.manga.ChapterSegment
import com.abhinavxt.novelforge.data.manga.ChapterSession
import com.abhinavxt.novelforge.data.manga.ChapterWindow
import com.abhinavxt.novelforge.data.manga.PageKey
import com.abhinavxt.novelforge.data.manga.TailState
import com.abhinavxt.novelforge.data.manga.WindowChapter
import com.abhinavxt.novelforge.data.manga.WindowStatus
import com.abhinavxt.novelforge.data.manga.flatIndexOf
import com.abhinavxt.novelforge.data.manga.layoutSegments
import com.abhinavxt.novelforge.data.manga.segmentAtFlatIndex
import com.abhinavxt.novelforge.data.manga.shouldAppend
import com.abhinavxt.novelforge.data.manga.unloadSet
import com.abhinavxt.novelforge.data.manga.PageLoad
import com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader
import com.abhinavxt.novelforge.data.manga.SessionStatus
import com.abhinavxt.novelforge.data.manga.refsFromLoads
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.manga.MangaPageRef
import com.abhinavxt.novelforge.data.manga.MangaPreferences
import com.abhinavxt.novelforge.data.manga.TARGET_LAST_PAGE
import com.abhinavxt.novelforge.data.manga.MangaReaderMode
import com.abhinavxt.novelforge.data.manga.AutoDetect
import com.abhinavxt.novelforge.data.manga.autoDetectMode
import com.abhinavxt.novelforge.data.manga.buildPageRefs
import com.abhinavxt.novelforge.data.manga.buildSpreads
import com.abhinavxt.novelforge.data.manga.positionForMode
import com.abhinavxt.novelforge.data.manga.isOpeningPosition
import com.abhinavxt.novelforge.data.manga.resolveStart
import com.abhinavxt.novelforge.data.manga.pickSpreadMode
import com.abhinavxt.novelforge.data.manga.spreadRtlFor
import com.abhinavxt.novelforge.data.manga.shouldRetryOnReconnect
import com.abhinavxt.novelforge.data.model.ReaderSettings
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import com.abhinavxt.novelforge.data.recs.shouldShowWhatNext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

sealed interface MangaReaderUiState {
    data object Loading : MangaReaderUiState
    /** A remote chapter's page list is being resolved; [total] stays 0 (the reader opens as soon as the list is known). */
    data class Downloading(val done: Int = 0, val total: Int = 0) : MangaReaderUiState
    data class Error(val message: String, val canRetry: Boolean = false) : MangaReaderUiState
    data class Ready(
        val title: String,
        val mode: MangaReaderMode,
        val pages: List<MangaPageRef>,
        val chapterTitles: Map<Int, String>,
        val startIndex: Int,
        val startOffset: Float,
        val spreadRtl: Boolean = false,
        val coverAlone: Boolean = true,
        val spreadShift: Boolean = false,
        val chapterId: String = "",
        val hasPrevious: Boolean = false,
        val hasNext: Boolean = false,
        /** Every chapter of the book, for the reader's chapter list. */
        val chapterEntries: List<ReaderContentsEntry> = emptyList(),
        /**
         * Remote chapters: per-page load state, parallel to [pages]. A page that is not [PageLoad.Ready] has a
         * placeholder ref (no file, portrait size). Empty for local comics and whole-book strips.
         */
        val pageLoads: List<PageLoad> = emptyList(),
        /** The chapter on screen. Differs from [chapterId] (the anchor, fixed while the strip grows) in a webtoon strip. */
        val visibleChapterId: String = chapterId,
        /** Remote webtoon: where each loaded chapter sits in [pages]; paged: just the anchor chapter. Empty for local comics. */
        val segments: List<ChapterSegment> = emptyList(),
        /** What follows the last chapter of the strip; [TailState.None] for local comics. */
        val tail: TailState = TailState.None
    ) : MangaReaderUiState {
        /** True while page [index] of a remote chapter has no image on disk yet. */
        fun isPlaceholder(index: Int) = pageLoads.getOrNull(index).let { it != null && it !is PageLoad.Ready }
    }
}

/** A position to save, by chapter and page so unloading chapters cannot shift it. */
private data class SavedPosition(val chapterId: String, val chapterNumber: Int, val pageIndex: Int, val offset: Float)

/** A reading position: flat page index plus the scrolled-past fraction of that page (webtoon). */
data class MangaPosition(val index: Int, val offset: Float)

@OptIn(FlowPreview::class)
class MangaReaderViewModel(
    private val novelId: String,
    initialChapterId: String,
    private var targetPage: Int,
    private val repository: NovelRepository,
    private val statsTracker: ReadingStatsTracker?,
    private val preferences: MangaPreferences,
    /** Non-null for source-backed books: chapters are downloaded on demand and read one at a time. */
    private val downloader: RemoteChapterDownloader? = null,
    private val downloadManager: DownloadManager? = null,
    /** True on an unmetered network; gates the next-chapter prefetch when "Load ahead only on Wi-Fi" is on. */
    private val isUnmetered: () -> Boolean = { true },
    /** Connectivity; when it comes back, failed pages are retried once. Null: no auto-retry. */
    private val online: Flow<Boolean>? = null,
    /** The series' scanlator group choices: hidden groups and hidden duplicates are skipped by next/previous. */
    private val groupPrefs: GroupPrefs = GroupPrefs(),
    appContext: android.content.Context? = null
) : ViewModel() {

    private val whatNextModel = WhatNextModel(viewModelScope, appContext?.applicationContext, novelId, repository)
    private val atBookEnd = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** The "What next" card: the reader is on the final page of a book that is over (never for an ongoing book). */
    val whatNextVisible: StateFlow<Boolean> = combine(atBookEnd, whatNextModel.isOver) { end, over ->
        shouldShowWhatNext(end, over)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Cached "More like this"; loads only through [loadWhatNext]. */
    val whatNext: StateFlow<MoreLikeUi> = whatNextModel.state

    fun loadWhatNext() = whatNextModel.load()

    /** The anchor: set by a hard open or a paged swap, never while a webtoon strip grows (the reader is keyed on it). */
    private var chapterId = initialChapterId
    /** The chapter whose page is on screen. */
    private var visibleId = initialChapterId
    private var chapterList: List<Chapter> = emptyList()
    /** Ids of the chapters the group preference shows; navigation steps between these. */
    private var visibleSet: Set<String> = emptySet()
    private val remote get() = downloader != null && !novelId.startsWith("local_")

    private val _state = MutableStateFlow<MangaReaderUiState>(MangaReaderUiState.Loading)
    val state: StateFlow<MangaReaderUiState> = _state

    /** Reader settings shared with the text reader: tap zones, volume keys, keep-screen-on. */
    val settings: StateFlow<ReaderSettings> = repository.getReaderSettingsFlow()
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReaderSettings())

    /** One-line messages for the screen to toast (e.g. the webtoon auto-switch). */
    // A buffered channel keeps a notice emitted while no screen is collecting (e.g. mid-rotation) until it is shown once.
    private val _notices = kotlinx.coroutines.channels.Channel<String>(4, BufferOverflow.DROP_OLDEST)
    val notices: kotlinx.coroutines.flow.Flow<String> = _notices.receiveAsFlow()

    /** The mode stored on the book when it was opened; null = the user never chose one. */
    private var storedMode: String? = null

    private val position = MutableStateFlow<SavedPosition?>(null)
    private var lastSaved: SavedPosition? = null
    private var sessionChapterId: String? = null
    private var finishedMarked = false
    private var openingPosition: Pair<Int, Float>? = null
    private var moved = false
    private var current: MangaPosition? = null
    private var currentKey: PageKey? = null
    private var tailVisibleNow = false
    private var loadJob: Job? = null
    /** Highest chapter number counted as read in this reader session; a move to a lower or equal one is never counted. */
    private var maxCountedNumber = Int.MIN_VALUE
    /** Chapters already reported to the finished-chapter cleanup, so scrolling back and forth across a divider reports once. */
    private val finishedReported = HashSet<String>()
    /** The chapter reading progress points at (saved or loaded), kept on exit even when it is not the visible one. */
    private var progressChapterId: String? = null
    /** Chapters whose append was abandoned (hard jump, exit) and may hold partial files. */
    private val abandonedAppends = HashSet<String>()

    /** The chapters held (previous, current, next) and their sessions; each session is released exactly once by [unload]. */
    private var window = ChapterWindow()
    private val sessions = LinkedHashMap<String, ChapterSession>()
    private val sessionJobs = HashMap<String, Job>()
    private val loadsOf = HashMap<String, List<PageLoad>>()
    private var appendJob: Job? = null
    /** Set by a paged swap until the new reader reports a position, so a double tap cannot skip a chapter. */
    private var swapPending = false
    private val focusIndex = MutableSharedFlow<Pair<String, Int>>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Survives viewModelScope cancellation so the last position is written on the way out. */
    private val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        loadJob = viewModelScope.launch { load() }
        viewModelScope.launch { focusIndex.debounce(FOCUS_DEBOUNCE_MS).collect { (id, page) -> sessions[id]?.focus(page) } }
        online?.let { flow ->
            viewModelScope.launch {
                var was: Boolean? = null
                flow.collect { now ->
                    val loads = (_state.value as? MangaReaderUiState.Ready)?.pageLoads.orEmpty()
                    if (shouldRetryOnReconnect(was, now, loads)) retryFailedPages()
                    if (was == false && now && !(preferences.view.loadAheadWifiOnly && !isUnmetered())) retryTail()
                    was = now
                }
            }
        }
        viewModelScope.launch {
            // Debounce saves when the reader settles; sample saves during continuous scrolling.
            merge(position.debounce(SAVE_DEBOUNCE_MS), position.sample(SAVE_INTERVAL_MS))
                .collect { it?.let { p -> save(p) } }
        }
    }

    private suspend fun load() {
        try {
            val book = repository.getMangaBookInfo(novelId)
            if (book == null) {
                _state.value = MangaReaderUiState.Error("This book is no longer in your library.")
                return
            }
            val chapters = repository.getChapters(novelId).first().sortedBy { it.number }
            chapterList = chapters
            visibleSet = visibleChapters(chapters, groupPrefs).map { it.id }.toSet()
            val numbers = chapters.associate { it.id to it.number }
            val refs = if (remote) {
                loadRemoteRefs(chapters, numbers) ?: return
            } else {
                buildPageRefs(repository.getMangaPages(novelId), numbers)
            }
            if (refs.isEmpty()) {
                _state.value = MangaReaderUiState.Error("This book has no pages.")
                return
            }
            val chapterNumber = numbers[chapterId] ?: refs.first().chapterNumber
            val progress = repository.getReadingProgress(novelId)
            progressChapterId = progress?.currentChapterId
            val start = resolveStart(
                refs = refs,
                chapterNumber = chapterNumber,
                targetPage = targetPage,
                savedChapterNumber = progress?.takeIf { it.currentChapterId == chapterId }?.currentChapterNumber,
                savedPage = progress?.paragraphIndex ?: 0,
                savedOffset = progress?.pageOffset ?: 0f
            )
            storedMode = book.second
            val loadedMode = MangaReaderMode.resolve(book.second, preferences.defaultReaderMode)
            _state.value = layout(MangaReaderUiState.Ready(
                title = book.first,
                mode = loadedMode,
                // SPREAD_RTL / SPREAD_LTR carry their own direction; legacy SPREAD follows the app default.
                spreadRtl = spreadRtlFor(loadedMode, preferences.spreadRtl),
                coverAlone = preferences.spreadCoverAlone,
                pages = refs,
                chapterTitles = chapters.associate { it.number to it.title },
                startIndex = start.index,
                startOffset = start.offset,
                chapterId = chapterId,
                hasPrevious = false,
                hasNext = false,
                chapterEntries = chapters.map { ReaderContentsEntry(it.title, 0, it.id, it.url, 0) },
                pageLoads = emptyList()
            ))
            targetPage = 0
            sessions[chapterId]?.let { s ->
                s.focus(start.index)
                observeSession(chapterId, s)
            }
            // Do not save the opening position: only real movement may overwrite saved progress.
            openingPosition = start.index to start.offset
            onPosition(start.index, start.offset)
            maybeAutoDetect()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("MangaReaderViewModel", "load failed", e)
            _state.value = MangaReaderUiState.Error("Could not open this book.")
        }
    }

    private fun idxOf(id: String) = chapterList.indexOfFirst { it.id == id }
    private fun nextOf(id: String) = visibleNeighbour(chapterList, visibleSet, id, 1)
    private fun prevOf(id: String) = visibleNeighbour(chapterList, visibleSet, id, -1)
    private fun numberOf(id: String) = chapterList.firstOrNull { it.id == id }?.number

    /**
     * Opens the chapter's session and returns its refs as soon as the page list is known (placeholders for pages
     * not on disk yet). Null after publishing an error.
     */
    private suspend fun loadRemoteRefs(chapters: List<Chapter>, numbers: Map<String, Int>): List<MangaPageRef>? {
        val chapter = chapters.firstOrNull { it.id == chapterId }
        if (chapter == null) {
            _state.value = MangaReaderUiState.Error("This chapter is no longer in the book.")
            return null
        }
        _state.value = MangaReaderUiState.Downloading()
        // Not cancellable: a holder acquired here must reach release() even if this load is superseded.
        val s = withContext(NonCancellable) { downloader!!.open(novelId, chapterId, chapter.url) }
        if (!currentCoroutineContext().isActive) {
            s.release()
            throw CancellationException()
        }
        releaseAll()
        sessions[chapterId] = s
        window = window.reset(WindowChapter(chapterId, numbers.getValue(chapterId), true, WindowStatus.Listing))
        val loads = combine(s.pages, s.status) { p, st -> p to st }
            .first { (p, st) -> p.isNotEmpty() || st != SessionStatus.RESOLVING }.first
        if (loads.isEmpty()) {
            _state.value = MangaReaderUiState.Error(s.error ?: "Could not load this chapter", canRetry = true)
            releaseAll()
            return null
        }
        loadsOf[chapterId] = loads
        window = window.replace(window.chapters.first().copy(status = WindowStatus.Ready))
        return refsFromLoads(chapterId, numbers.getValue(chapterId), loads)
    }

    /** Mirrors a session's per-page state into the window and [state]. */
    private fun observeSession(id: String, s: ChapterSession) {
        sessionJobs.remove(id)?.cancel()
        sessionJobs[id] = viewModelScope.launch {
            launch {
                s.pages.collect { loads ->
                    if (window.indexOf(id) < 0) return@collect
                    if (loads.isNotEmpty()) {
                        loadsOf[id] = loads
                        window.chapters.firstOrNull { it.chapterId == id }?.takeIf { it.status !is WindowStatus.Ready }
                            ?.let { window = window.replace(it.copy(status = WindowStatus.Ready)) }
                        publish()
                        maybeAutoDetect()
                    }
                }
            }
            launch {
                s.status.collect { st ->
                    if (window.indexOf(id) < 0) return@collect
                    if (st != SessionStatus.RESOLVING && s.pages.value.isEmpty()) fail(id, s.error ?: "Could not load this chapter")
                    else maybeAppend()
                }
            }
        }
    }

    /** A window chapter whose page list never resolved: its session goes, the tail offers Retry. */
    private fun fail(id: String, message: String) {
        val wc = window.chapters.firstOrNull { it.chapterId == id } ?: return
        sessionJobs.remove(id)?.cancel()
        sessions.remove(id)?.release()
        loadsOf.remove(id)
        window = window.replace(wc.copy(status = WindowStatus.Failed(message)))
        publish()
    }

    /**
     * One-shot per series: when the user never chose a mode, a median page taller than 1.8 widths switches the
     * book to the webtoon layout. Decided once enough pages are on disk; a user choice always wins.
     */
    private fun maybeAutoDetect() {
        val ready = _state.value as? MangaReaderUiState.Ready ?: return
        val readyPages = ready.pages.filterIndexed { i, _ -> !ready.isPlaceholder(i) }
        val decision = autoDetectMode(
            userChose = preferences.modeChosenFor(novelId),
            alreadyDecided = preferences.autoDetectDoneFor(novelId),
            storedMode = storedMode,
            readyPages = readyPages,
            allReady = readyPages.size == ready.pages.size
        )
        if (decision == AutoDetect.WAIT) return
        preferences.setAutoDetectDone(novelId)
        if (decision == AutoDetect.WEBTOON && ready.mode != MangaReaderMode.WEBTOON) {
            storedMode = MangaReaderMode.WEBTOON.name
            viewModelScope.launch { runCatching { repository.setMangaReaderMode(novelId, MangaReaderMode.WEBTOON.name) } }
            relayout(ready.copy(mode = MangaReaderMode.WEBTOON, spreadRtl = false), true)
            _notices.trySend("Switched to webtoon (change in settings)")
        }
    }

    // ── Chapter window ──────────────────────────────────────────────────

    /**
     * Rebuilds the remote strip from the window: a webtoon concatenates every loaded chapter, a paged mode shows
     * the anchor only. Local comics pass through untouched.
     */
    private fun layout(r: MangaReaderUiState.Ready): MangaReaderUiState.Ready {
        if (!remote) return r
        val webtoon = r.mode == MangaReaderMode.WEBTOON
        val ids = (if (webtoon) window.ids else listOf(chapterId)).filter { loadsOf[it].orEmpty().isNotEmpty() && numberOf(it) != null }
        val segments = layoutSegments(ids.map { Triple(it, numberOf(it)!!, loadsOf.getValue(it).size) })
        val lastId = ids.lastOrNull() ?: chapterId
        return r.copy(
            pages = ids.flatMap { refsFromLoads(it, numberOf(it)!!, loadsOf.getValue(it)) },
            pageLoads = ids.flatMap { loadsOf.getValue(it) },
            chapterId = chapterId,
            visibleChapterId = visibleId,
            segments = segments,
            tail = tailFor(lastId),
            hasPrevious = prevOf(visibleId) != null,
            hasNext = nextOf(visibleId) != null
        )
    }

    private fun tailFor(lastId: String): TailState {
        val next = nextOf(lastId) ?: return TailState.End
        return when (val st = window.chapters.firstOrNull { it.chapterId == next.id }?.status) {
            WindowStatus.Listing -> TailState.Loading(next.number)
            is WindowStatus.Failed -> TailState.Failed(next.id, st.message)
            else -> TailState.Next(next.id, next.number)
        }
    }

    /** Re-lays the strip out after the window changed, keeping the reader's position by key. */
    private fun publish() {
        _state.update { if (it is MangaReaderUiState.Ready) layout(it) else it }
        val key = currentKey ?: return
        val ready = _state.value as? MangaReaderUiState.Ready ?: return
        if (ready.segments.isEmpty()) return
        flatIndexOf(ready.segments, key.chapterId, key.pageIndex).takeIf { it >= 0 }
            ?.let { current = MangaPosition(it, current?.offset ?: 0f) }
    }

    private fun releaseAll() {
        appendJob?.cancel(); appendJob = null
        sessionJobs.values.forEach { it.cancel() }
        sessionJobs.clear()
        sessions.values.forEach { it.release() }
        sessions.clear()
        loadsOf.clear()
        window = ChapterWindow()
    }

    /** Drops [ids] from the window (sessions released, strip shrinks) and deletes their reader-cached files. */
    private fun unload(ids: Collection<String>) {
        if (ids.isEmpty()) return
        for (id in ids) {
            sessionJobs.remove(id)?.cancel()
            sessions.remove(id)?.release()
            loadsOf.remove(id)
        }
        window = window.remove(ids)
        deleteTransientLater(ids)
    }

    /** Deletion waits for the released sessions to let go, so it is tried a few times; it skips explicit downloads. */
    private fun deleteTransientLater(ids: Collection<String>, except: Set<String>? = null) {
        val d = downloader ?: return
        if (ids.isEmpty() && except == null) return
        flushScope.launch {
            var pending = ids.toSet()
            repeat(3) { attempt ->
                if (attempt > 0) {
                    if (pending.isEmpty() && except == null) return@launch
                    delay(250)
                }
                runCatching {
                    if (pending.isNotEmpty()) pending = pending - d.deleteTransient(novelId, pending).toSet()
                    if (except != null) d.deleteTransientExcept(novelId, except)
                }
            }
        }
    }

    /** The next chapter joins the strip once the reader is close to the end of the last loaded one. */
    private fun maybeAppend() {
        if (!remote || downloader == null) return
        val key = currentKey ?: return
        if (key.chapterId != visibleId || window.chapters.lastOrNull()?.chapterId != visibleId) return
        val loads = loadsOf[visibleId] ?: return
        val complete = sessions[visibleId]?.status?.value == SessionStatus.COMPLETE
        // Not at the end card yet: wait for this chapter to finish so two chapters do not compete for the connection.
        if (!complete && !tailVisibleNow) return
        val wifiGate = preferences.view.loadAheadWifiOnly && !isUnmetered()
        if (shouldAppend(key.pageIndex, loads.size, preferences.view.preloadAhead, true, wifiGate, tailVisibleNow)) appendNext()
    }

    /** Opens the chapter after the last one in the window, one at a time. */
    private fun appendNext() {
        val d = downloader ?: return
        if (!remote || appendJob?.isActive == true) return
        val last = window.chapters.lastOrNull() ?: return
        if (last.status !is WindowStatus.Ready) return
        val next = nextOf(last.chapterId) ?: return
        if (window.indexOf(next.id) >= 0) return
        val before = window.ids
        window = window.append(WindowChapter(next.id, next.number, true, WindowStatus.Listing), keepId = visibleId)
        unload(before - window.ids.toSet())
        publish()
        appendJob = viewModelScope.launch {
            var opened: ChapterSession? = null
            var kept = false
            try {
                // Not cancellable, like the first open: an acquired holder must reach release() even if this job is
                // cancelled meanwhile, so the session is captured inside the block.
                withContext(NonCancellable) { opened = d.open(novelId, next.id, next.url) }
                val s = opened ?: return@launch
                if (!currentCoroutineContext().isActive || window.indexOf(next.id) < 0) return@launch
                sessions.put(next.id, s)?.release()
                observeSession(next.id, s)
                kept = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("MangaReaderViewModel", "append failed", e)
                fail(next.id, "Could not load the next chapter")
            } finally {
                if (!kept) {
                    // An abandoned append: let go of the session, then clear what it started unless it is next to the reader.
                    opened?.release()
                    if (opened != null && window.indexOf(next.id) < 0) {
                        abandonedAppends += next.id
                        val at = idxOf(visibleId)
                        if (idxOf(next.id) !in (at - 1)..(at + 1)) deleteTransientLater(listOf(next.id))
                    }
                }
            }
        }
    }

    /** The tail card's Load button (a metered link, or the early load did not start). */
    fun loadNext() = appendNext()

    /** The tail card's Retry button, and the reconnect hook: reopens a next chapter that failed to load. */
    fun retryTail() {
        val last = window.chapters.lastOrNull() ?: return
        if (last.status !is WindowStatus.Failed) return
        window = window.remove(listOf(last.chapterId))
        appendNext()
    }

    /** Re-queues one failed page ([index] is flat in the strip). */
    fun retryPage(index: Int) {
        val ready = _state.value as? MangaReaderUiState.Ready ?: return
        val seg = segmentAtFlatIndex(ready.segments, index)
        if (seg != null) sessions[seg.chapterId]?.retry(index - seg.firstIndex) else sessions[chapterId]?.retry(index)
    }

    fun retryFailedPages() { sessions.values.toList().forEach { it.retry(null) } }

    fun retry() {
        if (_state.value is MangaReaderUiState.Error) openChapter(visibleId, force = true)
    }

    /**
     * Paged: swaps to the next chapter at once when it is already loaded. Webtoon, or not loaded yet: opens it
     * (the webtoon reader jumps within the strip by itself when the next chapter is already part of it).
     */
    fun nextChapter() {
        if (!remote || swapPending) return
        val next = nextOf(visibleId) ?: return
        val ready = _state.value as? MangaReaderUiState.Ready
        val loaded = window.chapters.firstOrNull { it.chapterId == next.id }?.status is WindowStatus.Ready &&
            loadsOf[next.id].orEmpty().isNotEmpty()
        if (ready != null && ready.mode != MangaReaderMode.WEBTOON && loaded) swapTo(ready, next.id) else openChapter(next.id)
    }

    /** Chapter list pick for remote books; a no-op for local comics (the screen seeks within the strip). */
    fun openChapterById(id: String) = openChapter(id)

    /** Moving back from the start card: the previous chapter opens at its last page, as if you had scrolled back into it. */
    fun previousChapter() = prevOf(visibleId)?.let { openChapter(it.id, atLastPage = true) }

    /** Paged: [id] (already in the window) becomes the shown chapter without a loading screen. */
    private fun swapTo(shown: MangaReaderUiState.Ready, id: String) {
        val from = visibleId
        val pending = position.value
        viewModelScope.launch { pending?.let { save(it) } }
        swapPending = true
        position.value = null
        lastSaved = null
        current = null
        currentKey = null
        openingPosition = null
        moved = true
        finishedMarked = false
        atBookEnd.value = false
        tailVisibleNow = false
        chapterId = id
        visibleId = id
        _state.value = layout(shown.copy(startIndex = 0, startOffset = 0f))
        afterVisibleChange(from, id)
    }

    /**
     * Remote books only: swaps the reader to [id], downloading it if needed. Ignored unless a chapter is
     * on screen ([force] lets a retry start from the error state), so a double tap cannot skip a chapter.
     */
    private fun openChapter(id: String, force: Boolean = false, atLastPage: Boolean = false) {
        if (!remote) return
        val shown = _state.value as? MangaReaderUiState.Ready
        if (shown == null && !force) return
        if (swapPending && !force) return
        swapPending = false
        if (atLastPage) targetPage = TARGET_LAST_PAGE
        val pending = position.value
        val prevOfVisible = prevOf(visibleId)
        val isStep = nextOf(visibleId)?.id == id
        // A hard jump: the window collapses to the target; what falls outside target-1..target+1 is deleted.
        val old = window.ids
        val keep = listOfNotNull(prevOf(id)?.id, id, nextOf(id)?.id).toSet()
        releaseAll()
        deleteTransientLater(old.filter { it !in keep })
        position.value = null
        lastSaved = null
        current = null
        currentKey = null
        openingPosition = null
        // Choosing a chapter is itself a move: Continue Reading must resume here, not at the previous chapter.
        moved = !force
        maxCountedNumber = Int.MIN_VALUE
        finishedMarked = false
        atBookEnd.value = false
        tailVisibleNow = false
        chapterId = id
        visibleId = id
        _state.value = MangaReaderUiState.Loading
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            // Saved against the chapter that was on screen, not the one being opened.
            if (shown != null) pending?.let { save(it) }
            // Same rule as the text reader: moving on to the next chapter frees the one before the finished one.
            if (prevOfVisible != null && isStep && finishedReported.add(prevOfVisible.id)) {
                downloadManager?.onChapterFinished(novelId, prevOfVisible.id, readingChapterId = id)
            }
            load()
        }
    }

    /** The visible chapter moved from [from] to [to]: finished-chapter cleanup, unloading, strip bookkeeping. */
    private fun afterVisibleChange(from: String, to: String) {
        val before = prevOf(from)
        if (before != null && nextOf(from)?.id == to && finishedReported.add(before.id)) {
            downloadManager?.onChapterFinished(novelId, before.id, readingChapterId = to)
        }
        unload(unloadSet(window, to))
        publish()
    }

    /**
     * Called by the screen whenever the visible page (or scroll within it) changes, by flat index in the current
     * pages. Local comics use this; remote strips report by key because unloading chapters shifts the indices.
     * [atEnd] is true when the bottom of the book's last page is on screen.
     */
    fun onPosition(index: Int, offset: Float, atEnd: Boolean = false, tailVisible: Boolean = false) {
        val ready = _state.value as? MangaReaderUiState.Ready ?: run { atBookEnd.value = false; return }
        applyPosition(ready, index, offset, atEnd, tailVisible)
    }

    /** As [onPosition], for the page [pageIndex] of [chapterId]; ignored when that chapter is no longer in the strip. */
    fun onPosition(chapterId: String, pageIndex: Int, offset: Float, atEnd: Boolean = false, tailVisible: Boolean = false) {
        val ready = _state.value as? MangaReaderUiState.Ready ?: run { atBookEnd.value = false; return }
        val index = if (ready.segments.isNotEmpty()) flatIndexOf(ready.segments, chapterId, pageIndex)
        else ready.pages.indexOfFirst { it.chapterId == chapterId && it.pageIndex == pageIndex }
        if (index < 0) { atBookEnd.value = false; return }
        applyPosition(ready, index, offset, atEnd, tailVisible)
    }

    private fun applyPosition(ready: MangaReaderUiState.Ready, index: Int, offset: Float, atEnd: Boolean, tailVisible: Boolean) {
        val page = ready.pages.getOrNull(index) ?: run { atBookEnd.value = false; return }
        current = MangaPosition(index, offset)
        currentKey = PageKey(page.chapterId, page.pageIndex)
        if (!moved) {
            val open = openingPosition
            if (open == null || !isOpeningPosition(open.first, open.second, index, offset)) moved = true
        }
        val saved = SavedPosition(page.chapterId, page.chapterNumber, page.pageIndex, offset)
        if (moved) position.value = saved
        if (remote) {
            if (page.chapterId == visibleId) swapPending = false
            focusIndex.tryEmit(page.chapterId to page.pageIndex)
            tailVisibleNow = tailVisible
            if (page.chapterId != visibleId && window.indexOf(page.chapterId) >= 0) {
                val from = visibleId
                visibleId = page.chapterId
                afterVisibleChange(from, visibleId)
            }
            maybeAppend()
            // Reaching a chapter's last page is saved at once so "read" is never lost to the debounce.
            val seg = segmentAtFlatIndex(ready.segments, index)
            if (moved && (if (seg != null) index == seg.endIndex - 1 else index == ready.pages.lastIndex)) {
                viewModelScope.launch { save(saved) }
            }
        }
        val sessionNumber = sessionChapterId?.let { numberOf(it) }
        // Only a forward move starts a new stats session: jitter back across a divider keeps the current one.
        if (sessionChapterId == null || (sessionChapterId != page.chapterId && (sessionNumber == null || page.chapterNumber > sessionNumber))) {
            sessionChapterId = page.chapterId
            // A manga session counts time only: there are no words to credit.
            viewModelScope.launch { statsTracker?.startSession(novelId, page.chapterId, "") }
        }
        val endOfBook = if (remote) ready.tail == TailState.End && ready.segments.lastOrNull()?.let { index == it.endIndex - 1 } == true
        else index == ready.pages.lastIndex && !ready.hasNext
        // The card also needs the page's chapter to be positively the last visible one (an unloaded list is not "the end").
        val visible = chapterList.filter { it.id in visibleSet }
        atBookEnd.value = atEnd && endOfBook &&
            com.abhinavxt.novelforge.data.recs.isLastChapterIndex(visible.size, visible.indexOfFirst { it.id == page.chapterId })
        if (!finishedMarked && atEnd && endOfBook) {
            finishedMarked = true
            viewModelScope.launch { runCatching { repository.markFinished(novelId) } }
        }
    }

    /**
     * Applies a mode change for this book only; [makeDefault] additionally stores it as the app default
     * (the only call that writes [MangaPreferences]). A spread requested without a direction keeps the
     * direction of the current paged or spread mode. [spreadsFit] says whether the screen has room for
     * spreads, so a narrow-screen fallback keeps the exact page it shows.
     */
    fun setMode(mode: MangaReaderMode, makeDefault: Boolean, spreadsFit: Boolean = true) {
        val ready = _state.value as? MangaReaderUiState.Ready ?: return
        val next = pickSpreadMode(mode, ready.mode, preferences.spreadRtl)
        preferences.setModeChosen(novelId)
        if (makeDefault) preferences.defaultReaderMode = next.name
        if (next != ready.mode) {
            viewModelScope.launch { runCatching { repository.setMangaReaderMode(novelId, next.name) } }
        }
        relayout(ready.copy(mode = next, spreadRtl = spreadRtlFor(next, preferences.spreadRtl)), spreadsFit)
    }

    /** Spread direction is part of this book's mode (SPREAD_RTL / SPREAD_LTR); no global value changes. */
    fun setSpreadOptions(
        rtl: Boolean? = null,
        coverAlone: Boolean? = null,
        shift: Boolean? = null,
        spreadsFit: Boolean = true
    ) {
        val ready = _state.value as? MangaReaderUiState.Ready ?: return
        coverAlone?.let { preferences.spreadCoverAlone = it }
        var next = ready.mode
        if (rtl != null && ready.mode.isSpread) {
            next = if (rtl) MangaReaderMode.SPREAD_RTL else MangaReaderMode.SPREAD_LTR
            if (next != ready.mode) {
                preferences.setModeChosen(novelId)
                viewModelScope.launch { runCatching { repository.setMangaReaderMode(novelId, next.name) } }
            }
        }
        relayout(
            ready.copy(
                mode = next,
                spreadRtl = spreadRtlFor(next, preferences.spreadRtl),
                coverAlone = coverAlone ?: ready.coverAlone,
                spreadShift = shift ?: ready.spreadShift
            ),
            spreadsFit
        )
    }

    private fun relayout(next: MangaReaderUiState.Ready, spreadsFit: Boolean) {
        val old = _state.value as? MangaReaderUiState.Ready ?: return
        var laid = next
        var cur = current ?: MangaPosition(old.startIndex, old.startOffset)
        if (remote) {
            // A paged mode shows one chapter: the one on screen. The position is carried over by key, because the
            // page list differs between a webtoon strip and a single chapter.
            if (next.mode != MangaReaderMode.WEBTOON) chapterId = visibleId
            laid = layout(next)
            currentKey?.let { k -> flatIndexOf(laid.segments, k.chapterId, k.pageIndex).takeIf { it >= 0 } }
                ?.let { cur = MangaPosition(it, cur.offset) }
        }
        val spreads = buildSpreads(laid.pages, laid.coverAlone, laid.spreadShift)
        val (index, offset) = positionForMode(cur.index, cur.offset, old.mode, laid.mode, spreads, spreadsFit)
        _state.value = laid.copy(startIndex = index, startOffset = offset)
        onPosition(index, offset)
    }

    /** Serialises saves: two in flight at once could land out of order and leave [lastSaved] disagreeing with the row. */
    private val saveLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun save(p: SavedPosition) = saveLock.withLock {
        if (p == lastSaved) return@withLock
        try {
            // saveReadingProgress counts a chapter as read when the chapter changes, so only forward moves ask for it.
            repository.saveReadingProgress(
                novelId = novelId,
                chapterId = p.chapterId,
                chapterNumber = p.chapterNumber,
                paragraphIndex = p.pageIndex,
                pageOffset = p.offset,
                countRead = p.chapterNumber > maxCountedNumber
            )
            maxCountedNumber = maxOf(maxCountedNumber, p.chapterNumber)
            progressChapterId = p.chapterId
            lastSaved = p
        } catch (e: Exception) {
            Logger.e("MangaReaderViewModel", "save progress failed", e)
        }
    }

    /**
     * Where a rebuilt reader (rotation) should open: the page the reader last reported, mapped by chapter and page
     * onto the current strip, because unloading earlier chapters shifts flat indices. Null before any position.
     */
    fun resumePosition(): MangaPosition? {
        val ready = _state.value as? MangaReaderUiState.Ready ?: return null
        val cur = current ?: return null
        val key = currentKey ?: return cur
        if (ready.segments.isEmpty()) return cur
        val index = flatIndexOf(ready.segments, key.chapterId, key.pageIndex)
        return if (index >= 0) MangaPosition(index, cur.offset) else null
    }

    /** Writes the latest position now (screen stopped, rotation) instead of waiting for the debounce. */
    fun flush() {
        val pending = position.value ?: return
        flushScope.launch(NonCancellable) { save(pending) }
    }

    override fun onCleared() {
        // What the reader leaves behind: the chapter on screen and the one after it; the rest of the cache goes.
        val keep = setOfNotNull(
            visibleId, nextOf(visibleId)?.id,
            progressChapterId?.takeIf { idxOf(it) >= 0 }
        )
        releaseAll()
        // Abandoned appends may be partial folders without a cache row, which the "except" sweep does not list.
        if (remote) deleteTransientLater((abandonedAppends - keep).toList(), except = keep)
        flush()
        statsTracker?.endSessionDetached()
        super.onCleared()
    }

    companion object {
        private const val SAVE_DEBOUNCE_MS = 700L
        private const val SAVE_INTERVAL_MS = 2000L
        private const val FOCUS_DEBOUNCE_MS = 150L

        fun provideFactory(
            novelId: String,
            chapterId: String,
            targetPage: Int,
            repository: NovelRepository,
            statsTracker: ReadingStatsTracker?,
            preferences: MangaPreferences,
            downloader: RemoteChapterDownloader? = null,
            downloadManager: DownloadManager? = null,
            isUnmetered: () -> Boolean = { true },
            online: Flow<Boolean>? = null,
            groupPrefs: GroupPrefs = GroupPrefs(),
            appContext: android.content.Context? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                MangaReaderViewModel(novelId, chapterId, targetPage, repository, statsTracker, preferences, downloader, downloadManager, isUnmetered, online, groupPrefs, appContext) as T
        }
    }
}
