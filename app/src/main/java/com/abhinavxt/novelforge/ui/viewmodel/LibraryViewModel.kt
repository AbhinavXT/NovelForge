package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.ReadingStatus
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import com.abhinavxt.novelforge.data.LibraryRemover
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.CategoryEntity
import com.abhinavxt.novelforge.data.database.ReadingProgressEntity
import com.abhinavxt.novelforge.data.epub.BookFileAccess
import com.abhinavxt.novelforge.data.epub.EpubImporter
import com.abhinavxt.novelforge.data.epub.LocalBookArchive
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.ui.components.ArchiveProblem
import com.abhinavxt.novelforge.ui.components.describe
import com.abhinavxt.novelforge.ui.components.toProblem
import com.abhinavxt.novelforge.data.epub.LibraryFolder
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.LibraryGroup
import com.abhinavxt.novelforge.data.LibraryGroupBy
import com.abhinavxt.novelforge.data.groupsFor
import com.abhinavxt.novelforge.data.HiddenLibrary
import com.abhinavxt.novelforge.data.filterHidden
import com.abhinavxt.novelforge.worker.UpdateCheckerWorker
import com.abhinavxt.novelforge.data.source.SourceManager
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * How far a reader is through one book, for the Library's cover bar.
 * Uses the same numbers as Home's Continue Reading (current chapter number
 * over the stored chapter count) so the two screens agree.
 */
data class BookProgress(
    val currentChapter: Int,
    val totalChapters: Int,
    val finished: Boolean
) {
    /** 0..1; a finished book reads as full. */
    val fraction: Float
        get() = if (finished) 1f
        else if (totalChapters > 0) (currentChapter.toFloat() / totalChapters).coerceIn(0f, 1f)
        else 0f
}

/**
 * Null when there is nothing to show: a book never opened (no progress, or
 * chapter 0) or one with no chapters yet. A book marked Completed counts as
 * finished even if its progress is missing, since the reader said so.
 */
fun bookProgress(currentChapter: Int?, totalChapters: Int, status: ReadingStatus?): BookProgress? {
    val current = currentChapter ?: 0
    val atEnd = totalChapters > 0 && current >= totalChapters
    if (status == ReadingStatus.COMPLETED || atEnd) {
        return BookProgress(current, totalChapters, finished = true)
    }
    if (current <= 0 || totalChapters <= 0) return null
    return BookProgress(current, totalChapters, finished = false)
}

sealed interface ImportState {
    object Idle : ImportState
    object Importing : ImportState
    data class Success(val title: String, val chapterCount: Int) : ImportState
    data class Error(val message: String) : ImportState

    /**
     * Walking the library folder, before the file count is known. Distinct
     * from [ImportingBatch] because enumeration has no denominator to show
     * progress against, and on a deep folder it is the slow part.
     */
    object Scanning : ImportState

    /** Progress while a multi-file selection is being imported one at a time. */
    data class ImportingBatch(val completed: Int, val total: Int) : ImportState

    /**
     * A single file was skipped because the library already holds a book
     * with the same bytes. Its own state rather than an [Error] so the UI
     * can say what happened plainly instead of dressing a correct outcome
     * up as a failure.
     */
    data class AlreadyInLibrary(val existingTitle: String) : ImportState

    /**
     * Summary of a multi-file import. [firstError] carries the message from
     * the first failure so a batch that goes wrong for one reason still
     * explains itself, rather than reporting a bare count.
     *
     * [duplicates] is counted apart from [failed] because a skipped
     * duplicate is the import working, not the import breaking.
     */
    data class BatchDone(
        val imported: Int,
        val failed: Int,
        val firstError: String?,
        val duplicates: Int = 0
    ) : ImportState
}

/** Something an archive action needs to tell the user, shown once. */
sealed interface ArchiveEvent {
    data class Message(val text: String) : ArchiveEvent

    /** A restore needs the user to locate the file or accept a changed one. */
    data class NeedsFile(val novel: Novel, val problem: ArchiveProblem) : ArchiveEvent
}

enum class LibraryFilter(val displayName: String, val status: ReadingStatus? = null) {
    ALL("All"),
    UNREAD("Unread"),
    DOWNLOADED("Downloaded"),
    READING("Reading", ReadingStatus.READING),
    PLAN_TO_READ("Plan to read", ReadingStatus.PLAN_TO_READ),
    ON_HOLD("On hold", ReadingStatus.ON_HOLD),
    COMPLETED("Completed", ReadingStatus.COMPLETED),
    DROPPED("Dropped", ReadingStatus.DROPPED),
    LIKED("Liked")
}

/** Books, comics, or both. Composes with the status filter, search and category. */
enum class LibraryTypeFilter(val displayName: String) {
    ALL("All"),
    BOOKS("Books"),
    COMICS("Comics")
}

val Novel.isComic: Boolean get() = contentType == "MANGA"

/** Pure so the combination with the other filters can be tested. */
fun List<Novel>.filterByType(filter: LibraryTypeFilter): List<Novel> = when (filter) {
    LibraryTypeFilter.ALL -> this
    LibraryTypeFilter.BOOKS -> filter { !it.isComic }
    LibraryTypeFilter.COMICS -> filter { it.isComic }
}

