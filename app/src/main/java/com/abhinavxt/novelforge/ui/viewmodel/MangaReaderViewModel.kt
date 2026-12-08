package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.DownloadManager
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.manga.ChapterSession
import com.abhinavxt.novelforge.data.manga.PageLoad
import com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader
import com.abhinavxt.novelforge.data.manga.SessionStatus
import com.abhinavxt.novelforge.data.manga.refsFromLoads
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.manga.MangaPageRef
import com.abhinavxt.novelforge.data.manga.MangaPreferences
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
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
        val pageLoads: List<PageLoad> = emptyList()
    ) : MangaReaderUiState {
        /** True while page [index] of a remote chapter has no image on disk yet. */
        fun isPlaceholder(index: Int) = pageLoads.getOrNull(index).let { it != null && it !is PageLoad.Ready }
    }
}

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
    private val online: Flow<Boolean>? = null
) : ViewModel() {

    private var chapterId = initialChapterId
    private var chapterList: List<Chapter> = emptyList()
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

    private val position = MutableStateFlow<MangaPosition?>(null)
    private var lastSaved: MangaPosition? = null
    private var sessionChapterId: String? = null
    private var finishedMarked = false
    private var openingPosition: Pair<Int, Float>? = null
    private var moved = false
    private var current: MangaPosition? = null
    private var loadJob: Job? = null

    /** The open remote chapter; released exactly once by [releaseSession]. */
    private var session: ChapterSession? = null
    private var sessionJob: Job? = null
    private var pendingLoads: List<PageLoad> = emptyList()
    private var prefetchedFor: String? = null
    private val focusIndex = MutableSharedFlow<Int>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Survives viewModelScope cancellation so the last position is written on the way out. */
    private val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        loadJob = viewModelScope.launch { load() }
        viewModelScope.launch { focusIndex.debounce(FOCUS_DEBOUNCE_MS).collect { session?.focus(it) } }
        online?.let { flow ->
            viewModelScope.launch {
                var was: Boolean? = null
                flow.collect { now ->
                    val loads = (_state.value as? MangaReaderUiState.Ready)?.pageLoads.orEmpty()
                    if (shouldRetryOnReconnect(was, now, loads)) retryFailedPages()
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
            _state.value = MangaReaderUiState.Ready(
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
                hasPrevious = remote && chapterIndex() > 0,
                hasNext = remote && chapterIndex() in 0 until chapters.lastIndex,
                chapterEntries = chapters.map { ReaderContentsEntry(it.title, 0, it.id, it.url, 0) },
                pageLoads = if (remote) pendingLoads else emptyList()
            )
            targetPage = 0
            session?.let { s ->
                s.focus(start.index)
                observeSession(s)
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

    private fun chapterIndex() = chapterList.indexOfFirst { it.id == chapterId }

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
        releaseSession()
        session = s
        val loads = combine(s.pages, s.status) { p, st -> p to st }
            .first { (p, st) -> p.isNotEmpty() || st != SessionStatus.RESOLVING }.first
        if (loads.isEmpty()) {
            _state.value = MangaReaderUiState.Error(s.error ?: "Could not load this chapter", canRetry = true)
            releaseSession()
            return null
        }
        pendingLoads = loads
        return refsFromLoads(chapterId, numbers.getValue(chapterId), loads)
    }

    /** Mirrors the session's per-page state into [state] and starts the next-chapter prefetch once it applies. */
    private fun observeSession(s: ChapterSession) {
        val id = chapterId
        sessionJob = viewModelScope.launch {
            launch {
                s.pages.collect { loads ->
                    _state.update {
                        if (it is MangaReaderUiState.Ready && it.chapterId == id && it.pageLoads != loads) {
                            it.copy(pages = refsFromLoads(id, it.pages.firstOrNull()?.chapterNumber ?: 0, loads), pageLoads = loads)
                        } else it
                    }
                    maybeAutoDetect()
                }
            }
            launch { s.status.collect { maybePrefetch() } }
        }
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

    private fun releaseSession() {
        sessionJob?.cancel()
        sessionJob = null
        session?.release()
        session = null
    }

    /** Next chapter loads only once this one is complete and the reader is near its end. */
    private fun maybePrefetch() {
        val s = session ?: return
        val ready = _state.value as? MangaReaderUiState.Ready ?: return
        val index = current?.index ?: return
        if (s.status.value != SessionStatus.COMPLETE || prefetchedFor == chapterId) return
        if (index < ready.pages.size - PREFETCH_LAST_PAGES) return
        val next = chapterList.getOrNull(chapterIndex() + 1) ?: return
        // Not marked as prefetched, so the next position update retries once the network qualifies.
        if (preferences.view.loadAheadWifiOnly && !isUnmetered()) return
        prefetchedFor = chapterId
        viewModelScope.launch { runCatching { downloader!!.open(novelId, next.id, next.url).let { h -> try { h.await() } finally { h.release() } } } }
    }

    /** Re-queues one failed page (index within this chapter). */
    fun retryPage(index: Int) { session?.retry(index) }

    fun retryFailedPages() { session?.retry(null) }

    fun retry() {
        if (_state.value is MangaReaderUiState.Error) openChapter(chapterId, force = true)
    }

    fun nextChapter() = chapterList.getOrNull(chapterIndex() + 1)?.let { openChapter(it.id) }

    /** Chapter list pick for remote books; a no-op for local comics (the screen seeks within the strip). */
    fun openChapterById(id: String) = openChapter(id)

    fun previousChapter() = chapterList.getOrNull(chapterIndex() - 1)?.let { openChapter(it.id) }

    /**
     * Remote books only: swaps the reader to [id], downloading it if needed. Ignored unless a chapter is
     * on screen ([force] lets a retry start from the error state), so a double tap cannot skip a chapter.
     */
    private fun openChapter(id: String, force: Boolean = false) {
        if (!remote) return
        val shown = _state.value as? MangaReaderUiState.Ready
        if (shown == null && !force) return
        val pending = position.value
        val from = chapterIndex()
        val to = chapterList.indexOfFirst { it.id == id }
        releaseSession()
        position.value = null
        lastSaved = null
        current = null
        openingPosition = null
        // Choosing a chapter is itself a move: Continue Reading must resume here, not at the previous chapter.
        moved = !force
        finishedMarked = false
        chapterId = id
        _state.value = MangaReaderUiState.Loading
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            // Saved against the chapter that was on screen, not the one being opened.
            if (shown != null) pending?.let { save(it, shown) }
            // Same rule as the text reader: moving on to the next chapter frees the one before the finished one.
            if (from >= 1 && to == from + 1) {
                downloadManager?.onChapterFinished(novelId, chapterList[from - 1].id, readingChapterId = id)
            }
            load()
        }
    }

    /**
     * Called by the screen whenever the visible page (or scroll within it) changes. [atEnd] is true
     * when the bottom of the book's last page is on screen.
     */
    fun onPosition(index: Int, offset: Float, atEnd: Boolean = false) {
        val ready = _state.value as? MangaReaderUiState.Ready ?: return
        val page = ready.pages.getOrNull(index) ?: return
        current = MangaPosition(index, offset)
        if (!moved) {
            val open = openingPosition
            if (open == null || !isOpeningPosition(open.first, open.second, index, offset)) moved = true
        }
        if (moved) position.value = MangaPosition(index, offset)
        if (remote) {
            focusIndex.tryEmit(page.pageIndex)
            maybePrefetch()
            // Reaching the chapter's last page is saved at once so "read" is never lost to the debounce.
            if (moved && index == ready.pages.lastIndex) viewModelScope.launch { save(MangaPosition(index, offset)) }
        }
        if (sessionChapterId != page.chapterId) {
            sessionChapterId = page.chapterId
            // A manga session counts time only: there are no words to credit.
            viewModelScope.launch { statsTracker?.startSession(novelId, page.chapterId, "") }
        }
        if (!finishedMarked && atEnd && index == ready.pages.lastIndex && !ready.hasNext) {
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
        val cur = current ?: MangaPosition(old.startIndex, old.startOffset)
        val spreads = buildSpreads(next.pages, next.coverAlone, next.spreadShift)
        val (index, offset) = positionForMode(cur.index, cur.offset, old.mode, next.mode, spreads, spreadsFit)
        _state.value = next.copy(startIndex = index, startOffset = offset)
        onPosition(index, offset)
    }

    private suspend fun save(p: MangaPosition, shown: MangaReaderUiState.Ready? = _state.value as? MangaReaderUiState.Ready) {
        val page = shown?.pages?.getOrNull(p.index) ?: return
        if (p == lastSaved) return
        try {
            // saveReadingProgress also counts a chapter as read when the chapter changes.
            repository.saveReadingProgress(
                novelId = novelId,
                chapterId = page.chapterId,
                chapterNumber = page.chapterNumber,
                paragraphIndex = page.pageIndex,
                pageOffset = p.offset
            )
            lastSaved = p
        } catch (e: Exception) {
            Logger.e("MangaReaderViewModel", "save progress failed", e)
        }
    }

    /** Writes the latest position now (screen stopped, rotation) instead of waiting for the debounce. */
    fun flush() {
        val pending = position.value ?: return
        flushScope.launch(NonCancellable) { save(pending) }
    }

    override fun onCleared() {
        releaseSession()
        flush()
        statsTracker?.endSessionDetached()
        super.onCleared()
    }

    companion object {
        private const val SAVE_DEBOUNCE_MS = 700L
        private const val SAVE_INTERVAL_MS = 2000L
        private const val FOCUS_DEBOUNCE_MS = 150L
        private const val PREFETCH_LAST_PAGES = 5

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
            online: Flow<Boolean>? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                MangaReaderViewModel(novelId, chapterId, targetPage, repository, statsTracker, preferences, downloader, downloadManager, isUnmetered, online) as T
        }
    }
}
