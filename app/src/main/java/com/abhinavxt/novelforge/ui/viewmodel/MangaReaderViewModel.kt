package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.manga.MangaPageRef
import com.abhinavxt.novelforge.data.manga.MangaPreferences
import com.abhinavxt.novelforge.data.manga.MangaReaderMode
import com.abhinavxt.novelforge.data.manga.buildPageRefs
import com.abhinavxt.novelforge.data.manga.buildSpreads
import com.abhinavxt.novelforge.data.manga.positionForMode
import com.abhinavxt.novelforge.data.manga.isOpeningPosition
import com.abhinavxt.novelforge.data.manga.resolveStart
import com.abhinavxt.novelforge.data.manga.pickSpreadMode
import com.abhinavxt.novelforge.data.manga.spreadRtlFor
import com.abhinavxt.novelforge.data.model.ReaderSettings
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface MangaReaderUiState {
    data object Loading : MangaReaderUiState
    data class Error(val message: String) : MangaReaderUiState
    data class Ready(
        val title: String,
        val mode: MangaReaderMode,
        val pages: List<MangaPageRef>,
        val chapterTitles: Map<Int, String>,
        val startIndex: Int,
        val startOffset: Float,
        val spreadRtl: Boolean = false,
        val coverAlone: Boolean = true,
        val spreadShift: Boolean = false
    ) : MangaReaderUiState
}

/** A reading position: flat page index plus the scrolled-past fraction of that page (webtoon). */
data class MangaPosition(val index: Int, val offset: Float)

@OptIn(FlowPreview::class)
class MangaReaderViewModel(
    private val novelId: String,
    private val chapterId: String,
    private val targetPage: Int,
    private val repository: NovelRepository,
    private val statsTracker: ReadingStatsTracker?,
    private val preferences: MangaPreferences
) : ViewModel() {

    private val _state = MutableStateFlow<MangaReaderUiState>(MangaReaderUiState.Loading)
    val state: StateFlow<MangaReaderUiState> = _state

    /** Reader settings shared with the text reader: tap zones, volume keys, keep-screen-on. */
    val settings: StateFlow<ReaderSettings> = repository.getReaderSettingsFlow()
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReaderSettings())

    private val position = MutableStateFlow<MangaPosition?>(null)
    private var lastSaved: MangaPosition? = null
    private var sessionChapterId: String? = null
    private var finishedMarked = false
    private var openingPosition: Pair<Int, Float>? = null
    private var moved = false
    private var current: MangaPosition? = null

    /** Survives viewModelScope cancellation so the last position is written on the way out. */
    private val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        viewModelScope.launch { load() }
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
            val chapters = repository.getChapters(novelId).first()
            val numbers = chapters.associate { it.id to it.number }
            val refs = buildPageRefs(repository.getMangaPages(novelId), numbers)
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
                startOffset = start.offset
            )
            // Do not save the opening position: only real movement may overwrite saved progress.
            openingPosition = start.index to start.offset
            onPosition(start.index, start.offset)
        } catch (e: Exception) {
            Logger.e("MangaReaderViewModel", "load failed", e)
            _state.value = MangaReaderUiState.Error("Could not open this book.")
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
        if (sessionChapterId != page.chapterId) {
            sessionChapterId = page.chapterId
            // A manga session counts time only: there are no words to credit.
            viewModelScope.launch { statsTracker?.startSession(novelId, page.chapterId, "") }
        }
        if (!finishedMarked && atEnd && index == ready.pages.lastIndex) {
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

    private suspend fun save(p: MangaPosition) {
        val page = (_state.value as? MangaReaderUiState.Ready)?.pages?.getOrNull(p.index) ?: return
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
        flush()
        statsTracker?.endSessionDetached()
        super.onCleared()
    }

    companion object {
        private const val SAVE_DEBOUNCE_MS = 700L
        private const val SAVE_INTERVAL_MS = 2000L

        fun provideFactory(
            novelId: String,
            chapterId: String,
            targetPage: Int,
            repository: NovelRepository,
            statsTracker: ReadingStatsTracker?,
            preferences: MangaPreferences
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                MangaReaderViewModel(novelId, chapterId, targetPage, repository, statsTracker, preferences) as T
        }
    }
}