/** Books carrying the tag whose [com.abhinavxt.novelforge.data.Tags.key] is [tagKey]; null keeps all. */
fun List<Novel>.filterByTag(tagKey: String?): List<Novel> =
    if (tagKey == null) this else filter { com.abhinavxt.novelforge.data.Tags.has(it.genres, tagKey) }

enum class LibrarySort(val displayName: String) {
    LAST_READ("Last Read"),
    RECENTLY_ADDED("Recently Added"),
    TITLE("Title"),
    CHAPTER_COUNT("Chapters"),
    UNREAD_COUNT("Unread count"),
    LATEST_CHAPTER("Latest chapter"),
    RATING("Rating")
}

/** What the Library shows and sorts by for one book; absent for a book with no chapters. */
data class BookCounts(
    val unread: Int = 0,
    val downloaded: Int = 0,
    val addedAt: Long = 0L,
    val updatedAt: Long = 0L
)

/** A book marked Completed has nothing left to read, whatever its position says. */
fun unreadFor(counts: BookCounts?, status: ReadingStatus?): Int =
    if (status == ReadingStatus.COMPLETED) 0 else counts?.unread ?: 0

/** Pure so the filter and sort rules can be tested without a ViewModel. */
fun List<Novel>.filterByCounts(
    filter: LibraryFilter,
    counts: Map<String, BookCounts>,
    statuses: Map<String, ReadingStatus>,
    liked: Set<String> = emptySet()
): List<Novel> = when (filter) {
    LibraryFilter.LIKED -> filter { it.id in liked }
    LibraryFilter.UNREAD -> filter { unreadFor(counts[it.id], statuses[it.id]) > 0 }
    LibraryFilter.DOWNLOADED -> filter { (counts[it.id]?.downloaded ?: 0) > 0 }
    else -> this
}

/** Sorts that depend on the grouped counts; the others stay in the ViewModel. Stable, so ties keep list order. */
fun List<Novel>.sortedByCounts(
    sort: LibrarySort,
    counts: Map<String, BookCounts>,
    statuses: Map<String, ReadingStatus>,
    ratings: Map<String, Int> = emptyMap()
): List<Novel> = when (sort) {
    LibrarySort.RATING -> sortedByDescending { ratings[it.id] ?: 0 } // unrated (0) last
    LibrarySort.UNREAD_COUNT -> sortedByDescending { unreadFor(counts[it.id], statuses[it.id]) }
    LibrarySort.LATEST_CHAPTER -> sortedByDescending { counts[it.id]?.updatedAt ?: 0L }
    LibrarySort.RECENTLY_ADDED -> sortedByDescending { counts[it.id]?.addedAt ?: 0L }
    else -> this
}

/** The Manage categories empty text applies only when no category exists at all. */
fun showNoCategoriesText(categories: List<CategoryEntity>): Boolean = categories.isEmpty()

/** Categories to show: hidden ones only while [revealed]. */
fun visibleCategories(categories: List<CategoryEntity>, revealed: Boolean): List<CategoryEntity> =
    if (revealed) categories else categories.filter { !it.hidden }

