package com.abhinavxt.novelforge.ui.viewmodel

import android.app.ActivityManager
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.BrowseFilters
import com.abhinavxt.novelforge.data.source.BrowseSource
import com.abhinavxt.novelforge.data.source.FilterOption
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.SourcePrefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

private val LATEST_RE = Regex("latest|new|updat|recent", RegexOption.IGNORE_CASE)

const val FEED_RECENT_LIMIT = 8
const val FEED_ROW_LIMIT = 30

/** The sort order that means "newest first", if the source offers one (label or value matches). */
fun latestOrderBy(filters: BrowseFilters): FilterOption? =
    filters.orderBys.firstOrNull { LATEST_RE.containsMatchIn(it.label) || LATEST_RE.containsMatchIn(it.value) }

/**
 * Sources the feed shows: never an excluded one; the pinned ones, or with none pinned the
 * [limit] most recently used, or with no history either the first [limit] sources.
 */
fun feedSources(
    all: List<Source>,
    pinned: Set<String>,
    recent: List<String>,
    excluded: Set<String>,
    limit: Int = FEED_RECENT_LIMIT,
): List<Source> {
    val allowed = all.filter { it.id !in excluded }
    val pinnedSources = allowed.filter { it.id in pinned }
    if (pinnedSources.isNotEmpty()) return pinnedSources
    val byId = allowed.associateBy { it.id }
    val recents = recent.mapNotNull { byId[it] }.distinctBy { it.id }.take(limit)
    return recents.ifEmpty { allowed.take(limit) }
}

/** One row's titles: repeated ids dropped (first kept), at most [limit]. */
fun dedupeFeedRow(novels: List<NovelPreview>, limit: Int = FEED_ROW_LIMIT): List<NovelPreview> =
    novels.distinctBy { it.id }.take(limit)

/**
 * Applies one source's [result] to [rows]: replaces that source's row in place, or appends it,
 * so rows never reorder once shown.
 */
fun mergeFeedRow(rows: List<FeedRow>, result: FeedRow): List<FeedRow> =
    if (rows.any { it.sourceId == result.sourceId }) {
        rows.map { if (it.sourceId == result.sourceId) result else it }
    } else {
        rows + result
    }

/** One source's row in the feed. [label] is "Latest" or "Popular" (what the list is). */
data class FeedRow(
    val sourceId: String,
    val sourceName: String,
    val label: String,
    val status: SourceSearchStatus,
)

data class FeedUiState(
    val rows: List<FeedRow> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
)

class FeedViewModel(appContext: Context) : ViewModel() {

    private val app = appContext.applicationContext
    private val sourcePrefs = SourcePrefs(app)
    private val pickerPrefs = app.getSharedPreferences("source_picker_prefs", Context.MODE_PRIVATE)

    private val labels = ConcurrentHashMap<String, String>()

    private val searcher = GlobalSearcher(
        maxConcurrent = globalSearchConcurrency(
            (app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
        ),
        search = { source, _ -> fetchLatest(source) },
    )

    // The session cache is only valid for the same set of feed sources (pin / exclude / source changes drop it).
    private val _state = MutableStateFlow(
        cached?.takeIf { cachedKey == sources().map { it.id } } ?: FeedUiState()
    )
    val state: StateFlow<FeedUiState> = _state.asStateFlow()

    private var job: Job? = null
    private val retryJobs = ConcurrentHashMap<String, Job>()

    init {
        // Nothing is fetched until the screen opens; the session cache avoids refetching on return.
        if (!_state.value.loaded) refresh()
    }

    private suspend fun fetchLatest(source: Source): List<NovelPreview> {
        val browse = source as? BrowseSource
        val latest = browse?.takeIf { it.canBrowse }?.let { latestOrderBy(it.filters) }
        val novels = if (browse != null && latest != null) {
            labels[source.id] = "Latest"
            browse.browse(page = 1, category = null, orderBy = latest.value, tag = null)
        } else {
            labels[source.id] = "Popular"
            source.getPopular(1)
        }
        return dedupeFeedRow(novels)
    }

    private fun sources(): List<Source> {
        val pinned = pickerPrefs.getStringSet("pinned_source_ids", emptySet())!!.toSet()
        val recent = pickerPrefs.getString("recent_source_ids", "")!!.split(',').filter { it.isNotBlank() }
        return feedSources(SourceManager.getAllSources(), pinned, recent, sourcePrefs.excludedIds())
    }

    private fun row(r: SourceSearchResult) =
        FeedRow(r.sourceId, r.sourceName, labels[r.sourceId] ?: "Popular", r.status)

    fun refresh() {
        job?.cancel()
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
        val sources = sources()
        val key = sources.map { it.id }
        _state.value = FeedUiState(
            rows = sources.map { FeedRow(it.id, it.name, "Latest", SourceSearchStatus.Searching) },
            loading = true,
        )
        job = viewModelScope.launch {
            searcher.search(sources, "").collect { r -> publish(row(r)) }
            _state.value = _state.value.copy(loading = false, loaded = true)
            cached = _state.value
            cachedKey = key
        }
    }

    fun retry(sourceId: String) {
        val source = SourceManager.getSource(sourceId) ?: return
        publish(FeedRow(source.id, source.name, "Latest", SourceSearchStatus.Searching))
        retryJobs.remove(sourceId)?.cancel()
        retryJobs[sourceId] = viewModelScope.launch {
            val r = row(searcher.searchOne(source, ""))
            publish(r, onlyIfPresent = true)
        }
    }

    private fun publish(row: FeedRow, onlyIfPresent: Boolean = false) {
        // A late result for a source no longer in the list must not add its row back.
        if (onlyIfPresent && _state.value.rows.none { it.sourceId == row.sourceId }) return
        _state.value = _state.value.copy(rows = mergeFeedRow(_state.value.rows, row))
        if (_state.value.loaded) cached = _state.value
    }

    companion object {
        /** Kept in memory for the session only. */
        @Volatile private var cached: FeedUiState? = null
        @Volatile private var cachedKey: List<String>? = null

        fun provideFactory(appContext: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = FeedViewModel(appContext) as T
            }
    }
}
