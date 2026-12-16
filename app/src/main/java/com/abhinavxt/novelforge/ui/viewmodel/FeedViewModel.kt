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
import com.abhinavxt.novelforge.data.source.sourceIsComic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

private val LATEST_RE = Regex("latest|new|updat|recent", RegexOption.IGNORE_CASE)

const val FEED_RECENT_LIMIT = 8
const val FEED_ROW_LIMIT = 30
const val FEED_POPULAR_LIMIT = 100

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

/** What the feed lists: each source's latest, or one merged ranking of their popular lists. */
enum class FeedMode { LATEST, POPULAR }

data class FeedUiState(
    val mode: FeedMode = FeedMode.LATEST,
    val rows: List<FeedRow> = emptyList(),
    /** Merged ranking, filled in [FeedMode.POPULAR] only; re-ranked as sources answer. */
    val ranked: List<RankedBook> = emptyList(),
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
        search = { source, _ -> if (mode == FeedMode.POPULAR) fetchPopular(source) else fetchLatest(source) },
    )

    private var mode: FeedMode = runCatching {
        FeedMode.valueOf(pickerPrefs.getString("feed_mode", FeedMode.LATEST.name)!!)
    }.getOrDefault(FeedMode.LATEST)

    // The session cache is only valid for the same set of feed sources (pin / exclude / source changes drop it).
    private val _state = MutableStateFlow(
        cached?.takeIf { cachedKey == cacheKey(sources()) } ?: FeedUiState(mode = mode)
    )
    val state: StateFlow<FeedUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var rankJob: Job? = null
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

    private suspend fun fetchPopular(source: Source): List<NovelPreview> {
        labels[source.id] = "Popular"
        return dedupeFeedRow(source.getPopular(1))
    }

    private fun typeOf(sourceId: String): String =
        if (SourceManager.getSource(sourceId)?.let { sourceIsComic(it) } == true) "MANGA" else "NOVEL"

    private fun modeLabel() = if (mode == FeedMode.POPULAR) "Popular" else "Latest"

    private fun cacheKey(sources: List<Source>) = sources.map { it.id } + mode.name

    fun setMode(newMode: FeedMode) {
        if (newMode == mode) return
        mode = newMode
        pickerPrefs.edit().putString("feed_mode", newMode.name).apply()
        refresh()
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
        rankJob?.cancel()
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
        val sources = sources()
        val key = cacheKey(sources)
        _state.value = FeedUiState(
            mode = mode,
            rows = sources.map { FeedRow(it.id, it.name, modeLabel(), SourceSearchStatus.Searching) },
            loading = true,
        )
        job = viewModelScope.launch {
            searcher.search(sources, "").collect { r -> publish(row(r)) }
            rankJob?.join()
            _state.value = _state.value.copy(loading = false, loaded = true)
            cached = _state.value
            cachedKey = key
        }
    }

    fun retry(sourceId: String) {
        val source = SourceManager.getSource(sourceId) ?: return
        publish(FeedRow(source.id, source.name, modeLabel(), SourceSearchStatus.Searching))
        retryJobs.remove(sourceId)?.cancel()
        retryJobs[sourceId] = viewModelScope.launch {
            val r = row(searcher.searchOne(source, ""))
            publish(r, onlyIfPresent = true)
        }
    }

    private fun publish(row: FeedRow, onlyIfPresent: Boolean = false) {
        // A late result for a source no longer in the list must not add its row back.
        if (onlyIfPresent && _state.value.rows.none { it.sourceId == row.sourceId }) return
        val rows = mergeFeedRow(_state.value.rows, row)
        _state.value = _state.value.copy(rows = rows)
        if (mode == FeedMode.POPULAR) {
            // Ranking compares every pair of titles: off the main thread, latest snapshot wins.
            rankJob?.cancel()
            rankJob = viewModelScope.launch {
                val ranked = withContext(Dispatchers.Default) { rankAcrossSources(rows, ::typeOf).take(FEED_POPULAR_LIMIT) }
                _state.value = _state.value.copy(ranked = ranked)
                if (_state.value.loaded) cached = _state.value
            }
        }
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