class LibraryViewModel(
    private val repository: NovelRepository,
    private val epubImporter: EpubImporter? = null,
    private val appContext: Context? = null
) : ViewModel() {

    private val _allNovels = MutableStateFlow<List<Novel>>(emptyList())

    private val _libraryNovels = MutableStateFlow<List<Novel>>(emptyList())
    val libraryNovels: StateFlow<List<Novel>> = _libraryNovels.asStateFlow()

    private val _importState = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = _importState.asStateFlow()

    private val _currentFilter = MutableStateFlow(LibraryFilter.ALL)
    val currentFilter: StateFlow<LibraryFilter> = _currentFilter.asStateFlow()

    private val _typeFilter = MutableStateFlow(LibraryTypeFilter.ALL)
    val typeFilter: StateFlow<LibraryTypeFilter> = _typeFilter.asStateFlow()

    private val _tagFilter = MutableStateFlow<String?>(null)
    /** [com.abhinavxt.novelforge.data.Tags.key] of the tag the library is narrowed to, or null. */
    val tagFilter: StateFlow<String?> = _tagFilter.asStateFlow()

    private var lastTagGenres: List<List<String>>? = null
    private val _tagCounts = MutableStateFlow<List<com.abhinavxt.novelforge.data.TagCount>>(emptyList())
    /** Every tag in the visible library with its book count. */
    val tagCounts: StateFlow<List<com.abhinavxt.novelforge.data.TagCount>> = _tagCounts.asStateFlow()

    private val _currentSort = MutableStateFlow(LibrarySort.LAST_READ)
    val currentSort: StateFlow<LibrarySort> = _currentSort.asStateFlow()

    // ── In-library search ────────────────────────────────────────
    // Filters the ALREADY-LOADED library list in memory — no DB or
    // network involved, so no debounce needed; every keystroke just
    // re-runs applyFilterAndSort() over an in-memory list.
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    // ── Categories (Phase 6) ─────────────────────────────────────
    private var allCategories: List<CategoryEntity> = emptyList()
    private val _categories = MutableStateFlow<List<CategoryEntity>>(emptyList())
    /** Categories to show: hidden ones only while [HiddenLibrary.revealed]. */
    val categories: StateFlow<List<CategoryEntity>> = _categories.asStateFlow()

    /**
     * Categories for the Manage categories dialog. Hidden ones are listed only while the
     * hidden library is revealed, so the lock cannot be bypassed from this dialog.
     */
    val manageCategories: StateFlow<List<CategoryEntity>> get() = categories

    private var hiddenNovelIds: Set<String> = emptySet()
    val revealed: StateFlow<Boolean> = HiddenLibrary.revealed

    // novelId → set of category ids, folded from the cross-ref table
    private val _novelCategoryMap = MutableStateFlow<Map<String, Set<Long>>>(emptyMap())
    val novelCategoryMap: StateFlow<Map<String, Set<Long>>> = _novelCategoryMap.asStateFlow()

    // null = "All" (no category filter)
    private val themePrefs = (appContext as? NovelReaderApplication)?.themePreferences
    private val _groupBy = MutableStateFlow(themePrefs?.libraryGroupBy?.value ?: LibraryGroupBy.CATEGORIES)
    val groupBy: StateFlow<LibraryGroupBy> = _groupBy.asStateFlow()

    private val _groups = MutableStateFlow<List<LibraryGroup>>(emptyList())
    /** Computed groups for the chip row when [groupBy] is not Categories. */
    val groups: StateFlow<List<LibraryGroup>> = _groups.asStateFlow()

    private val _selectedGroupKey = MutableStateFlow<String?>(null)
    val selectedGroupKey: StateFlow<String?> = _selectedGroupKey.asStateFlow()

    private val _selectedCategoryId = MutableStateFlow<Long?>(null)
    val selectedCategoryId: StateFlow<Long?> = _selectedCategoryId.asStateFlow()

    // novelId to unread/downloaded counts, from one grouped query
    private val _bookCounts = MutableStateFlow<Map<String, BookCounts>>(emptyMap())
    val bookCounts: StateFlow<Map<String, BookCounts>> = _bookCounts.asStateFlow()

    // Track which novels have downloads
    private val _novelsWithDownloads = MutableStateFlow<Set<String>>(emptySet())

    // Track which novels are being read + their progress
    private val _novelsBeingRead = MutableStateFlow<Set<String>>(emptySet())
    private val _readingProgressMap = MutableStateFlow<Map<String, ReadingProgressEntity>>(emptyMap())

    // novelId → chapter total, from one grouped query rather than one per book
    private val _chapterTotals = MutableStateFlow<Map<String, Int>>(emptyMap())

    // novelId → progress for the cover bar; books with nothing to show are absent
    private val _bookProgress = MutableStateFlow<Map<String, BookProgress>>(emptyMap())
    val bookProgress: StateFlow<Map<String, BookProgress>> = _bookProgress.asStateFlow()

    // novelId → the status the reader set (or the app set on starting / finishing a book)
    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _ratings = MutableStateFlow<Map<String, Int>>(emptyMap())
    private val _readingStatuses = MutableStateFlow<Map<String, ReadingStatus>>(emptyMap())
    val readingStatuses: StateFlow<Map<String, ReadingStatus>> = _readingStatuses.asStateFlow()

    // Track novels with new chapters (set by UpdateCheckerWorker via lastUpdatedAt)
    private val _novelsWithUpdates = MutableStateFlow<Set<String>>(emptySet())
    val novelsWithUpdates: StateFlow<Set<String>> = _novelsWithUpdates.asStateFlow()

    // ── Archive ──────────────────────────────────────────────────
    private val bookArchive: LocalBookArchive? =
        (appContext as? NovelReaderApplication)?.bookArchive

    private val _archivedIds = MutableStateFlow<Set<String>>(emptySet())
    val archivedIds: StateFlow<Set<String>> = _archivedIds.asStateFlow()

    // A channel, not state: each event is shown exactly once, and a message
    // arriving while another is on screen waits its turn instead of
    // replacing it.
    private val archiveEvents = Channel<ArchiveEvent>(Channel.BUFFERED)
    val archiveEvent: Flow<ArchiveEvent> = archiveEvents.receiveAsFlow()

    /** Ids of books with an archive or restore running, to stop double taps. */
    private val _archiveBusy = MutableStateFlow<Set<String>>(emptySet())
    val archiveBusy: StateFlow<Set<String>> = _archiveBusy.asStateFlow()

    // The file the user last picked for a book, so "Restore anyway" applies
    // to it rather than to the recorded file that went missing.
    private var pickedRestoreUri: Uri? = null

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // ── Bulk selection (#37) ─────────────────────────────────────
    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    /** Selected title ids; survives filter and category changes. */
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()

    init {
        loadLibrary()
        loadNovelsWithDownloads()
        loadNovelsBeingRead()
        loadUpdateBadges()
        loadCategories()
        viewModelScope.launch {
            repository.hiddenNovelIds().collect {
                hiddenNovelIds = it
                applyFilterAndSort()
            }
        }
        viewModelScope.launch {
            HiddenLibrary.revealed.collect {
                publishCategories()
                applyFilterAndSort()
            }
        }
        viewModelScope.launch {
            repository.getArchivedNovelIds().collect { _archivedIds.value = it }
        }
        viewModelScope.launch {
            repository.getRatings().collect {
                _ratings.value = it
                applyFilterAndSort()
            }
        }
        viewModelScope.launch {
            repository.getLikedIds().collect {
                _likedIds.value = it
                applyFilterAndSort()
            }
        }
        viewModelScope.launch {
            repository.getReadingStatuses().collect {
                _readingStatuses.value = it
                updateBookProgress()
                applyFilterAndSort()
            }
        }
        viewModelScope.launch {
            // Reading-progress saves re-run the query with the same numbers: do not re-sort for them.
            repository.getLibraryCounts()
                .map { rows -> rows.mapValues { (_, r) -> BookCounts(r.unread, r.downloaded, r.addedAt, r.updatedAt) } }
                .distinctUntilChanged()
                .collect {
                    _bookCounts.value = it
                    applyFilterAndSort()
                }
        }
        viewModelScope.launch {
            repository.getChapterTotals().collect {
                _chapterTotals.value = it
                updateBookProgress()
            }
        }
    }

    private fun updateBookProgress() {
        val progress = _readingProgressMap.value
        val totals = _chapterTotals.value
        val statuses = _readingStatuses.value
        _bookProgress.value = (progress.keys + statuses.keys).mapNotNull { id ->
            bookProgress(progress[id]?.currentChapterNumber, totals[id] ?: 0, statuses[id])
                ?.let { id to it }
        }.toMap()
    }

    fun setReadingStatus(novelId: String, status: ReadingStatus?) {
        viewModelScope.launch { repository.setReadingStatus(novelId, status) }
    }

    // ── Archive actions ──────────────────────────────────────────

    fun archive(novel: Novel) {
        val archive = bookArchive ?: return
        if (novel.isComic) return // pages, not text: nothing to archive
        runBusy(novel.id) {
            val result = archive.archive(novel.id)
            archiveEvents.send(ArchiveEvent.Message(result.describe(novel.title)))
            loadNovelsWithDownloads()
        }
    }

    /**
     * Restore an archived book. With [fileUri] the user has just pointed at
     * its file; with [acceptChanges] they agreed to a file that differs.
     */
    fun restore(novel: Novel, fileUri: Uri? = null, acceptChanges: Boolean = false) {
        runBusy(novel.id) { restoreNow(novel, fileUri, acceptChanges, announce = true) }
    }

    fun restoreAnyway(novel: Novel) = restore(novel, pickedRestoreUri, acceptChanges = true)

    /**
     * Restore if archived, for actions that need the text — exporting, for
     * one. Returns true when the text is there. On failure the problem is
     * raised as an event, so the user can fix it and try again.
     */
    suspend fun ensureRestored(novel: Novel): Boolean {
        if (novel.id !in _archivedIds.value) return true
        return restoreNow(novel, null, false, announce = false)
    }

    private suspend fun restoreNow(
        novel: Novel,
        fileUri: Uri?,
        acceptChanges: Boolean,
        announce: Boolean
    ): Boolean {
        val archive = bookArchive ?: return false
        if (novel.isComic) return true
        val result = if (fileUri != null) {
            archive.restoreFromPickedFile(novel.id, fileUri, acceptChanges)
        } else {
            archive.restore(novel.id, acceptChanges = acceptChanges)
        }
        return when (result) {
            is LocalBookArchive.RestoreResult.Restored -> {
                pickedRestoreUri = null
                if (announce) {
                    archiveEvents.send(ArchiveEvent.Message("Restored \"${novel.title}\""))
                }
                loadNovelsWithDownloads()
                true
            }
            LocalBookArchive.RestoreResult.NothingToRestore -> true
            else -> {
                pickedRestoreUri = fileUri
                archiveEvents.send(
                    result.toProblem()
                        ?.let { ArchiveEvent.NeedsFile(novel, it) }
                        ?: ArchiveEvent.Message("Couldn't restore \"${novel.title}\"")
                )
                false
            }
        }
    }

    private fun runBusy(novelId: String, block: suspend () -> Unit) {
        if (novelId in _archiveBusy.value) return
        _archiveBusy.value = _archiveBusy.value + novelId
        viewModelScope.launch {
            try {
                block()
            } finally {
                _archiveBusy.value = _archiveBusy.value - novelId
            }
        }
    }

    private fun publishCategories() {
        val visible = visibleCategories(allCategories, HiddenLibrary.revealed.value)
        _categories.value = visible
        // If the selected category was deleted or is now hidden, fall back to All
        if (_selectedCategoryId.value != null && visible.none { it.id == _selectedCategoryId.value }) {
            _selectedCategoryId.value = null
        }
    }

    private fun loadCategories() {
        viewModelScope.launch {
            repository.getCategories().collect { cats ->
                allCategories = cats
                publishCategories()
                applyFilterAndSort()
            }
        }
        viewModelScope.launch {
            repository.getCategoryAssignments().collect { refs ->
                _novelCategoryMap.value = refs
                    .groupBy({ it.novelId }, { it.categoryId })
                    .mapValues { (_, ids) -> ids.toSet() }
                applyFilterAndSort()
            }
        }
    }

    /**
     * Pull-to-refresh: reload library, downloads, reading progress, and update badges.
     * Brief delay ensures the refresh indicator is visible.
     */
    fun refresh() {
        viewModelScope.launch {
            _isRefreshing.value = true
            loadNovelsWithDownloads()
            loadNovelsBeingRead()
            loadUpdateBadges()
            kotlinx.coroutines.delay(400) // brief delay so indicator is visible
            _isRefreshing.value = false
        }
    }

    private fun loadUpdateBadges() {
        val ctx = appContext ?: return
        val prefs = ctx.getSharedPreferences(
            com.abhinavxt.novelforge.worker.UpdateCheckerWorker.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        val ids = prefs.getStringSet(
            com.abhinavxt.novelforge.worker.UpdateCheckerWorker.PREF_UPDATED_NOVEL_IDS,
            emptySet()
        ) ?: emptySet()
        _novelsWithUpdates.value = ids
    }

    private fun loadLibrary() {
        viewModelScope.launch {
            repository.getLibraryNovels().collect { novels ->
                _allNovels.value = novels
                _selection.value = pruneSelection(_selection.value, novels.map { it.id })
                applyFilterAndSort()
            }
        }
    }

    private fun loadNovelsWithDownloads() {
        viewModelScope.launch {
            val downloadInfos = repository.getNovelsWithDownloads()
            _novelsWithDownloads.value = downloadInfos.map { it.novelId }.toSet()
            applyFilterAndSort()
        }
    }

    private fun loadNovelsBeingRead() {
        viewModelScope.launch {
            repository.getAllReadingProgress().collect { progressList ->
                _novelsBeingRead.value = progressList.map { it.novelId }.toSet()
                _readingProgressMap.value = progressList.associateBy { it.novelId }
                updateBookProgress()
                applyFilterAndSort()
            }
        }
    }

    private fun applyFilterAndSort() {
        val novels = filterHidden(_allNovels.value, { it.id }, hiddenNovelIds, HiddenLibrary.revealed.value)
        val keep = novels.mapTo(HashSet()) { it.id }
        if (_selection.value.any { it !in keep }) _selection.value = _selection.value.filterTo(HashSet()) { it in keep }
        val filter = _currentFilter.value
        val sort = _currentSort.value
        val withDownloads = _novelsWithDownloads.value
        val beingRead = _novelsBeingRead.value
        val progressMap = _readingProgressMap.value
        val query = _searchQuery.value.trim()

        // Type filter (books / comics) composes with everything below
        val ofType = novels.filterByType(_typeFilter.value)
        val genreLists = ofType.map { it.genres }
        if (genreLists != lastTagGenres) { // only when the books' tags change, not on every sort/filter
            lastTagGenres = genreLists
            _tagCounts.value = com.abhinavxt.novelforge.data.Tags.counts(genreLists)
        }
        val typed = ofType.filterByTag(_tagFilter.value)

        // Search — title or author, case-insensitive
        val searched = if (query.isEmpty()) {
            typed
        } else {
            typed.filter {
                it.title.contains(query, ignoreCase = true) ||
                        it.author.contains(query, ignoreCase = true)
            }
        }

        // Computed groups (source / status / type) replace the category chips
        val mode = _groupBy.value
        val statuses = _readingStatuses.value
        val statusOf: (Novel) -> ReadingStatus? = {
            // Books read before statuses existed count as Reading
            statuses[it.id] ?: if (it.id in beingRead) ReadingStatus.READING else null
        }
        val computed = groupsFor(
            typed, mode,
            sourceName = { SourceManager.getSourceFromNovelId(it.id)?.name },
            statusOf = statusOf
        )
        _groups.value = computed
        if (mode != LibraryGroupBy.CATEGORIES && computed.none { it.key == _selectedGroupKey.value }) {
            _selectedGroupKey.value = null
        }

        // Category (or group) filter (composes with search and status filters)
        val categoryId = _selectedCategoryId.value
        val groupKey = _selectedGroupKey.value
        val categorized = if (mode != LibraryGroupBy.CATEGORIES) {
            val ids = computed.firstOrNull { it.key == groupKey }?.novelIds?.toSet()
            if (ids == null) searched else searched.filter { it.id in ids }
        } else if (categoryId == null) {
            searched
        } else {
            val map = _novelCategoryMap.value
            searched.filter { categoryId in (map[it.id] ?: emptySet()) }
        }

        // Filter
        val filtered = when (filter) {
            LibraryFilter.ALL -> categorized
            LibraryFilter.UNREAD -> categorized.filterByCounts(filter, _bookCounts.value, _readingStatuses.value)
            LibraryFilter.LIKED -> categorized.filterByCounts(filter, _bookCounts.value, _readingStatuses.value, _likedIds.value)
            LibraryFilter.DOWNLOADED -> categorized.filter {
                it.id in withDownloads || (_bookCounts.value[it.id]?.downloaded ?: 0) > 0
            }
            // Books read before statuses existed have progress but no status yet: they count as Reading.
            LibraryFilter.READING -> categorized.filter {
                val st = _readingStatuses.value[it.id]
                st == ReadingStatus.READING || (st == null && it.id in beingRead)
            }
            else -> categorized.filter { _readingStatuses.value[it.id] == filter.status }
        }

        // Sort
        _libraryNovels.value = when (sort) {
            LibrarySort.LAST_READ -> {
                filtered.sortedByDescending { novel ->
                    progressMap[novel.id]?.lastReadAt ?: 0L
                }
            }
            LibrarySort.RECENTLY_ADDED, LibrarySort.UNREAD_COUNT, LibrarySort.LATEST_CHAPTER, LibrarySort.RATING ->
                filtered.sortedByCounts(sort, _bookCounts.value, _readingStatuses.value, _ratings.value)
            LibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase() }
            LibrarySort.CHAPTER_COUNT -> filtered.sortedByDescending { it.chapters.size }
        }
    }

    fun setFilter(filter: LibraryFilter) {
        _currentFilter.value = filter
        applyFilterAndSort()
    }

    fun setTagFilter(tagKey: String?) {
        _tagFilter.value = tagKey
        applyFilterAndSort()
    }

    fun setTypeFilter(filter: LibraryTypeFilter) {
        _typeFilter.value = filter
        applyFilterAndSort()
    }

    fun setSort(sort: LibrarySort) {
        _currentSort.value = sort
        applyFilterAndSort()
    }

    fun onSearchQueryChange(query: String) {
        _searchQuery.value = query
        applyFilterAndSort()
    }

    // ── Category actions (Phase 6) ───────────────────────────────

    fun setGroupBy(mode: LibraryGroupBy) {
        _groupBy.value = mode
        themePrefs?.setLibraryGroupBy(mode)
        _selectedGroupKey.value = null
        applyFilterAndSort()
    }

    fun setGroupFilter(key: String?) {
        _selectedGroupKey.value = key
        applyFilterAndSort()
    }

    fun setCategoryFilter(categoryId: Long?) {
        _selectedCategoryId.value = categoryId
        applyFilterAndSort()
    }

    fun createCategory(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        // Silently ignore case-insensitive duplicates
        if (allCategories.any { it.name.equals(trimmed, ignoreCase = true) }) return
        viewModelScope.launch {
            repository.createCategory(trimmed)
        }
    }

    fun setCategoryHidden(categoryId: Long, hidden: Boolean) {
        viewModelScope.launch {
            repository.setCategoryHidden(categoryId, hidden)
            refreshWidget()
        }
    }

    /** The widget, tile and shortcut skip hidden titles, so rebuild them after category changes. */
    private suspend fun refreshWidget() {
        val widgets = (appContext as? NovelReaderApplication)?.widgetStateRepository ?: return
        withContext(kotlinx.coroutines.Dispatchers.IO) { widgets.rebuildFromRepository(repository) }
    }

    /** Runs an update check for the titles in one category. */
    fun updateCategory(categoryId: Long) {
        val ctx = appContext ?: return
        UpdateCheckerWorker.runNow(ctx, categoryId = categoryId)
        say("Checking this category for new chapters")
    }

    fun deleteCategory(categoryId: Long) {
        viewModelScope.launch {
            repository.deleteCategory(categoryId)
            refreshWidget()
        }
    }

    fun setNovelCategories(novelId: String, categoryIds: Set<Long>) {
        viewModelScope.launch {
            repository.setNovelCategories(novelId, categoryIds)
            refreshWidget()
        }
    }

    fun refreshDownloads() {
        loadNovelsWithDownloads()
    }

    /**
     * Mark a novel as "seen" so the update badge goes away.
     */
    fun clearUpdateBadge(novelId: String) {
        _novelsWithUpdates.value = _novelsWithUpdates.value - novelId
        val ctx = appContext ?: return
        val prefs = ctx.getSharedPreferences(
            com.abhinavxt.novelforge.worker.UpdateCheckerWorker.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        val ids = prefs.getStringSet(
            com.abhinavxt.novelforge.worker.UpdateCheckerWorker.PREF_UPDATED_NOVEL_IDS,
            emptySet()
        )?.toMutableSet() ?: mutableSetOf()
        ids.remove(novelId)
        prefs.edit().putStringSet(
            com.abhinavxt.novelforge.worker.UpdateCheckerWorker.PREF_UPDATED_NOVEL_IDS, ids
        ).apply()
    }

    /**
     * Import any supported document (.epub, .txt, .md). The importer picks the
     * parser; all formats converge on the same persistence path.
     */
    fun importDocument(uri: Uri) {
        if (epubImporter == null) return

        viewModelScope.launch {
            _importState.value = ImportState.Importing

            when (val result = importPicked(epubImporter, uri)) {
                is EpubImporter.ImportResult.Success -> {
                    _importState.value = ImportState.Success(
                        title = result.title,
                        chapterCount = result.chapterCount
                    )
                }
                is EpubImporter.ImportResult.Error -> {
                    _importState.value = ImportState.Error(result.message)
                }
                is EpubImporter.ImportResult.Duplicate -> {
                    _importState.value =
                        ImportState.AlreadyInLibrary(result.existingTitle)
                }
            }
        }
    }

    /** Import a folder of comic page images (a tree Uri from the folder picker) as one book. */
    fun importComicFolder(treeUri: Uri) {
        val importer = epubImporter ?: return

        viewModelScope.launch {
            _importState.value = ImportState.Importing

            when (val result = importer.importComicFolder(treeUri)) {
                is EpubImporter.ImportResult.Success -> {
                    loadNovelsWithDownloads()
                    _importState.value = ImportState.Success(
                        title = result.title,
                        chapterCount = result.chapterCount
                    )
                }
                is EpubImporter.ImportResult.Error ->
                    _importState.value = ImportState.Error(result.message)
                is EpubImporter.ImportResult.Duplicate ->
                    _importState.value = ImportState.AlreadyInLibrary(result.existingTitle)
            }
        }
    }

    /**
     * Import one hand-picked file, keeping lasting access to it when Android
     * allows so the book can later be archived and re-read from the file.
     *
     * The grant is taken before importing because the import records the URI
     * and a recorded URI without a grant is worse than none. It is handed back
     * afterwards if no book ended up using it — a failed import, or a
     * duplicate of a book that already has its own file.
     */
    private suspend fun importPicked(
        importer: EpubImporter,
        uri: Uri
    ): EpubImporter.ImportResult {
        val context = appContext
        val held = context != null && BookFileAccess.hold(context, uri)
        val result = importer.importDocument(uri, rememberSource = held)
        if (held && !repository.isSourceUriInUse(uri.toString())) {
            BookFileAccess.release(context!!, uri)
        }
        return result
    }

    /**
     * Import a whole selection at once. Files are handled sequentially rather
     * than concurrently: each import parses an entire book into memory and
     * writes its chapters, so running several at once trades a modest speed
     * gain for a real risk of OutOfMemoryError on a large selection.
     *
     * One bad file never aborts the run — failures are counted and reported
     * at the end, so importing 200 books does not stop on book 3.
     */
    fun importDocuments(uris: List<Uri>) {
        if (epubImporter == null || uris.isEmpty()) return
        if (uris.size == 1) {
            importDocument(uris.first())
            return
        }

        viewModelScope.launch {
            var imported = 0
            var failed = 0
            var duplicates = 0
            var firstError: String? = null

            uris.forEachIndexed { index, uri ->
                _importState.value = ImportState.ImportingBatch(index, uris.size)
                when (val result = importPicked(epubImporter, uri)) {
                    is EpubImporter.ImportResult.Success -> imported++
                    is EpubImporter.ImportResult.Duplicate -> duplicates++
                    is EpubImporter.ImportResult.Error -> {
                        failed++
                        if (firstError == null) firstError = result.message
                    }
                }
            }

            loadNovelsWithDownloads()
            _importState.value =
                ImportState.BatchDone(imported, failed, firstError, duplicates)
        }
    }

    /**
     * Import everything new in the user's library folder.
     *
     * The scan is resumable rather than durable: it runs in [viewModelScope],
     * so leaving the Library screen mid-run stops it. That is acceptable
     * precisely because each imported book records its own file URI, so
     * starting the scan again picks up exactly where it stopped instead of
     * redoing the work. A WorkManager job would survive navigation, but it
     * would also need progress plumbing and a foreground notification to
     * earn its keep — worth revisiting if scans routinely run long.
     */
    fun scanLibraryFolder() {
        val importer = epubImporter ?: return
        val context = appContext ?: return

        viewModelScope.launch {
            _importState.value = ImportState.Scanning
            val outcome = com.abhinavxt.novelforge.data.epub.LibraryFolderScan.run(
                context = context,
                importer = importer,
                alreadyImported = { repository.getImportedSourceUris() },
                onProgress = { index, total ->
                    _importState.value = ImportState.ImportingBatch(index, total)
                }
            )
            when (outcome) {
                is com.abhinavxt.novelforge.data.epub.LibraryFolderScan.Outcome.Error ->
                    _importState.value = ImportState.Error(outcome.message)
                com.abhinavxt.novelforge.data.epub.LibraryFolderScan.Outcome.AlreadyScanning ->
                    _importState.value = ImportState.Error("Already scanning")
                is com.abhinavxt.novelforge.data.epub.LibraryFolderScan.Outcome.Done -> {
                    val s = outcome.summary
                    if (s.imported + s.failed + s.duplicates > 0) loadNovelsWithDownloads()
                    _importState.value =
                        ImportState.BatchDone(s.imported, s.failed, s.firstError, s.duplicates)
                }
            }
        }
    }

    /**
     * Rescan, deliberately including books the user removed earlier.
     *
     * Removing a scanned book records its file as unwanted, which is right
     * by default — otherwise the next scan drags it straight back. But that
     * left the only way back through the Settings screen, which is a long
     * walk for a change of mind about a book you are looking at.
     */
    fun rescanIncludingRemoved() {
        val context = appContext ?: return
        LibraryFolder.clearIgnoredUris(context)
        scanLibraryFolder()
    }

    fun clearImportState() {
        _importState.value = ImportState.Idle
    }

    fun removeFromLibrary(novelId: String) {
        viewModelScope.launch {
            // Folder-scan ignore record, files and rows: see LibraryRemover.
            val importer = epubImporter
            LibraryRemover(
                repository, appContext,
                if (importer != null) { id -> importer.deleteLocalNovel(id) } else null
            ).remove(novelId)
            loadNovelsWithDownloads()
        }
    }


    fun toggleSelected(id: String) { _selection.value = toggleSelection(_selection.value, id) }
    /**
     * A shareable list of [novelIds] (title, author, type; source and url only for books from a
     * public source: never local files or the user's own Komga/Kavita server).
     */
    suspend fun readingListFor(novelIds: Set<String>, name: String): com.abhinavxt.novelforge.data.ReadingList {
        val all = repository.getLibraryNovels().first()
        val items = all.filter { it.id in novelIds }.map { novel ->
            val source = SourceManager.getSourceFromNovelId(novel.id)
            val local = novel.source == "local" || novel.id.startsWith("local")
            val public = !local && source != null && source !is com.abhinavxt.novelforge.data.server.ServerSource
            com.abhinavxt.novelforge.data.ReadingLists.itemOf(
                title = novel.title, author = novel.author, type = novel.contentType,
                sourceId = source?.id, sourceName = source?.name,
                url = if (public) SourceManager.constructNovelUrl(novel.id) else null,
                shareSource = public,
            )
        }
        return com.abhinavxt.novelforge.data.ReadingList(name, items)
    }

    /** The reading list for the current selection. */
    suspend fun readingListForSelection(): com.abhinavxt.novelforge.data.ReadingList =
        readingListFor(_selection.value, "My reading list")

    /** The reading list for every book in category [categoryId], whatever the current filters hide. */
    suspend fun readingListForCategory(categoryId: Long): com.abhinavxt.novelforge.data.ReadingList {
        val ids = _novelCategoryMap.value.filterValues { categoryId in it }.keys
        val name = _categories.value.firstOrNull { it.id == categoryId }?.name ?: "My reading list"
        return readingListFor(ids, name)
    }

    fun selectAll() { _selection.value = selectAllVisible(_selection.value, _libraryNovels.value.map { it.id }) }
    fun invertSelection() { _selection.value = invertVisible(_selection.value, _libraryNovels.value.map { it.id }) }
    fun clearSelection() { _selection.value = emptySet() }

    private fun say(text: String) { archiveEvents.trySend(ArchiveEvent.Message(text)) }

    private fun plural(n: Int) = if (n == 1) "1 title" else "$n titles"

    /** Adds and removes categories on the selection; titles left at "some" keep their own links. */
    fun applyCategoryChanges(add: Set<Long>, remove: Set<Long>) {
        val ids = _selection.value.toList()
        if (ids.isEmpty() || (add.isEmpty() && remove.isEmpty())) return
        viewModelScope.launch {
            try {
                repository.addNovelsToCategories(ids, add)
                repository.removeNovelsFromCategories(ids, remove)
                refreshWidget()
                say("Categories updated for ${plural(ids.size)}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Could not update categories")
            }
        }
    }

    fun setSelectedStatus(status: ReadingStatus?) {
        val ids = _selection.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            try {
                repository.setReadingStatus(ids, status)
                say("Status set for ${plural(ids.size)}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Could not set the status")
            }
        }
    }

    fun markSelectedRead(read: Boolean) {
        val ids = _selection.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            var done = 0
            try {
                for (id in ids) {
                    if (read) repository.markAllRead(id) else repository.markAllUnread(id)
                    done++
                }
                say("Marked ${plural(ids.size)} ${if (read) "read" else "unread"}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Marked $done of ${ids.size} before an error")
            }
            clearSelection()
        }
    }

    /** Queues the unread, not yet downloaded chapters of every selected source title. */
    fun downloadSelectedUnread() {
        val app = appContext as? NovelReaderApplication ?: return
        val (ids, skipped) = bulkDownloadable(_selection.value, _archivedIds.value)
        viewModelScope.launch {
            var queued = 0
            for (id in ids) {
                val chapters = repository.getChaptersOnce(id)
                val current = repository.getReadingProgress(id)?.currentChapterId
                val wanted = nextUnreadToDownload(chapters, current, null)
                if (wanted.isEmpty()) continue
                val title = _allNovels.value.firstOrNull { it.id == id }?.title ?: id
                queued += app.downloadManager.enqueue(id, title, wanted, explicit = true)
            }
            val note = if (skipped > 0) " ($skipped skipped: imported or archived)" else ""
            say(if (queued == 0) "Nothing new to download$note" else "Queued $queued chapters$note")
            clearSelection()
        }
    }

    /** Removes every selected title through [LibraryRemover], in one coroutine. */
    fun removeSelectedFromLibrary() {
        val ids = _selection.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val importer = epubImporter
            val remover = LibraryRemover(
                repository, appContext,
                if (importer != null) { id -> importer.deleteLocalNovel(id) } else null
            )
            // NonCancellable: leaving the screen mid-loop must not strand a half-removed selection.
            var removed = 0
            var failed = false
            withContext(NonCancellable) {
                for (id in ids) {
                    try {
                        remover.remove(id)
                        removed++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed = true
                    }
                }
            }
            loadNovelsWithDownloads()
            say(
                if (failed) "Removed $removed of ${ids.size} titles; some could not be removed"
                else "Removed ${plural(ids.size)} from your library"
            )
            clearSelection()
        }
    }

    companion object {
        fun provideFactory(repository: NovelRepository): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return LibraryViewModel(repository, null) as T
                }
            }
        }

        fun provideFactory(
            repository: NovelRepository,
            context: Context
        ): ViewModelProvider.Factory {
            // Unwrap to applicationContext HERE rather than trusting the call
            // site. LibraryScreen passes LocalContext.current, which is the
            // Activity -- and this ViewModel survives configuration changes,
            // so holding it would leak a destroyed Activity and its whole
            // view tree on every rotation.
            val appContext = context.applicationContext
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return LibraryViewModel(
                        repository = repository,
                        epubImporter = EpubImporter(appContext),
                        appContext = appContext
                    ) as T
                }
            }
        }
    }
}