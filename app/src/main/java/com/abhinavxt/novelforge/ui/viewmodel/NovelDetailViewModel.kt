package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.util.FinishForecast
import com.abhinavxt.novelforge.util.PacePoint
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.AppConfig
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.TTSManager
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.BookmarkEntity
import com.abhinavxt.novelforge.data.recs.MoreLikeCache
import com.abhinavxt.novelforge.data.recs.fetchMoreLike
import com.abhinavxt.novelforge.data.recs.readCachedMoreLike
import java.io.File
import com.abhinavxt.novelforge.data.recs.RecCandidate
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.tts.AudioExporter
import com.abhinavxt.novelforge.data.tts.M4BAudiobookBuilder
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface NovelDetailUiState {
    object Loading : NovelDetailUiState
    data class Success(
        val novel: Novel,
        val isInLibrary: Boolean,
        val isLocalNovel: Boolean = false
    ) : NovelDetailUiState
    data class Error(val message: String) : NovelDetailUiState
}

/** "More like this": [items] is null until asked for, empty when nothing was found. */
data class MoreLikeUi(val loading: Boolean = false, val items: List<RecCandidate>? = null, val failed: Boolean = false)

/** A failed load (null) sets [MoreLikeUi.failed]; items shown before ([previous]) stay, otherwise the idle button returns for a retry. */
internal fun moreLikeResult(items: List<RecCandidate>?, previous: List<RecCandidate>? = null) =
    if (items == null) MoreLikeUi(items = previous, failed = true) else MoreLikeUi(items = items)

/** Cached results show at once; null (nothing usable cached) keeps the idle button. */
internal fun moreLikeCached(items: List<RecCandidate>?) = items?.let { MoreLikeUi(items = it) } ?: MoreLikeUi()

/**
 * State behind the reader's "What next" card: whether the book is over, and its "More like this" (cached ones show
 * at once; otherwise [load] runs on a tap, never by itself). [appContext] null (tests) makes everything inert.
 */
