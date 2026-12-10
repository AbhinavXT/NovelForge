package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.HiddenLibrary
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.filterHidden
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.database.LikedBookEntity
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudiobookEntity
import com.abhinavxt.novelforge.data.recs.RecPrefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

data class ContinueReadingData(
    val novel: Novel,
    val currentChapter: Int,
    val totalChapters: Int,
    val chapterId: String,
    val chapterUrl: String,
    val novelUrl: String = "",
    val chapterTitle: String = "",
    val lastReadAt: Long = 0L,
    /** Set for an audiobook card; the other fields then hold no chapter data. */
    val audiobookId: String? = null
)

/**
 * Reading activity data for the home screen streak card.
 */
data class ReadingActivityData(
    val currentStreak: Int = 0,
    val longestStreak: Int = 0,
    val todayMinutes: Int = 0,
    val todayWords: Int = 0,
    val todayChapters: Int = 0,
    val last7DaysActive: List<Boolean> = List(7) { false }  // index 0 = 6 days ago, index 6 = today
)

class HomeViewModel(
    private val repository: NovelRepository,
    private val statsTracker: ReadingStatsTracker? = null,
    private val appContext: Context? = null,
    recsStore: RecsStore? = null,
    recPrefs: RecPrefs? = null,
    refreshRecs: () -> Unit = {},
    recsRunning: Flow<Boolean> = flowOf(false)
) : ViewModel() {

    // Titles in hidden categories are dropped from every list here unless revealed. Until the hidden
    // ids have loaded the lists are empty, so nothing leaks for a frame.
    private val hiddenIds = repository.hiddenNovelIds()
    private val revealed = HiddenLibrary.revealed

    private val _rawLibrary = MutableStateFlow<List<Novel>>(emptyList())
    val libraryNovels: StateFlow<List<Novel>> =
        combine(_rawLibrary, hiddenIds, revealed) { novels, hidden, shown ->
            filterHidden(novels, { it.id }, hidden, shown)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // ── Recently updated: library novels with unseen new chapters ──
    // Reuses the exact badge mechanism the Library tab already has —
    // UpdateCheckerWorker writes updated novel ids to SharedPreferences;
    // we intersect that set with the library list. No new infrastructure.
    private val _updatedIds = MutableStateFlow<Set<String>>(emptySet())
    val recentlyUpdated: StateFlow<List<Novel>> =
        combine(libraryNovels, _updatedIds) { novels, ids -> novels.filter { it.id in ids } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _rawContinueList = MutableStateFlow<List<ContinueReadingData>>(emptyList())
    private val _rawAudiobooks = MutableStateFlow<List<AudiobookEntity>>(emptyList())
    val continueReadingList: StateFlow<List<ContinueReadingData>> =
        combine(_rawContinueList, _rawAudiobooks, hiddenIds, revealed) { list, audio, hidden, shown ->
            filterHidden(mergeContinue(list, audio), { it.novel.id }, hidden, shown)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val rereadTick = MutableStateFlow(0)
    private val _rawReread = MutableStateFlow<List<Novel>>(emptyList())
    /** "Read it again": finished books left alone for over 60 days. */
    val rereadList: StateFlow<List<Novel>> =
        combine(_rawReread, hiddenIds, revealed) { novels, hidden, shown ->
            filterHidden(novels, { it.id }, hidden, shown)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val continueReading: StateFlow<ContinueReadingData?> =
        continueReadingList.map { it.firstOrNull() }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Recommended section; no row at all when the store or prefs are missing. */
    private val recs: HomeRecs? =
        if (recsStore != null && recPrefs != null) {
            // Opening a book is the signal that suggestions can be based on something.
            HomeRecs(viewModelScope, recsStore, recPrefs, recsRunning, continueReadingList.map { it.isNotEmpty() }, refreshRecs)
        } else null
    val recsUi: StateFlow<RecsUi> = recs?.ui ?: MutableStateFlow(RecsUi())
    val recsDismissed: Flow<RecCard> = recs?.dismissed ?: emptyFlow()
    fun refreshRecs() = recs?.refresh()
    fun reloadRecs() { rereadTick.value++; recs?.reload() }
    fun dismissRec(card: RecCard) = recs?.dismiss(card)

    fun recShown(card: RecCard) = recs?.shown(card)

    fun recOpened(card: RecCard) = recs?.opened(card)

    // A channel, not a shared flow: the add can finish while Home is off screen, and the message waits for it.
    private val _recMessages = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.BUFFERED)
    val recMessages: Flow<String> = _recMessages.receiveAsFlow()

    /** Saves the card's book as liked without adding it to the library; counts as opened so the hold-back does not apply. */
    fun likeRec(card: RecCard) {
        recs?.hide(card.id)
        viewModelScope.launch {
            try {
                repository.likeOutside(LikedBookEntity(card.id, card.sourceId, card.title, card.author, card.coverUrl,
                    card.contentType, card.genres, System.currentTimeMillis()))
                recs?.opened(card)
                _recMessages.trySend("Liked")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                recs?.unhide(card.id)
                _recMessages.trySend("Could not like ${card.title}")
            }
        }
    }
    fun setRecsCollapsed(v: Boolean) = recs?.setCollapsed(v)
    fun undoDismissRec(card: RecCard) = recs?.undo(card)

    private val _totalChaptersRead = MutableStateFlow(0)
    val totalChaptersRead: StateFlow<Int> = _totalChaptersRead.asStateFlow()

    /** Reading activity data for the streak card */
    private val _readingActivity = MutableStateFlow(ReadingActivityData())
    val readingActivity: StateFlow<ReadingActivityData> = _readingActivity.asStateFlow()

    init {
        loadHomeData()
        loadReadingActivity()
    }

    private fun loadHomeData() {
        viewModelScope.launch {
            // Load library novels; recompute the recently-updated
            // intersection on every library change
            repository.getLibraryNovels().collect { novels ->
                _rawLibrary.value = novels
                _updatedIds.value = loadUpdatedIds()
            }
        }

        viewModelScope.launch { repository.observeStartedAudiobooks().collect { _rawAudiobooks.value = it } }

        viewModelScope.launch {
            // The tick re-evaluates the 60-day cutoff on resume; unchanged ids do not recompute.
            combine(repository.observeCompletedReads(), rereadTick) { rows, _ -> selectReread(rows, System.currentTimeMillis()) }
                .distinctUntilChanged()
                .combine(_rawLibrary) { ids, lib -> val byId = lib.associateBy { it.id }; ids.mapNotNull { byId[it] } }
                .collect { _rawReread.value = it }
        }

        viewModelScope.launch {
            // Load total chapters read
            _totalChaptersRead.value = repository.getTotalChaptersRead()
        }

        viewModelScope.launch {
            // Load all continue reading data
            loadAllContinueReading()
        }
    }

    private suspend fun loadAllContinueReading() {
        // Collect all reading progress (sorted by lastReadAt DESC from DAO)
        repository.getAllReadingProgress().collect { progressList ->
            val continueReadingDataList = mutableListOf<ContinueReadingData>()

            for (progress in progressList) {
                if (progress.lastReadAt <= 0L) continue // only marked read/unread, never opened
                val novel = repository.getNovelById(progress.novelId) ?: continue

                // Get chapters from database to find the URL and title
                val chapters = repository.getChapters(progress.novelId).first()
                val currentChapter = chapters.find { it.id == progress.currentChapterId }

                if (currentChapter != null) {
                    continueReadingDataList.add(
                        ContinueReadingData(
                            novel = novel,
                            currentChapter = progress.currentChapterNumber,
                            totalChapters = chapters.size,
                            chapterId = currentChapter.id,
                            chapterUrl = currentChapter.url,
                            novelUrl = Companion.constructNovelUrl(progress.novelId),
                            chapterTitle = currentChapter.title,
                            lastReadAt = progress.lastReadAt
                        )
                    )
                }
            }

            // Sort by last read time (most recent first)
            val sortedList = continueReadingDataList.sortedByDescending { it.lastReadAt }
            _rawContinueList.value = sortedList
        }
    }

    /**
     * Load streak, today's reading stats, and 7-day activity for the home card.
     */
    private fun loadReadingActivity() {
        val tracker = statsTracker ?: return
        viewModelScope.launch {
            try {
                val overall = tracker.getOverallStats()
                val today = tracker.getStatsForToday()
                val dailyWords = tracker.getDailyWordCounts(days = 7)

                _readingActivity.value = ReadingActivityData(
                    currentStreak = overall.currentStreak,
                    longestStreak = overall.longestStreak,
                    todayMinutes = (today.readingTimeMs / 60_000).toInt(),
                    todayWords = today.wordsRead,
                    todayChapters = today.chaptersCompleted,
                    // Each day: true if any words were read
                    last7DaysActive = dailyWords.map { it.second > 0 }
                )
            } catch (_: Exception) { }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _totalChaptersRead.value = repository.getTotalChaptersRead()
            _updatedIds.value = loadUpdatedIds()
            loadAllContinueReading()
        }
        loadReadingActivity()
    }

    /** Ids of novels the UpdateCheckerWorker flagged as having new chapters. */
    private fun loadUpdatedIds(): Set<String> {
        val ctx = appContext ?: return emptySet()
        val prefs = ctx.getSharedPreferences(
            com.abhinavxt.novelforge.worker.UpdateCheckerWorker.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        return prefs.getStringSet(
            com.abhinavxt.novelforge.worker.UpdateCheckerWorker.PREF_UPDATED_NOVEL_IDS,
            emptySet()
        ) ?: emptySet()
    }

    companion object {
        fun provideFactory(
            repository: NovelRepository,
            statsTracker: ReadingStatsTracker? = null,
            appContext: Context? = null,
            refreshRecs: () -> Unit = {},
            recsRunning: Flow<Boolean> = flowOf(false)
        ): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return HomeViewModel(
                        repository, statsTracker, appContext,
                        appContext?.let { DaoRecsStore(AppDatabase.getDatabase(it).recommendationDao()) },
                        appContext?.let { RecPrefs(it) },
                        refreshRecs, recsRunning
                    ) as T
                }
            }
        }

        private fun constructNovelUrl(novelId: String): String {
            return com.abhinavxt.novelforge.data.source.SourceManager.constructNovelUrl(novelId)
        }
    }
}