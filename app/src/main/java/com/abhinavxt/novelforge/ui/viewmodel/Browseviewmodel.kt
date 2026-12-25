package com.abhinavxt.novelforge.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.BrowseFilters
import com.abhinavxt.novelforge.data.source.BrowseSource
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.BrowsePreset
import com.abhinavxt.novelforge.data.source.SourcePrefs
import com.abhinavxt.novelforge.data.source.resolvePreset
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Catalog browsing across sources. Every source is browsable: BrowseSource
 * implementors get the full filter surface (category / sort / genre-tag);
 * plain sources fall back to getPopular(page) with no filters.
 *
 * Paging is accumulate-and-append with 1-based pages; an empty page marks the
 * catalog exhausted.
 */
class BrowseViewModel(
    appContext: Context
) : ViewModel() {

    private val prefs = appContext.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // A getter, not a snapshot: plugins can be installed while this ViewModel lives.
    val availableSources: List<Source> get() = SourceManager.getAllSources()

    // ── Source selection (last browsed source persisted) ─────────
    private val _selectedSource = MutableStateFlow(restoreLastSource())
    /** Null when no source is installed. */
    val selectedSource: StateFlow<Source?> = _selectedSource.asStateFlow()

    // Pinned/recents share the search picker's keys so pins stay in sync.
    private val _pinnedSourceIds = MutableStateFlow(
        prefs.getStringSet(PREF_PINNED, emptySet())!!.toSet()
    )
    val pinnedSourceIds: StateFlow<Set<String>> = _pinnedSourceIds.asStateFlow()

    private val _recentSourceIds = MutableStateFlow(
        prefs.getString(PREF_RECENTS, "")!!.split(',').filter { it.isNotBlank() }
    )
    val recentSourceIds: StateFlow<List<String>> = _recentSourceIds.asStateFlow()

    // ── Filter state ─────────────────────────────────────────────
    /** Filters offered by the current source (empty for plain sources). */
    private val _filters = MutableStateFlow(filtersOf(_selectedSource.value))
    val filters: StateFlow<BrowseFilters> = _filters.asStateFlow()

    /** Selected filter values; null = provider default. */
    private val _selectedCategory = MutableStateFlow<String?>(null)
    val selectedCategory: StateFlow<String?> = _selectedCategory.asStateFlow()

    private val _selectedOrderBy = MutableStateFlow<String?>(null)
    val selectedOrderBy: StateFlow<String?> = _selectedOrderBy.asStateFlow()

    private val _selectedTag = MutableStateFlow<String?>(null)
    val selectedTag: StateFlow<String?> = _selectedTag.asStateFlow()

    // ── Saved filter presets (per source) ────────────────────────
    private val sourcePrefs = SourcePrefs(appContext)
    private val _presets = MutableStateFlow(presetsOf(_selectedSource.value))
    val presets: StateFlow<List<BrowsePreset>> = _presets.asStateFlow()

    /** Saves the current category/sort/genre under [name] for this source. */
    fun savePreset(name: String) {
        if (name.isBlank()) return
        val sourceId = _selectedSource.value?.id ?: return
        _presets.value = sourcePrefs.savePreset(
            sourceId,
            BrowsePreset(
                name = name.trim(),
                category = _selectedCategory.value,
                orderBy = _selectedOrderBy.value,
                tag = _selectedTag.value,
            )
        )
    }

    fun deletePreset(name: String) {
        val sourceId = _selectedSource.value?.id ?: return
        _presets.value = sourcePrefs.deletePreset(sourceId, name)
    }

    /** Applies a preset; values the source no longer offers fall back to the default. */
    fun applyPreset(preset: BrowsePreset) {
        val r = resolvePreset(preset, _filters.value)
        _selectedCategory.value = r.category
        _selectedOrderBy.value = r.orderBy
        _selectedTag.value = r.tag
        reload()
    }

    /** True when applying [preset] would drop a value the source no longer offers. */
    fun presetChanged(preset: BrowsePreset): Boolean = resolvePreset(preset, _filters.value).changed

    // ── Paging state ─────────────────────────────────────────────
    data class CatalogState(
        val items: List<NovelPreview> = emptyList(),
        val isLoadingInitial: Boolean = false,
        val isLoadingMore: Boolean = false,
        val endReached: Boolean = false,
        /** Non-null only when the FIRST page failed (nothing to show). */
        val error: String? = null,
        /** Non-null when a later page failed; the pages already loaded stay on screen. */
        val loadMoreError: String? = null,
    )

    private val _catalog = MutableStateFlow(CatalogState())
    val catalog: StateFlow<CatalogState> = _catalog.asStateFlow()

    /**
     * In-source search results. The source search API is single-shot (no paging,
     * no filters), so a successful search is always endReached. Kept separate
     * from [catalog] so closing search restores the browse list untouched.
     */
    private val _searchResults = MutableStateFlow(CatalogState())
    val searchResults: StateFlow<CatalogState> = _searchResults.asStateFlow()

    /** The submitted query, or null when not searching. */
    private val _searchQuery = MutableStateFlow<String?>(null)
    val searchQuery: StateFlow<String?> = _searchQuery.asStateFlow()
    private var searchJob: Job? = null

    private var page = 0
    private var loadJob: Job? = null

    init {
        reload()
        // Saving a source's settings makes its cached list stale.
        viewModelScope.launch {
            SourceManager.sourceChanges.collect { id ->
                if (id == _selectedSource.value?.id) reload()
            }
        }
        // Sources can be installed or removed while this ViewModel lives.
        viewModelScope.launch {
            SourceManager.revision.collect { syncSelectedSource() }
        }
    }

    private fun syncSelectedSource() {
        val current = _selectedSource.value
        val registered = current?.let { SourceManager.getSource(it.id) }
        if (registered != null) {
            _selectedSource.value = registered
            return
        }
        val next = restoreLastSource()
        if (next !== current) showSource(next)
    }

    // ── Actions ──────────────────────────────────────────────────

    fun selectSource(source: Source) {
        if (source.id == _selectedSource.value?.id) return
        prefs.edit().putString(PREF_LAST_SOURCE, source.id).apply()
        recordRecent(source.id)
        showSource(source)
    }

    private fun showSource(source: Source?) {
        _selectedSource.value = source
        // Filter values are provider-specific — reset on source change.
        _filters.value = filtersOf(source)
        _selectedCategory.value = null
        _selectedOrderBy.value = null
        _selectedTag.value = null
        _presets.value = presetsOf(source)
        clearSearch()
        reload()
    }

    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            clearSearch()
            return
        }
        val source = _selectedSource.value
        searchJob?.cancel()
        if (source == null) {
            _searchQuery.value = q
            _searchResults.value = CatalogState(error = SourceManager.NO_SOURCES_MESSAGE)
            return
        }
        _searchQuery.value = q
        _searchResults.value = CatalogState(isLoadingInitial = true)
        searchJob = viewModelScope.launch {
            try {
                val results = source.search(q).distinctBy { it.id }
                ensureActive()
                _searchResults.value = if (emptyCatalogIsBlocked(results, source.baseUrl)) {
                    CatalogState(error = BROWSER_CHECK_MESSAGE)
                } else {
                    CatalogState(items = results, endReached = true)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("BrowseVM", "[${source.id}] search failed: ${e.message}")
                ensureActive()
                _searchResults.value = CatalogState(error = catalogErrorMessage(e, source.baseUrl))
            }
        }
    }

    fun retrySearch() {
        _searchQuery.value?.let { search(it) }
    }

    /** Leaves search mode; the browse list and its loaded pages are untouched. */
    fun clearSearch() {
        searchJob?.cancel()
        _searchQuery.value = null
        _searchResults.value = CatalogState()
    }

    fun togglePin(sourceId: String) {
        val updated = _pinnedSourceIds.value.toMutableSet().apply {
            if (!add(sourceId)) remove(sourceId)
        }
        _pinnedSourceIds.value = updated
        prefs.edit().putStringSet(PREF_PINNED, updated).apply()
    }

    fun selectCategory(value: String?) = applyFilter { _selectedCategory.value = value }
    fun selectOrderBy(value: String?) = applyFilter { _selectedOrderBy.value = value }
    fun selectTag(value: String?) = applyFilter { _selectedTag.value = value }

    private inline fun applyFilter(update: () -> Unit) {
        update()
        reload()
    }

    fun reload() {
        loadJob?.cancel()
        page = 0
        _catalog.value = CatalogState(isLoadingInitial = true)
        loadNextPage()
    }

    /** Called by the grid when the user nears the bottom. */
    fun loadMore() {
        val state = _catalog.value
        if (state.isLoadingInitial || state.isLoadingMore || state.endReached) return
        // After a failed page, wait for an explicit retry rather than re-firing on every scroll.
        if (state.loadMoreError != null) return
        _catalog.value = state.copy(isLoadingMore = true)
        loadNextPage()
    }

    /** Retries the page that failed after the first one. */
    fun retryLoadMore() {
        val state = _catalog.value
        if (state.isLoadingInitial || state.isLoadingMore || state.loadMoreError == null) return
        _catalog.value = state.copy(isLoadingMore = true, loadMoreError = null)
        loadNextPage()
    }

    private fun loadNextPage() {
        val source = _selectedSource.value ?: run {
            _catalog.value = CatalogState(error = SourceManager.NO_SOURCES_MESSAGE)
            return
        }
        val nextPage = page + 1
        loadJob = viewModelScope.launch {
            try {
                val newItems = fetchPage(source, nextPage)
                ensureActive() // a cancelled load must not overwrite state after reload()
                if (nextPage == 1 && emptyCatalogIsBlocked(newItems, source.baseUrl)) {
                    _catalog.value = CatalogState(error = BROWSER_CHECK_MESSAGE)
                    return@launch
                }
                page = nextPage
                val existing = _catalog.value.items
                val existingIds = existing.mapTo(HashSet()) { it.id }
                // Sites sometimes repeat entries across pages; dedupe by id.
                val appended = newItems.filter { it.id !in existingIds }
                _catalog.value = CatalogState(
                    items = existing + appended,
                    // Empty page OR fully-duplicate page = exhausted. Without
                    // the duplicate check, sites that clamp out-of-range pages
                    // to their last page would loop forever.
                    endReached = newItems.isEmpty() || appended.isEmpty(),
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("BrowseVM", "[${source.id}] page $nextPage failed: ${e.message}")
                ensureActive()
                val friendly = catalogErrorMessage(e, source.baseUrl)
                val existing = _catalog.value.items
                _catalog.value = CatalogState(
                    items = existing,
                    error = if (existing.isEmpty()) friendly else null,
                    loadMoreError = if (existing.isNotEmpty()) friendly else null,
                )
            }
        }
    }

    private suspend fun fetchPage(source: Source, page: Int): List<NovelPreview> {
        return if (source is BrowseSource && source.canBrowse) {
            source.browse(
                page = page,
                category = _selectedCategory.value,
                orderBy = _selectedOrderBy.value,
                tag = _selectedTag.value,
            )
        } else {
            source.getPopular(page)
        }
    }

    // ── Helpers ──────────────────────────────────────────────────

    private fun presetsOf(source: Source?): List<BrowsePreset> =
        source?.let { sourcePrefs.presets(it.id) }.orEmpty()

    private fun filtersOf(source: Source?): BrowseFilters =
        if (source is BrowseSource && source.canBrowse) source.filters else BrowseFilters()

    private fun restoreLastSource(): Source? {
        val lastId = prefs.getString(PREF_LAST_SOURCE, null)
        return SourceManager.getAllSources().let { sources ->
            sources.find { it.id == lastId } ?: sources.firstOrNull()
        }
    }

    private fun recordRecent(sourceId: String) {
        val updated = (listOf(sourceId) + _recentSourceIds.value.filter { it != sourceId })
            .take(MAX_RECENTS)
        _recentSourceIds.value = updated
        prefs.edit().putString(PREF_RECENTS, updated.joinToString(",")).apply()
    }

    companion object {
        // Same file as SearchViewModel's picker prefs — pins/recents shared.
        private const val PREFS_NAME = "source_picker_prefs"
        private const val PREF_PINNED = "pinned_source_ids"
        private const val PREF_RECENTS = "recent_source_ids"
        private const val PREF_LAST_SOURCE = "browse_last_source"
        private const val MAX_RECENTS = 5

        fun provideFactory(appContext: Context): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return BrowseViewModel(appContext.applicationContext) as T
                }
            }
        }
    }
}