class WhatNextModel(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val appContext: Context?,
    private val novelId: String,
    private val repository: NovelRepository
) {
    private val cache = appContext?.let { MoreLikeCache(File(it.cacheDir, "morelike")) }
    private val _isOver = MutableStateFlow(false)
    val isOver: StateFlow<Boolean> = _isOver.asStateFlow()
    private val _state = MutableStateFlow(MoreLikeUi())
    val state: StateFlow<MoreLikeUi> = _state.asStateFlow()

    init {
        scope.launch {
            val over = try { repository.isOver(novelId) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
            _isOver.value = over
            val ctx = appContext
            if (over && ctx != null && cache != null) {
                val cached = withContext(Dispatchers.IO) { readCachedMoreLike(ctx, cache, novelId) }
                if (cached != null && _state.value == MoreLikeUi()) _state.value = moreLikeCached(cached)
            }
        }
    }

    /** Fetches over the network; call only from a tap. */
    fun load() {
        val ctx = appContext ?: return
        val c = cache ?: return
        if (_state.value.loading) return
        val previous = _state.value.items
        _state.value = MoreLikeUi(loading = true, items = previous)
        scope.launch {
            val items = try {
                val novel = repository.getNovelById(novelId) ?: throw IllegalStateException("no book")
                fetchMoreLike(ctx, c, novelId, novel.title, novel.author, novel.contentType, novel.genres, 0) { p ->
                    _state.value = MoreLikeUi(loading = true, items = p)
                }
            } catch (e: CancellationException) {
                _state.value = MoreLikeUi(items = previous)
                throw e
            } catch (e: Exception) {
                Logger.e("WhatNextModel", "What next failed: ${e.message}")
                null
            }
            _state.value = moreLikeResult(items, previous)
        }
    }
}

class NovelDetailViewModel(
    private val novelId: String,
    private val novelUrl: String,
    private val repository: NovelRepository,
    private val ttsManager: TTSManager,
    context: Context,
    private val statsTracker: ReadingStatsTracker? = null
) : ViewModel() {

    // Store application context for M4B builder access
    private val appContext = context.applicationContext

    // Declared before `init`: the init block starts collecting from it.
    private val downloadManager = (appContext as NovelReaderApplication).downloadManager

    private val app = appContext as NovelReaderApplication

    /** Language of this book's source ("en" when unknown); raw when it differs from the translation target. */
    val sourceLang: String = SourceManager.getSourceFromNovelId(novelId)
        ?.let { com.abhinavxt.novelforge.data.source.sourceLanguage(it) } ?: "en"

    private val _translateHint = MutableStateFlow<String?>(null)
    /** "Translating into English" after a raw book was added with translation switched on. */
    val translateHint: StateFlow<String?> = _translateHint.asStateFlow()
    fun consumeTranslateHint() { _translateHint.value = null }

    /** A raw book was just added: switch its translation on when an engine is ready. */
    private suspend fun autoTranslateIfRaw() {
        if ((_uiState.value as? NovelDetailUiState.Success)?.novel?.contentType == "MANGA") return
        val config = app.translationSettings.config.value
        if (!com.abhinavxt.novelforge.data.source.shouldAutoTranslate(sourceLang, config)) return
        app.translations.setTranslateOn(novelId, true)
        _translateHint.value = "Translating into ${config.targetLanguageName}"
    }

    /** Live, so the badge clears when the reader restores the book. */
    val isArchived: StateFlow<Boolean> = repository.getArchivedNovelIds()
        .map { novelId in it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val liked: StateFlow<Boolean> = repository.observeLiked(novelId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val rating: StateFlow<Int> = repository.observeRating(novelId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Tap star [stars]; tapping the current rating clears it. */
    fun rate(stars: Int) {
        viewModelScope.launch { repository.toggleRating(novelId, stars) }
    }

    private var likeBusy = false

    private val _moreLike = MutableStateFlow(MoreLikeUi())
    val moreLike: StateFlow<MoreLikeUi> = _moreLike.asStateFlow()

    private val moreLikeCache = MoreLikeCache(File(appContext.cacheDir, "morelike"))

    init {
        viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { readCachedMoreLike(appContext, moreLikeCache, novelId) }
            // Do not overwrite a load the user already started.
            if (cached != null && _moreLike.value == MoreLikeUi()) _moreLike.value = moreLikeCached(cached)
        }
    }

    /** On demand (it uses the network). Success is cached per book for 7 days; failures are not. */
    fun loadMoreLike(novel: Novel) {
        if (_moreLike.value.loading) return
        val previous = _moreLike.value.items
        _moreLike.value = MoreLikeUi(loading = true, items = previous)
        viewModelScope.launch {
            val items = try {
                // A tap always refetches (the cache was shown on open); a load already running with the same settings is joined.
                fetchMoreLike(appContext, moreLikeCache, novelId, novel.title, novel.author, novel.contentType, novel.genres, novel.chapters.size) { p ->
                    _moreLike.value = MoreLikeUi(loading = true, items = p)
                }
            } catch (e: CancellationException) {
                _moreLike.value = MoreLikeUi(items = previous)
                throw e
            } catch (e: Exception) {
                Logger.e("NovelDetailViewModel", "More like this failed: ${e.message}")
                null
            }
            _moreLike.value = moreLikeResult(items, previous)
        }
    }

    /** In the library: flips the flag. Otherwise likes or unlikes the book without adding it. */
    fun toggleLiked() {
        if (likeBusy) return
        likeBusy = true
        viewModelScope.launch {
            try {
                val state = _uiState.value as? NovelDetailUiState.Success ?: return@launch
                // Outside the library the like is stored on its own; the book is not added.
                if (!state.isInLibrary && !state.isLocalNovel) repository.toggleLikedOutside(state.novel)
                else repository.toggleLiked(novelId)
            } finally {
                likeBusy = false
            }
        }
    }

    /** True while a comic is being rebuilt from its file. */
    private val _reimporting = MutableStateFlow(false)
    val reimporting: StateFlow<Boolean> = _reimporting.asStateFlow()

    /** One-shot result text for a toast after "Re-import file". */
    private val _reimportMessages = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
    val reimportMessages: kotlinx.coroutines.flow.SharedFlow<String> = _reimportMessages

    /** Re-import failures, shown in a dialog so they are not missed. */
    private val _reimportErrors = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
    val reimportErrors: kotlinx.coroutines.flow.SharedFlow<String> = _reimportErrors

    /**
     * Rebuilds an archived comic's pages (restored from a backup or synced from another device)
     * from [uri], or from the stored source file when [uri] is null.
     */
    suspend fun reimportKind(): com.abhinavxt.novelforge.data.manga.MangaImporter.Companion.ReimportKind =
        com.abhinavxt.novelforge.data.manga.MangaImporter(appContext).reimportKind(novelId)

    /** [isFolder] true rebuilds a folder-imported comic from the picked folder tree. */
    fun reimportComic(uri: android.net.Uri?, isFolder: Boolean = false) {
        if (_reimporting.value) return
        _reimporting.value = true
        viewModelScope.launch {
            val result = try {
                val importer = com.abhinavxt.novelforge.data.manga.MangaImporter(appContext)
                if (isFolder && uri != null) importer.reextractFolder(novelId, uri) else importer.reextract(novelId, uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                com.abhinavxt.novelforge.data.epub.EpubImporter.ImportResult.Error("Re-import failed: ${e.message ?: "unknown error"}")
            }
            _reimporting.value = false
            when (result) {
                is com.abhinavxt.novelforge.data.epub.EpubImporter.ImportResult.Success -> {
                    _reimportMessages.tryEmit("Comic restored")
                    loadNovel()
                }
                is com.abhinavxt.novelforge.data.epub.EpubImporter.ImportResult.Error -> _reimportErrors.tryEmit(result.message)
                else -> _reimportErrors.tryEmit("Could not re-import this file")
            }
        }
    }

    private val _uiState = MutableStateFlow<NovelDetailUiState>(NovelDetailUiState.Loading)
    val uiState: StateFlow<NovelDetailUiState> = _uiState.asStateFlow()

    /**
     * Estimated total hours to finish the novel, based on user's WPM and
     * remaining unread chapters. Null = not yet calculated or not enough data.
     * Format: "~12 hrs" or "~45 min" for shorter novels.
     */
    private val _estimatedTimeToFinish = MutableStateFlow<String?>(null)
    val estimatedTimeToFinish: StateFlow<String?> = _estimatedTimeToFinish.asStateFlow()

    private val _finishForecast = MutableStateFlow<String?>(null)
    val finishForecast: StateFlow<String?> = _finishForecast.asStateFlow()

    // Check if this is a local novel (imported EPUB)
    private val isLocalNovel: Boolean = novelId.startsWith("local_")

    // ============ AUDIO EXPORT STATE ============

    // Shared application-scoped instance -- NOT a fresh AudioExporter per
    // ViewModel. The exporter's scope intentionally outlives this VM so
    // exports continue in the background; constructing a new one here meant
    // that on returning to this screen the UI observed a fresh Idle state
    // while the real export ran on an orphaned, uncancellable instance.
    val audioExporter: AudioExporter =
        (appContext as NovelReaderApplication).audioExporter
    val exportState: StateFlow<AudioExporter.ExportState> = audioExporter.exportState
    val exportingChapters: StateFlow<Set<String>> = audioExporter.exportingChapters

    // Chapters that already have exported audio files
    private val _audioExportedChapters = MutableStateFlow<Set<String>>(emptySet())
    val audioExportedChapters: StateFlow<Set<String>> = _audioExportedChapters.asStateFlow()

    // ============ BOOKMARK STATE ============

    // All bookmarks for this novel — observed as a Flow so the UI auto-updates
    private val _bookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkEntity>> = _bookmarks.asStateFlow()

    // Bookmark count for the tab badge
    private val _bookmarkCount = MutableStateFlow(0)
    val bookmarkCount: StateFlow<Int> = _bookmarkCount.asStateFlow()

    // ============ HIGHLIGHT STATE ============

    // All highlights for this novel — for an "All Highlights" tab/screen
    private val _highlights = MutableStateFlow<List<com.abhinavxt.novelforge.data.database.HighlightEntity>>(emptyList())
    val highlights: StateFlow<List<com.abhinavxt.novelforge.data.database.HighlightEntity>> = _highlights.asStateFlow()

    // Highlight count for the tab badge
    private val _highlightCount = MutableStateFlow(0)
    val highlightCount: StateFlow<Int> = _highlightCount.asStateFlow()

    // ============ READING PROGRESS ============

    // Current chapter the user is reading (for auto-scroll)
    private val _currentReadingChapterId = MutableStateFlow<String?>(null)
    val currentReadingChapterId: StateFlow<String?> = _currentReadingChapterId.asStateFlow()

    // ============ UPDATE CHANGELOG ============

    /**
     * Number of new chapters since the user last viewed the detail screen.
     * Driven by the delta between NovelEntity.totalChapters and
     * NovelEntity.previousTotalChapters. The UpdateCheckerWorker bumps
     * totalChapters when it finds new chapters; previousTotalChapters
     * stays at the old value until markUpdateSeen() is called.
     */
    private val _newChapterCount = MutableStateFlow(0)
    val newChapterCount: StateFlow<Int> = _newChapterCount.asStateFlow()

    /** Number of the chapter the saved position is in; lower-numbered chapters count as read. 0 = no progress. */
    private val _currentChapterNumber = MutableStateFlow(0)
    val currentChapterNumber: StateFlow<Int> = _currentChapterNumber.asStateFlow()

    private val chapterSortPrefs = com.abhinavxt.novelforge.data.ChapterSortPrefs(appContext)
    private val _chaptersDescending = MutableStateFlow(chapterSortPrefs.isDescending(novelId))

    /** Whether the chapter list shows the highest number first. Display only: Continue ignores it. */
    val chaptersDescending: StateFlow<Boolean> = _chaptersDescending.asStateFlow()

    fun toggleChapterOrder() {
        val next = !_chaptersDescending.value
        _chaptersDescending.value = next
        chapterSortPrefs.setDescending(novelId, next)
    }

    private val _chapterSortMode = MutableStateFlow(chapterSortPrefs.sortMode(novelId))

    /** Source order (default) or chapter number. Display only. */
    val chapterSortMode: StateFlow<com.abhinavxt.novelforge.data.ChapterSortMode> = _chapterSortMode.asStateFlow()

    fun setChapterSortMode(mode: com.abhinavxt.novelforge.data.ChapterSortMode) {
        _chapterSortMode.value = mode
        chapterSortPrefs.setSortMode(novelId, mode)
    }

    private val _titleMode = MutableStateFlow(chapterSortPrefs.titleMode())
    val chapterTitleMode: StateFlow<com.abhinavxt.novelforge.data.ChapterTitleMode> = _titleMode.asStateFlow()

    fun setChapterTitleMode(mode: com.abhinavxt.novelforge.data.ChapterTitleMode) {
        _titleMode.value = mode
        chapterSortPrefs.setTitleMode(mode)
    }

    private val _groupByVolume = MutableStateFlow(chapterSortPrefs.groupByVolume())
    val groupByVolume: StateFlow<Boolean> = _groupByVolume.asStateFlow()

    fun setGroupByVolume(on: Boolean) {
        _groupByVolume.value = on
        chapterSortPrefs.setGroupByVolume(on)
    }

    private val _filters = MutableStateFlow(chapterSortPrefs.filters(novelId))

    /** This series' chapter filters (Unread, Downloaded, Bookmarked), remembered per series. */
    val filters: StateFlow<com.abhinavxt.novelforge.data.ChapterFilters> = _filters.asStateFlow()

    fun setFilters(value: com.abhinavxt.novelforge.data.ChapterFilters) {
        _filters.value = value
        chapterSortPrefs.setFilters(novelId, value)
    }

    /** Chapters with a whole-chapter bookmark. */
    val chapterBookmarkIds: StateFlow<Set<String>> = repository.chapterBookmarkIds(novelId)
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Chapters with any bookmark (chapter, paragraph or page). */
    val bookmarkedChapterIds: StateFlow<Set<String>> = repository.bookmarkedChapterIds(novelId)
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptySet())

    // ============ MULTI-SELECT ============

    private val _selection = MutableStateFlow<Set<String>>(emptySet())

    /** Ids of the selected chapters; non-empty means selection mode. Survives recomposition, cleared on back. */
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()
    private var selectionAnchor: String? = null

    /** Long-press: enters selection mode with [id], or in selection mode selects the range from the anchor to [id]. */
    fun longPressChapter(id: String, displayed: List<String>) {
        val anchor = selectionAnchor
        if (_selection.value.isEmpty() || anchor == null) {
            selectionAnchor = id
            _selection.value = setOf(id)
        } else {
            _selection.value = _selection.value + rangeSelect(displayed, anchor, id)
        }
    }

    /** Tap in selection mode. Deselecting the last one ends selection mode. */
    fun toggleChapterSelected(id: String) {
        val next = if (id in _selection.value) _selection.value - id else _selection.value + id
        if (next.isEmpty()) selectionAnchor = null else if (id !in _selection.value) selectionAnchor = id
        _selection.value = next
    }

    fun selectAllChapters(displayed: List<String>) {
        _selection.value = displayed.toSet()
        if (selectionAnchor == null) selectionAnchor = displayed.firstOrNull()
    }

    fun invertChapterSelection(displayed: List<String>) {
        _selection.value = invertSelection(displayed, _selection.value)
        if (_selection.value.isEmpty()) selectionAnchor = null
    }

    fun fillChapterRange(displayed: List<String>) {
        _selection.value = fillRange(displayed, _selection.value)
    }

    fun clearChapterSelection() {
        selectionAnchor = null
        _selection.value = emptySet()
    }

    /** Drops selected ids that are no longer in the chapter list (after a refresh). */
    fun pruneSelection(existingIds: Set<String>) {
        val kept = _selection.value.filter { it in existingIds }.toSet()
        if (kept.size != _selection.value.size) {
            _selection.value = kept
            if (kept.isEmpty() || selectionAnchor !in kept) selectionAnchor = kept.firstOrNull()
        }
    }

    /** Bulk bookmark toggle: all selected bookmarked -> remove them, else add the missing ones. */
    fun toggleChapterBookmarks(chapters: List<Chapter>) {
        val (toAdd, toRemove) = com.abhinavxt.novelforge.data.bookmarkTargets(chapters, chapterBookmarkIds.value)
        viewModelScope.launch {
            try {
                if (toAdd.isNotEmpty()) repository.setChapterBookmarks(novelId, toAdd, true)
                if (toRemove.isNotEmpty()) repository.setChapterBookmarks(novelId, toRemove, false)
            } catch (e: Exception) {
                Logger.e("Failed to bookmark chapters", e)
            }
        }
    }

    /** Hides the downloads of [chapters] (remote comics only); the existing Undo covers them. */
    fun deleteChapterDownloads(chapters: List<Chapter>) {
        chapters.filter { it.isDownloaded }.forEach { deleteChapterDownload(it) }
    }

    private val _groupPrefs = MutableStateFlow(chapterSortPrefs.groupPrefs(novelId))

    /** This series' scanlator group choices (hidden groups, preferred groups, hide duplicates). Display only. */
    val groupPrefs: StateFlow<com.abhinavxt.novelforge.data.GroupPrefs> = _groupPrefs.asStateFlow()

    fun setGroupPrefs(value: com.abhinavxt.novelforge.data.GroupPrefs) {
        _groupPrefs.value = value
        chapterSortPrefs.setGroupPrefs(novelId, value)
    }

    /** Saved page within [currentChapterNumber] (0-based) for a comic; 0 for a book. */
    private val _currentPageIndex = MutableStateFlow(0)
    val currentPageIndex: StateFlow<Int> = _currentPageIndex.asStateFlow()

    /** True once the book has saved reading progress; the Read button then says Continue. */
    private val _hasProgress = MutableStateFlow(false)
    val hasProgress: StateFlow<Boolean> = _hasProgress.asStateFlow()

    init {
        loadNovel()
        loadBookmarks()
        loadHighlights()
        loadReadingProgress()
        loadNewChapterCount()
        observeVoiceChanges()
        observeDownloadedChapters()
    }

    /**
     * Re-reads the saved chapter list after a merge change (order, pin, split, refresh) without going to the
     * network, so the rows follow what the merge just stored.
     */
    fun reloadSavedChapters() {
        viewModelScope.launch {
            try {
                val saved = repository.getSavedNovelWithChapters(novelId)?.takeIf { it.chapters.isNotEmpty() } ?: return@launch
                clearChapterSelection()
                showOnlineNovel(saved, repository.isInLibrary(novelId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("NovelDetailVM", "Reloading the merged list failed: ${e.message}")
            }
        }
    }

    fun retryLoad() = loadNovel()

    private fun loadNovel() {
        viewModelScope.launch {
            _uiState.value = NovelDetailUiState.Loading

            try {
                if (isLocalNovel) {
                    loadLocalNovel()
                } else {
                    loadOnlineNovel()
                }
            } catch (e: Exception) {
                _uiState.value = NovelDetailUiState.Error(if (isBrowserCheckError(e, novelUrl)) BROWSER_CHECK_MESSAGE else e.message ?: "Unknown error")
            }
        }
    }

    private suspend fun loadLocalNovel() {
        val novel = repository.getNovelById(novelId)

        if (novel != null) {
            val chapters = repository.getChapters(novelId).first()
            val chaptersWithStatus = chapters.map { chapter ->
                chapter.copy(isDownloaded = true)
            }

            val novelWithChapters = novel.copy(chapters = chaptersWithStatus)

            _uiState.value = NovelDetailUiState.Success(
                novel = novelWithChapters,
                isInLibrary = true,
                isLocalNovel = true
            )
            calculateEstimatedTime(novelWithChapters)
            refreshAudioExportStatus()
        } else {
            _uiState.value = NovelDetailUiState.Error("Local novel not found")
        }
    }

    private suspend fun loadOnlineNovel() {
        val isInLibrary = repository.isInLibrary(novelId)
        // A merged entry's list is the merged list, never one source's: show what is stored, then refresh every
        // source through the merge and show the result.
        if (isInLibrary && repository.isMergedEntry(novelId)) {
            val saved = repository.getSavedNovelWithChapters(novelId)?.takeIf { it.chapters.isNotEmpty() }
            if (saved != null) showOnlineNovel(saved, isInLibrary)
            try {
                repository.refreshMergedEntry(novelId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("NovelDetailVM", "Refreshing merged entry failed: ${e.message}")
            }
            val fresh = repository.getSavedNovelWithChapters(novelId)?.takeIf { it.chapters.isNotEmpty() }
            if (fresh != null) showOnlineNovel(fresh, isInLibrary)
            else if (saved == null) _uiState.value = NovelDetailUiState.Error("Failed to load novel")
            return
        }
        // Offline or with the source down, a library book still opens from
        // its saved chapter list, so its downloaded chapters stay readable.
        var blocked = false
        val fetched = try {
            repository.fetchNovelDetails(novelId, novelUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("NovelDetailVM", "Fetching novel details failed: ${e.message}")
            blocked = isBrowserCheckError(e, novelUrl)
            null
        }.let { n ->
            // A plugin may parse the challenge page itself into a "novel".
            if (n != null && n.title.trim().startsWith("Just a moment", ignoreCase = true)) { blocked = true; null } else n
        }
        val novel = fetched
            ?: if (isInLibrary) repository.getSavedNovelWithChapters(novelId)?.takeIf { it.chapters.isNotEmpty() } else null

        if (novel != null) {
            showOnlineNovel(novel, isInLibrary)
        } else {
            _uiState.value = NovelDetailUiState.Error(if (blocked) BROWSER_CHECK_MESSAGE else "Failed to load novel")
        }
    }

    private suspend fun showOnlineNovel(novel: Novel, isInLibrary: Boolean) {
        // One query for all downloaded ids instead of one query per
        // chapter — the old loop was N single-row DB hits for an
        // N-chapter novel (2,000+ for long webnovels).
        val downloadedIds = repository.getDownloadedChapterIds(novelId)
        // The site sends its own titles; translated chapters show theirs.
        val translatedTitles = repository.getTranslatedTitles(novelId)
        val chaptersWithStatus = novel.chapters.map { chapter ->
            chapter.copy(
                isDownloaded = chapter.id in downloadedIds,
                title = translatedTitles[chapter.id] ?: chapter.title
            )
        }

        val novelWithDownloadStatus = novel.copy(chapters = chaptersWithStatus)

        _uiState.value = NovelDetailUiState.Success(
            novel = novelWithDownloadStatus,
            isInLibrary = isInLibrary,
            isLocalNovel = false
        )
        calculateEstimatedTime(novelWithDownloadStatus)
        refreshAudioExportStatus()
    }

    /**
     * Makes the novel and its chapter rows exist, which saving downloaded text needs:
     * the text is written with an UPDATE that silently does nothing without a row.
     * Downloading a book therefore also adds it to the library.
     */
    suspend fun prepareForDownload() {
        val state = _uiState.value as? NovelDetailUiState.Success ?: return
        if (state.isLocalNovel) return
        if (repository.prepareForDownload(state.novel)) {
            _uiState.update { if (it is NovelDetailUiState.Success) it.copy(isInLibrary = true) else it }
            autoTranslateIfRaw()
        }
    }

    /**
     * The page reader needs the book's rows (its chapter list and pages are read from them), so a
     * source comic opened from Browse is added to the library first, as a download would do.
     */
    suspend fun prepareForRead() {
        val state = _uiState.value as? NovelDetailUiState.Success ?: return
        if (state.novel.contentType == com.abhinavxt.novelforge.data.database.ContentType.MANGA) prepareForDownload()
    }

    /** Queues [chapters] to download in the background; they keep downloading if the screen is left. */
    fun enqueueDownload(chapters: List<Chapter>) {
        if (!AppConfig.ONLINE_SOURCES_ENABLED) return
        // A download asked for while its delete waits out the Undo window wins.
        chapters.forEach { pendingDeletes.restore(it.id) }
        val state = _uiState.value as? NovelDetailUiState.Success ?: return
        if (state.isLocalNovel) return
        val title = state.novel.title
        // Leaving the screen right after the tap must not stop the pair half way.
        viewModelScope.launch {
            withContext(kotlinx.coroutines.NonCancellable) {
                prepareForDownload()
                downloadManager.enqueue(novelId, title, chapters, explicit = true)
            }
        }
    }

    /** Download a single chapter */
    fun downloadChapter(chapter: Chapter) {
        pendingDeletes.restore(chapter.id)
        if (chapter.isDownloaded) return
        enqueueDownload(listOf(chapter))
    }

    // Deletes wait for an Undo. Their own scope, not viewModelScope: leaving the screen must not cancel them.
    private val deleteScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val pendingDeletes = PendingDownloadDeletes(scope = deleteScope) { chapterId ->
        com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader(appContext).delete(novelId, chapterId)
    }

    /** Chapters whose download the list should show as gone while the Undo is on offer. */
    val pendingDownloadDeletes: StateFlow<Set<String>> = pendingDeletes.pending

    /** Deletes the Undo still covers; 0 once they have started. */
    val undoableDownloadDeletes: StateFlow<Int> = pendingDeletes.undoable

    /** Hides one downloaded remote comic chapter's download; the delete happens after the Undo window. */
    fun deleteChapterDownload(chapter: Chapter) {
        if (!com.abhinavxt.novelforge.data.manga.isRemoteComic(novelId, (_uiState.value as? NovelDetailUiState.Success)?.novel?.contentType)) return
        pendingDeletes.request(chapter.id)
    }

    /** The reader is opening [chapterId]: a download of it waiting to be deleted is kept. */
    fun chapterOpened(chapterId: String) = pendingDeletes.restore(chapterId)

    private val chapterDao by lazy { com.abhinavxt.novelforge.data.database.AppDatabase.getDatabase(appContext).chapterDao() }

    /** How many chapters of this comic can be exported as CBZ (downloaded or imported, files on disk, not reader cache). */
    suspend fun cbzEligibleCount(): Int {
        val state = _uiState.value as? NovelDetailUiState.Success ?: return 0
        if (state.novel.contentType != "MANGA") return 0
        return withContext(Dispatchers.IO) {
            val dir = com.abhinavxt.novelforge.data.manga.MangaPaths.dirFor(appContext.filesDir, novelId)
            state.novel.chapters.count { ch ->
                val pages = repository.getMangaChapterPages(ch.id)
                val temporary = chapterDao.getChapterById(ch.id)?.readerCacheAt != null
                val firstExists = pages.firstOrNull()?.let { java.io.File(dir, it.fileName).isFile } == true
                com.abhinavxt.novelforge.data.manga.eligibleForCbz(
                    state.isLocalNovel, ch.isDownloaded, temporary, pages.isNotEmpty(), firstExists
                )
            }
        }
    }

    /** Queues the CBZ export; the caller has already persisted the folder permission. */
    fun exportCbz(treeUri: android.net.Uri, from: Int = Int.MIN_VALUE, to: Int = Int.MAX_VALUE) {
        com.abhinavxt.novelforge.worker.CbzExportWorker.enqueue(appContext, novelId, treeUri, from, to)
    }

    /** Read chapters that hold a download or reader cache and may be cleared; empty for imported books. */
    suspend fun deletableReadChapterIds(): List<String> {
        val state = _uiState.value as? NovelDetailUiState.Success ?: return emptyList()
        if (state.isLocalNovel) return emptyList()
        return withContext(Dispatchers.IO) {
            val cleanup = com.abhinavxt.novelforge.data.ReadChapterCleanup(
                com.abhinavxt.novelforge.data.database.AppDatabase.getDatabase(appContext)
            )
            readChaptersToDelete(
                novelId, state.novel.chapters, chapterDao.getCachedChapterIds(novelId).toSet(),
                _currentChapterNumber.value, _hasProgress.value
            ).filterNot { cleanup.isProtected(it) } // chapters with a translation, highlight or bookmark stay
        }
    }

    /** Clears the downloads and reader cache of [chapterIds] (from [deletableReadChapterIds]); runs on past the screen. */
    fun deleteReadChapters(chapterIds: List<String>) {
        val state = _uiState.value as? NovelDetailUiState.Success ?: return
        if (state.isLocalNovel || chapterIds.isEmpty()) return
        val comic = com.abhinavxt.novelforge.data.manga.isRemoteComic(novelId, state.novel.contentType)
        val downloaded = state.novel.chapters.filter { it.isDownloaded }.map { it.id }.toSet()
        deleteScope.launch {
            try {
                if (comic) {
                    val downloader = com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader(appContext)
                    val (explicit, cached) = chapterIds.partition { it in downloaded }
                    explicit.forEach { downloader.delete(novelId, it) }
                    if (cached.isNotEmpty()) downloader.deleteTransient(novelId, cached)
                } else {
                    chapterIds.forEach { chapterDao.deleteDownload(it) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Failed to delete read chapters", e)
            }
        }
    }

    /** Brings back one download still waiting out its Undo window. */
    fun undoDeleteChapterDownload(chapterId: String) = pendingDeletes.restore(chapterId)

    /** Brings back every download still waiting out its Undo window. */
    fun undoDeleteChapterDownloads() {
        pendingDeletes.undoAll()
    }

    /** The next [count] undownloaded chapters after the reading position, or every one when [count] is null. */
    fun downloadNextUnread(count: Int?) {
        val state = _uiState.value as? NovelDetailUiState.Success ?: return
        enqueueDownload(nextUnreadToDownload(state.novel.chapters, _currentReadingChapterId.value, count))
    }

    /**
     * Keeps each chapter's downloaded flag equal to the database. The list is re-synced whenever either the ids
     * or the screen state change: other writers copy the state they read earlier, and one that lands after a
     * download or delete would otherwise bring a stale flag back until the next database change.
     */
    private fun observeDownloadedChapters() {
        if (isLocalNovel) return
        viewModelScope.launch {
            combine(downloadManager.downloadedChapterIds(novelId), _uiState) { ids, _ -> ids }.collect { ids ->
                _uiState.update { state ->
                    if (state !is NovelDetailUiState.Success) return@update state
                    val synced = withDownloadedFlags(state.novel.chapters, ids) ?: return@update state
                    state.copy(novel = state.novel.copy(chapters = synced))
                }
            }
        }
    }

    /** Picks up chapter titles that translating or restoring just changed. */
    fun refreshChapterTitles() {
        viewModelScope.launch {
            val stored = repository.getStoredChapterTitles(novelId)
            if (stored.isEmpty()) return@launch
            _uiState.update { state ->
                if (state !is NovelDetailUiState.Success) return@update state
                val chapters = state.novel.chapters.map { c -> stored[c.id]?.let { c.copy(title = it) } ?: c }
                state.copy(novel = state.novel.copy(chapters = chapters))
            }
        }
    }

    fun toggleLibrary() {
        val currentState = _uiState.value
        if (currentState !is NovelDetailUiState.Success) return
        if (currentState.isLocalNovel) return

        viewModelScope.launch {
            if (currentState.isInLibrary) {
                // Same path as the Library screen: rows, covers and remote comic page files.
                com.abhinavxt.novelforge.data.LibraryRemover(repository, appContext).remove(novelId)
            } else {
                if (repository.addToLibrary(currentState.novel)) autoTranslateIfRaw()
            }

            _uiState.update { if (it is NovelDetailUiState.Success) it.copy(isInLibrary = !currentState.isInLibrary) else it }
        }
    }

    fun getFirstChapter(): Chapter? {
        val currentState = _uiState.value
        if (currentState is NovelDetailUiState.Success) {
            return currentState.novel.chapters.firstOrNull()
        }
        return null
    }

    // ============ READING PROGRESS ============

    /**
     * Load reading progress so the chapter list can auto-scroll to where the user left off.
     */
    fun loadReadingProgress() {
        viewModelScope.launch {
            try {
                val progress = repository.getReadingProgress(novelId)
                if (progress != null) {
                    _currentReadingChapterId.value = progress.currentChapterId
                    _currentChapterNumber.value = progress.currentChapterNumber
                    _currentPageIndex.value = progress.paragraphIndex
                    _hasProgress.value = true
                    Logger.d("NovelDetailVM", "Reading progress: chapter=${progress.currentChapterId}")
                }
            } catch (e: Exception) {
                Logger.w("NovelDetailVM", "Failed to load reading progress: ${e.message}")
            }
        }
    }

    // ============ UPDATE CHANGELOG METHODS ============

    /**
     * Check how many new chapters have appeared since the user last
     * viewed this novel's detail screen. Uses the delta between
     * totalChapters and previousTotalChapters in NovelEntity.
     */
    private fun loadNewChapterCount() {
        // Local imports never gain chapters; books imported before this fix carry a stale 0 baseline.
        if (isLocalNovel) return
        viewModelScope.launch {
            try {
                _newChapterCount.value = repository.getNewChapterCount(novelId)
            } catch (e: Exception) {
                Logger.w("NovelDetailVM", "Failed to load new chapter count: ${e.message}")
            }
        }
    }

    /**
     * Mark the novel's update as "seen" — resets the badge by setting
     * previousTotalChapters = totalChapters in the database.
     * Called automatically after the user has viewed the detail screen
     * for a few seconds, or manually when they tap the badge.
     */
    fun markUpdateSeen() {
        viewModelScope.launch {
            try {
                repository.markUpdateSeen(novelId)
                _newChapterCount.value = 0
            } catch (e: Exception) {
                Logger.w("NovelDetailVM", "Failed to mark update seen: ${e.message}")
            }
        }
    }

    // ============ BOOKMARK METHODS ============

    /**
     * Observe bookmarks for this novel as a Flow.
     * This means the bookmark tab updates automatically when bookmarks
     * are added or removed (even from the reader screen).
     */
    private fun loadBookmarks() {
        viewModelScope.launch {
            repository.getBookmarksForNovel(novelId).collect { bookmarkList ->
                _bookmarks.value = bookmarkList
                _bookmarkCount.value = bookmarkList.size
            }
        }
    }

    /**
     * Re-check export status whenever the TTS voice changes,
     * since exports are voice-specific.
     * drop(1) skips the initial emission — loadNovel() already handles the first check.
     */
    private fun observeVoiceChanges() {
        viewModelScope.launch {
            ttsManager.currentVoice
                .drop(1)  // skip initial value; loadNovel handles it
                .collect {
                    refreshAudioExportStatus()
                }
        }
    }

    /**
     * Observe highlights for this novel as a Flow.
     * Powers the "All Highlights" screen accessible from the detail screen.
     */
    private fun loadHighlights() {
        viewModelScope.launch {
            repository.getHighlightsForNovel(novelId).collect { highlightList ->
                _highlights.value = highlightList
                _highlightCount.value = highlightList.size
            }
        }
    }

    /**
     * Delete a single highlight. The Flow collection in loadHighlights()
     * will automatically update the UI.
     */
    fun deleteHighlight(highlightId: Long) {
        viewModelScope.launch {
            try {
                repository.deleteHighlight(highlightId)
                Logger.d("Highlight $highlightId deleted")
            } catch (e: Exception) {
                Logger.e("Failed to delete highlight", e)
            }
        }
    }

    /**
     * Update the note/annotation on a highlight.
     */
    fun updateHighlightNote(highlightId: Long, note: String?) {
        viewModelScope.launch {
            try {
                repository.updateHighlightNote(highlightId, note)
            } catch (e: Exception) {
                Logger.e("Failed to update highlight note", e)
            }
        }
    }

    /**
     * Delete a single bookmark. The Flow collection in loadBookmarks()
     * will automatically update the UI.
     */
    fun deleteBookmark(bookmarkId: Long) {
        viewModelScope.launch {
            try {
                repository.deleteBookmark(bookmarkId)
                Logger.d("Bookmark $bookmarkId deleted")
            } catch (e: Exception) {
                Logger.e("Failed to delete bookmark", e)
            }
        }
    }

    /**
     * Update the note on a bookmark.
     */
    fun updateBookmarkNote(bookmarkId: Long, note: String?) {
        viewModelScope.launch {
            try {
                repository.updateBookmarkNote(bookmarkId, note)
                Logger.d("Bookmark $bookmarkId note updated")
            } catch (e: Exception) {
                Logger.e("Failed to update bookmark note", e)
            }
        }
    }

    // ============ AUDIO EXPORT METHODS ============

    /**
     * Refresh which chapters have exported audio files on disk.
     */
    fun refreshAudioExportStatus() {
        val currentState = _uiState.value
        if (currentState !is NovelDetailUiState.Success) return

        viewModelScope.launch {
            val chapters = currentState.novel.chapters.map { it.id to it.title }
            val voiceName = ttsManager.currentVoice.value?.displayName

            // File I/O — run off the main thread
            val exported = withContext(Dispatchers.IO) {
                audioExporter.getExportedChapterIds(
                    novelTitle = currentState.novel.title,
                    chapters = chapters,
                    voiceName = voiceName
                )
            }
            _audioExportedChapters.value = exported
            Logger.d("NovelDetailVM", "Audio exported (voice=$voiceName): ${exported.size}/${chapters.size} chapters")
        }
    }

    /**
     * Export a chapter as a WAV audio file using the current TTS voice.
     * Fetches chapter content, then delegates to AudioExporter's own scope
     * so the export survives navigating away from this screen.
     */
    fun exportChapterAudio(chapter: Chapter) {
        val currentState = _uiState.value
        if (currentState !is NovelDetailUiState.Success) return

        viewModelScope.launch {
            try {
                val content = repository.getChapterContent(novelId, chapter.id, chapter.url)
                if (content.isNullOrBlank()) {
                    Logger.e("NovelDetailVM", "No content for chapter: ${chapter.title}")
                    return@launch
                }

                // Launch in AudioExporter's own scope — continues even if ViewModel is cleared
                audioExporter.launchExport(
                    chapterId = chapter.id,
                    novelTitle = currentState.novel.title,
                    chapterTitle = chapter.title,
                    voiceName = ttsManager.currentVoice.value?.displayName ?: "default",
                    text = content,
                    speakerId = if (ttsManager.sherpaEngine.isReady)
                        ttsManager.sherpaEngine.getCurrentSpeakerIdValue() else 0,
                    speed = 1.0f,
                    cast = ttsManager.castFor(novelId),
                    onComplete = { success ->
                        if (success) refreshAudioExportStatus()
                    }
                )
            } catch (e: Exception) {
                Logger.e("NovelDetailVM", "Audio export failed", e)
            }
        }
    }

    /**
     * Export ALL chapters as audio sequentially. Skips already-exported chapters.
     * Runs in AudioExporter's own scope so it survives screen navigation.
     */
    fun exportAllChaptersAudio() {
        val currentState = _uiState.value
        if (currentState !is NovelDetailUiState.Success) return

        viewModelScope.launch {
            val novel = currentState.novel
            val exported = _audioExportedChapters.value
            val voiceName = ttsManager.currentVoice.value?.displayName ?: "default"
            val speakerId = if (ttsManager.sherpaEngine.isReady)
                ttsManager.sherpaEngine.getCurrentSpeakerIdValue() else 0

            // Pre-fetch content for all unexported chapters
            val chaptersToExport = mutableListOf<AudioExporter.ExportChapterInfo>()
            for (chapter in novel.chapters) {
                // See note on the catch below: without this the loop runs to
                // completion after the ViewModel is cleared.
                ensureActive()
                if (chapter.id in exported) continue
                try {
                    val content = repository.getChapterContent(novelId, chapter.id, chapter.url)
                    if (!content.isNullOrBlank()) {
                        chaptersToExport.add(
                            AudioExporter.ExportChapterInfo(
                                chapterId = chapter.id,
                                chapterTitle = chapter.title,
                                content = content
                            )
                        )
                    }
                } catch (e: CancellationException) {
                    // Must rethrow. viewModelScope is cancelled the moment the
                    // user leaves this screen; swallowing it here let the loop
                    // spin through every remaining chapter and then still reach
                    // audioExporter.launchExportAll() below -- which is a plain
                    // (non-suspending) call, so it ran even though the coroutine
                    // was already cancelled. Result: a background export the
                    // user never asked for, from a screen they already left,
                    // built from whatever partial content had been collected.
                    throw e
                } catch (e: Exception) {
                    Logger.w("NovelDetailVM", "Failed to fetch content for ${chapter.title}", e)
                }
            }

            // Launch in AudioExporter's own scope
            audioExporter.launchExportAll(
                chapters = chaptersToExport,
                novelTitle = novel.title,
                voiceName = voiceName,
                speakerId = speakerId,
                cast = ttsManager.castFor(novelId),
                alreadyExported = exported,
                onEachComplete = { chapterId ->
                    _audioExportedChapters.value = _audioExportedChapters.value + chapterId
                },
                onAllDone = {
                    refreshAudioExportStatus()
                }
            )
        }
    }

    /**
     * Export a range of chapters (by chapter number) as audio.
     * Works like exportAllChaptersAudio but only for chapters in the range.
     */
    fun exportChapterRangeAudio(fromChapter: Int, toChapter: Int) {
        val currentState = _uiState.value
        if (currentState !is NovelDetailUiState.Success) return

        viewModelScope.launch {
            val novel = currentState.novel
            val exported = _audioExportedChapters.value
            val voiceName = ttsManager.currentVoice.value?.displayName ?: "default"
            val speakerId = if (ttsManager.sherpaEngine.isReady)
                ttsManager.sherpaEngine.getCurrentSpeakerIdValue() else 0

            val chaptersToExport = mutableListOf<AudioExporter.ExportChapterInfo>()
            for (chapter in novel.chapters) {
                ensureActive()
                if (chapter.number !in fromChapter..toChapter) continue
                if (chapter.id in exported) continue
                try {
                    val content = repository.getChapterContent(novelId, chapter.id, chapter.url)
                    if (!content.isNullOrBlank()) {
                        chaptersToExport.add(
                            AudioExporter.ExportChapterInfo(
                                chapterId = chapter.id,
                                chapterTitle = chapter.title,
                                content = content
                            )
                        )
                    }
                } catch (e: CancellationException) {
                    // Must rethrow. viewModelScope is cancelled the moment the
                    // user leaves this screen; swallowing it here let the loop
                    // spin through every remaining chapter and then still reach
                    // audioExporter.launchExportAll() below -- which is a plain
                    // (non-suspending) call, so it ran even though the coroutine
                    // was already cancelled. Result: a background export the
                    // user never asked for, from a screen they already left,
                    // built from whatever partial content had been collected.
                    throw e
                } catch (e: Exception) {
                    Logger.w("NovelDetailVM", "Failed to fetch content for ${chapter.title}", e)
                }
            }

            audioExporter.launchExportAll(
                chapters = chaptersToExport,
                novelTitle = novel.title,
                voiceName = voiceName,
                speakerId = speakerId,
                cast = ttsManager.castFor(novelId),
                alreadyExported = exported,
                onEachComplete = { chapterId ->
                    _audioExportedChapters.value = _audioExportedChapters.value + chapterId
                },
                onAllDone = {
                    refreshAudioExportStatus()
                }
            )
        }
    }

    /**
     * Cancel the current audio export.
     */
    fun cancelAudioExport() {
        audioExporter.cancel()
    }

    // ── Reading time estimate ───────────────────────────────────

    /** Projects a finish date from the recent reading pace. */
    private suspend fun updateFinishForecast(minutesLeft: Int) {
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zone)
        val since = today.minusDays(29).atStartOfDay(zone).toInstant().toEpochMilli()
        val events = statsTracker?.getEventsSince(since).orEmpty()
        val all = events.map { PacePoint(it.completedAt, it.readingTimeMs) }
        val book = events.filter { it.novelId == novelId }.map { PacePoint(it.completedAt, it.readingTimeMs) }
        _finishForecast.value = FinishForecast.finishDate(minutesLeft, book, all, today, zone)
            ?.let { FinishForecast.format(it, today, java.util.Locale.getDefault()) }
    }

    /**
     * Calculate estimated time to finish the novel based on:
     *  - User's WPM from ReadingStatsTracker (defaults to 250 if no data)
     *  - Current reading progress (which chapter they're on)
     *  - Average web novel chapter length (~2200 words)
     *
     * Result is formatted as "~45 min" or "~12 hrs".
     */
    private fun calculateEstimatedTime(novel: Novel) {
        viewModelScope.launch {
            try {
                val wpm = statsTracker?.getUserWPM() ?: ReadingStatsTracker.DEFAULT_WPM
                val progress = repository.getReadingProgress(novelId)
                val currentChapter = progress?.currentChapterNumber ?: 0
                val remainingChapters = (novel.chapters.size - currentChapter).coerceAtLeast(0)

                if (remainingChapters == 0) {
                    _estimatedTimeToFinish.value = null
                    _finishForecast.value = null
                    return@launch
                }

                // Downloaded chapters count their real text (about 6 characters
                // a word); the rest take the book's own average, or a typical
                // web novel chapter (~2200 words) when nothing is downloaded.
                val ahead = repository.getDownloadedLengths(novelId, afterNumber = currentChapter)
                val all = repository.getDownloadedLengths(novelId)
                val avgWordsPerChapter =
                    if (all.chapters > 0) all.chars / CHARS_PER_WORD / all.chapters else 2200L
                val notDownloaded = (remainingChapters - ahead.chapters).coerceAtLeast(0)
                val estimatedWords = ahead.chars / CHARS_PER_WORD + notDownloaded * avgWordsPerChapter
                val estimatedMinutes = (estimatedWords.toDouble() / wpm).toInt()
                updateFinishForecast(estimatedMinutes)

                _estimatedTimeToFinish.value = when {
                    estimatedMinutes < 1 -> null
                    estimatedMinutes < 60 -> "~${estimatedMinutes} min"
                    else -> {
                        val hours = estimatedMinutes / 60
                        val mins = estimatedMinutes % 60
                        if (mins > 15) "~${hours}.${(mins * 10 / 60)} hrs"
                        else "~$hours hrs"
                    }
                }
            } catch (e: Exception) {
                Logger.e("NovelDetailVM", "Failed to estimate reading time", e)
                _estimatedTimeToFinish.value = null
            }
        }
    }

    // ── M4B Audiobook generation ───────────────────────────────

    /** Observe M4B build progress from the UI */
    val m4bBuildState: StateFlow<M4BAudiobookBuilder.BuildState>
        get() = (appContext as NovelReaderApplication).m4bBuilder.state

    /**
     * Generate a chaptered M4B audiobook from exported WAV files.
     * Requires all chapters to be exported as WAV first.
     */
    fun generateM4BAudiobook() {
        val currentState = _uiState.value
        if (currentState !is NovelDetailUiState.Success) return

        val voiceName = ttsManager.currentVoice.value?.displayName
        (appContext as NovelReaderApplication).m4bBuilder.launch(
            novelTitle = currentState.novel.title,
            voiceFilter = voiceName
        )
    }

    fun cancelM4BBuild() {
        (appContext as NovelReaderApplication).m4bBuilder.cancel()
    }

    fun resetM4BState() {
        (appContext as NovelReaderApplication).m4bBuilder.reset()
    }

    /**
     * "Start reading from here" (long-press a chapter): sets the saved
     * reading position to the start of the given chapter, so Continue
     * Reading and the widget resume there. Uses the same progress-save
     * path as the reader itself.
     */
    fun startReadingFrom(chapter: Chapter) {
        pendingDeletes.restore(chapter.id)
        viewModelScope.launch {
            try {
                repository.saveReadingProgress(
                    novelId = novelId,
                    chapterId = chapter.id,
                    chapterNumber = chapter.number,
                    paragraphIndex = 0
                )
            } catch (e: Exception) {
                Logger.e("Failed to set reading position", e)
            }
        }
    }

    /** Moves the position so [chapter] and everything before it counts as read. */
    fun markReadUpTo(chapter: Chapter) {
        val state = _uiState.value as? NovelDetailUiState.Success ?: return
        pendingDeletes.restore(chapter.id)
        viewModelScope.launch {
            try {
                when (val result = markReadTarget(state.novel.chapters, chapter)) {
                    null -> Unit
                    is MarkResult.MovePointer -> moveProgressTo(result.chapter)
                    MarkResult.LastChapter -> {
                        // Everything is read: the position goes to the last chapter and the shelf says Completed.
                        repository.markAllRead(novelId)
                        state.novel.chapters.lastOrNull()?.let { refreshProgressFlows(it) }
                    }
                }
            } catch (e: Exception) {
                Logger.e("Failed to mark read", e)
            }
        }
    }

    /** Moves the position back to the start of [chapter], so it and later chapters count as unread. A Completed title goes back to Reading. */
    fun markUnreadFrom(chapter: Chapter) {
        pendingDeletes.restore(chapter.id)
        viewModelScope.launch {
            try {
                val first = (_uiState.value as? NovelDetailUiState.Success)?.novel?.chapters?.firstOrNull()
                if (first != null && first.id == chapter.id) {
                    repository.markAllUnread(novelId)
                    refreshProgressFlows(chapter)
                } else {
                    (markUnreadTarget(chapter) as? MarkResult.MovePointer)?.let { moveProgressTo(it.chapter) }
                    val status = com.abhinavxt.novelforge.data.database.AppDatabase.getDatabase(appContext)
                        .novelDao().getNovelById(novelId)?.readingStatus
                    if (status == com.abhinavxt.novelforge.data.database.ReadingStatus.COMPLETED.name) {
                        repository.setReadingStatus(novelId, com.abhinavxt.novelforge.data.database.ReadingStatus.READING)
                    }
                }
            } catch (e: Exception) {
                Logger.e("Failed to mark unread", e)
            }
        }
    }

    private suspend fun moveProgressTo(chapter: Chapter) {
        repository.movePointerOnly(novelId, chapter.id, chapter.number)
        refreshProgressFlows(chapter)
    }

    // The Continue label and the dimmed read rows come from these flows, so refresh them now.
    private fun refreshProgressFlows(chapter: Chapter) {
        _currentReadingChapterId.value = chapter.id
        _currentChapterNumber.value = chapter.number
        _currentPageIndex.value = 0
        _hasProgress.value = true
    }

    companion object {
        fun provideFactory(
            novelId: String,
            novelUrl: String,
            repository: NovelRepository,
            ttsManager: TTSManager,
            context: Context,
            statsTracker: ReadingStatsTracker? = null
        ): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return NovelDetailViewModel(novelId, novelUrl, repository, ttsManager, context, statsTracker) as T
                }
            }
        }
    }
}

/** Average characters per word, spaces included, for estimating words from text length. */
private const val CHARS_PER_WORD = 6L

/**
 * The chapters a "Download next N" press should queue: the chapter being read and those after it
 * (from the first chapter when there is no position) that aren't downloaded, in order.
 * A null [count] means all of them.
 */
internal fun nextUnreadToDownload(chapters: List<Chapter>, currentChapterId: String?, count: Int?): List<Chapter> {
    val after = chapters.firstOrNull { it.id == currentChapterId }?.number
    val unread = chapters
        .filter { !it.isDownloaded && (after == null || it.number >= after) }
        .sortedBy { it.number }
    return if (count == null) unread else unread.take(count)
}
