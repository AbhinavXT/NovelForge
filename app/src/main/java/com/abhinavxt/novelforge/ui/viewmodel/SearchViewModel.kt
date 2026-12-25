package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.catalog.CatalogPrefs
import com.abhinavxt.novelforge.data.catalog.Catalogs
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.discovery.SaveResult
import com.abhinavxt.novelforge.data.discovery.SavedSearchRepository
import com.abhinavxt.novelforge.data.recs.RecPrefs
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.SourcePrefs
import com.abhinavxt.novelforge.data.source.SearchTypeFilter
import com.abhinavxt.novelforge.data.source.filterSourcesByType
import com.abhinavxt.novelforge.data.source.globalSearchSources
import com.abhinavxt.novelforge.data.source.sourceIsComic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One source's slice of a global (all-sources) search. */
data class SourceResults(
    val sourceName: String,
    val sourceId: String,
    val novels: List<NovelPreview>
)

sealed interface SearchUiState {
    object Initial : SearchUiState
    object Loading : SearchUiState
    data class Success(val novels: List<NovelPreview>) : SearchUiState

    /**
     * Global search, grouped by source and filled in as sources answer: [searching] of [total]
     * are still running; [problems] couldn't be searched; [emptyCount] found nothing.
     */
    data class SuccessGrouped(
        val groups: List<SourceResults>,
        /** The same results merged by book (see [buildTitleGroups]). */
        val titleGroups: List<TitleGroup> = emptyList(),
        val searching: Int = 0,
        val total: Int = groups.size,
        val problems: List<SourceProblem> = emptyList(),
        val emptyCount: Int = 0,
    ) : SearchUiState

    data class Error(val message: String) : SearchUiState
}

/** Where the per-source "Popular" list is: loading, shown (possibly empty) or failed. */
sealed interface PopularStatus {
    object Loading : PopularStatus
    object Loaded : PopularStatus
    data class Error(val message: String) : PopularStatus
}

fun saveResultMessage(r: SaveResult): String = when (r) {
    SaveResult.SAVED -> "Saved. You will be told about new matches."
    SaveResult.UPDATED -> "Saved search updated"
    SaveResult.DUPLICATE -> "Already saved"
    SaveResult.LIMIT -> "You can save up to ${SavedSearchRepository.MAX_WATCHES} searches."
}

/** State of the "Try other titles" chip of a global search. */
sealed interface AltTitlesUi {
    object Idle : AltTitlesUi
    object Searching : AltTitlesUi
    /** The titles found and searched; empty when the catalogs knew no other title. */
    data class Done(val titles: List<String>, val timedOut: Boolean = false) : AltTitlesUi
}

class AltTitleResult(val titles: List<String>, val timedOut: Boolean)

/**
 * The one door to the public catalogs for Search. [titles] makes no call at all while the catalogs are off, and is
 * only ever called from an explicit tap (never while typing or on opening a screen).
 */
class AltTitleLookup(
    private val enabled: () -> Boolean,
    private val lookup: suspend (title: String, comic: Boolean) -> List<String>,
    private val timeoutMs: Long = LOOKUP_TIMEOUT_MS,
) {
    suspend fun titles(query: String, comic: Boolean): List<String> = lookupTitles(query, comic).titles

    /** [titles] plus whether the lookup ran out of time. Runs off the calling thread and is cancellable. */
    suspend fun lookupTitles(query: String, comic: Boolean): AltTitleResult {
        if (!enabled()) return AltTitleResult(emptyList(), false)
        return try {
            // Catalog work (disk cache, client setup, network) never runs on the caller's (main) thread.
            val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { lookup(query, comic).take(MAX_ALT_SEARCHES) }
            }
            if (found == null) AltTitleResult(emptyList(), true) else AltTitleResult(found, false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AltTitleResult(emptyList(), false)
        }
    }

    companion object {
        const val MAX_ALT_SEARCHES = 3
        /** The whole catalog lookup (both catalogs, including the rate-limit gap) must finish within this. */
        const val LOOKUP_TIMEOUT_MS = 25_000L
    }
}

/** Results of the main query plus the extra books found under other titles, merged per source (by id, main ones first). */
fun mergeAltResults(main: List<SourceSearchResult>, extra: Map<String, List<NovelPreview>>): List<SourceSearchResult> {
    if (extra.isEmpty()) return main
    return main.map { r ->
        val more = extra[r.sourceId].orEmpty()
        val found = r.status as? SourceSearchStatus.Found
        when {
            more.isEmpty() -> r
            found != null -> r.copy(status = SourceSearchStatus.Found((found.novels + more).distinctBy { it.id }))
            r.status === SourceSearchStatus.Empty -> r.copy(status = SourceSearchStatus.Found(more.distinctBy { it.id }))
            else -> r
        }
    }
}

class SearchViewModel(
    private val repository: NovelRepository,
    appContext: android.content.Context
) : ViewModel() {

    // Application context only (provided by the factory) — safe to hold.
    private val prefs = appContext.applicationContext
        .getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow<SearchUiState>(SearchUiState.Initial)
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private var searchJob: Job? = null
    private val searchGeneration = SearchGeneration()
    // Set when a source was opened to search straight away: its popular list loads only if the query is cleared.
    private var popularPending = false
    private var popularJob: Job? = null  // Track popular novels loading job

    private val _popularNovels = MutableStateFlow<List<NovelPreview>>(emptyList())
    val popularNovels: StateFlow<List<NovelPreview>> = _popularNovels.asStateFlow()

    private val _popularStatus = MutableStateFlow<PopularStatus>(PopularStatus.Loading)
    val popularStatus: StateFlow<PopularStatus> = _popularStatus.asStateFlow()

    // Source selection
    private val _selectedSource = MutableStateFlow(SourceManager.getDefaultSource())
    /** Null when no source is installed. */
    val selectedSource: StateFlow<Source?> = _selectedSource.asStateFlow()

    // A getter, not a snapshot: plugins can be installed while this ViewModel lives.
    val availableSources: List<Source> get() = SourceManager.getAllSources()

    // ── Source picker: pinned + recently used (persisted) ────────
    // Stored ids are filtered against availableSources at read time, so
    // entries for removed sources are silently dropped.
    private val _pinnedSourceIds = MutableStateFlow(
        prefs.getStringSet(PREF_PINNED, emptySet())!!.toSet()
    )
    val pinnedSourceIds: StateFlow<Set<String>> = _pinnedSourceIds.asStateFlow()

    private val sourcePrefs = SourcePrefs(appContext)

    // Search all scope: sources excluded from it, and whether only pinned ones run.
    private val _excludedSourceIds = MutableStateFlow(sourcePrefs.excludedIds())
    val excludedSourceIds: StateFlow<Set<String>> = _excludedSourceIds.asStateFlow()

    private val _pinnedOnly = MutableStateFlow(sourcePrefs.pinnedOnly)
    val pinnedOnly: StateFlow<Boolean> = _pinnedOnly.asStateFlow()

    fun toggleExcluded(sourceId: String) {
        val updated = _excludedSourceIds.value.toMutableSet().apply {
            if (!add(sourceId)) remove(sourceId)
        }
        _excludedSourceIds.value = updated
        sourcePrefs.setExcludedIds(updated)
    }

    private val _searchType = MutableStateFlow(sourcePrefs.searchType)
    val searchType: StateFlow<SearchTypeFilter> = _searchType.asStateFlow()

    fun setSearchType(value: SearchTypeFilter) {
        if (_searchType.value == value) return
        _searchType.value = value
        sourcePrefs.searchType = value
        if (_allSourcesMode.value && _searchQuery.value.isNotBlank()) searchNow()
    }

    // Search all: one card per book ("By title") or one list per source.
    private val _byTitle = MutableStateFlow(sourcePrefs.searchByTitle)
    val byTitle: StateFlow<Boolean> = _byTitle.asStateFlow()

    fun setByTitle(value: Boolean) {
        if (_byTitle.value == value) return
        _byTitle.value = value
        sourcePrefs.searchByTitle = value
    }

    // Cross-source filters (remembered) and the details fetched by "Check details" for this search.
    private val _filters = MutableStateFlow(decodeCrossFilters(sourcePrefs.crossFiltersJson))
    val filters: StateFlow<CrossFilters> = _filters.asStateFlow()

    fun setFilters(value: CrossFilters) {
        _filters.value = value
        // The sheet changes this on every keystroke: keep state immediate, write once it settles.
        saveFiltersJob?.cancel()
        saveFiltersJob = viewModelScope.launch {
            delay(400)
            sourcePrefs.crossFiltersJson = encodeCrossFilters(value)
        }
    }
    private var saveFiltersJob: Job? = null

    override fun onCleared() {
        // viewModelScope is cancelled before this runs: write the last value now.
        sourcePrefs.crossFiltersJson = encodeCrossFilters(_filters.value)
    }

    private fun cancelCheck() {
        checkJob?.cancel()
        _checking.value = false
    }

    private val _checkedDetails = MutableStateFlow<Map<String, CheckedDetails>>(emptyMap())
    val checkedDetails: StateFlow<Map<String, CheckedDetails>> = _checkedDetails.asStateFlow()
    // Books whose page could not be read (Cloudflare, timeout, network): offered again on the next tap, after the untried ones.
    private val _checkFailed = MutableStateFlow<Set<String>>(emptySet())
    val checkFailed: StateFlow<Set<String>> = _checkFailed.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()
    private var checkJob: Job? = null

    /**
     * "Check details": opens the page of each of [entries] (at most [CHECK_DETAILS_CAP], four at
     * once, [CHECK_TIMEOUT_MS] each) to fill in status, chapter count and genres. Runs only when the
     * user taps it. A site asking for a Cloudflare check is skipped; a failed page stays unknown.
     */
    fun checkDetails(entries: List<GroupEntry>) {
        if (_checking.value) return
        val gen = searchGeneration.current()
        val todo = entries.distinctBy { it.preview.id }.take(CHECK_DETAILS_CAP)
        if (todo.isEmpty()) return
        _checking.value = true
        checkJob = viewModelScope.launch {
            try {
                val gate = kotlinx.coroutines.sync.Semaphore(4)
                kotlinx.coroutines.coroutineScope {
                    todo.forEach { entry ->
                        launch {
                            gate.acquire()
                            try {
                                val d = fetchDetails(entry)
                                if (searchGeneration.isCurrent(gen)) {
                                    if (d != null) {
                                        _checkedDetails.value = _checkedDetails.value + (entry.preview.id to d)
                                        _checkFailed.value = _checkFailed.value - entry.preview.id
                                    } else {
                                        _checkFailed.value = _checkFailed.value + entry.preview.id
                                    }
                                }
                            } finally {
                                gate.release()
                            }
                        }
                    }
                }
            } finally {
                if (checkJob === coroutineContext[Job]) _checking.value = false
            }
        }.also { job -> job.invokeOnCompletion { if (checkJob === job) _checking.value = false } }
    }

    private suspend fun fetchDetails(entry: GroupEntry): CheckedDetails? {
        val source = SourceManager.getSource(entry.sourceId) ?: return null
        val probe = com.abhinavxt.novelforge.data.source.net.BrowserCheck.Probe()
        return try {
            val novel = withContext(Dispatchers.IO + com.abhinavxt.novelforge.data.source.net.BrowserCheck.element(probe)) {
                kotlinx.coroutines.withTimeoutOrNull(CHECK_TIMEOUT_MS) {
                    source.getNovelDetails(SourceManager.constructNovelUrl(entry.preview.id))
                }
            }
            if (novel == null || probe.hit) null
            else CheckedDetails(novel.status.ifBlank { null }, novel.chapters.size.takeIf { it > 0 }, novel.genres)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    fun setPinnedOnly(value: Boolean) {
        if (_pinnedOnly.value == value) return
        _pinnedOnly.value = value
        sourcePrefs.pinnedOnly = value
        // The scope changed: rerun the current global search.
        if (_allSourcesMode.value && _searchQuery.value.isNotBlank()) searchNow()
    }

    private val _recentSourceIds = MutableStateFlow(loadRecents())
    val recentSourceIds: StateFlow<List<String>> = _recentSourceIds.asStateFlow()

    fun togglePin(sourceId: String) {
        val updated = _pinnedSourceIds.value.toMutableSet().apply {
            if (!add(sourceId)) remove(sourceId)
        }
        _pinnedSourceIds.value = updated
        prefs.edit().putStringSet(PREF_PINNED, updated).apply()
    }

    private fun loadRecents(): List<String> =
        prefs.getString(PREF_RECENTS, "")!!
            .split(',')
            .filter { it.isNotBlank() }

    private fun recordRecent(sourceId: String) {
        val updated = (listOf(sourceId) + _recentSourceIds.value.filter { it != sourceId })
            .take(MAX_RECENTS)
        _recentSourceIds.value = updated
        prefs.edit().putString(PREF_RECENTS, updated.joinToString(",")).apply()
    }

    // ── Global search mode (Phase 7) ─────────────────────────────
    // When true, searches fan out to every source concurrently and
    // results render grouped by source.
    private val _allSourcesMode = MutableStateFlow(false)
    val allSourcesMode: StateFlow<Boolean> = _allSourcesMode.asStateFlow()

    fun selectAllSources() {
        if (_allSourcesMode.value) return
        searchJob?.cancel()
        cancelGlobalRetries()
        popularJob?.cancel()
        cancelCheck()
        _allSourcesMode.value = true
        _searchQuery.value = ""
        _uiState.value = SearchUiState.Initial
        _popularNovels.value = emptyList()
    }

    // ── Global search: one entry per source, final ones in the order they arrived ──
    private val globalSearcher = GlobalSearcher(
        maxConcurrent = globalSearchConcurrency(
            (appContext.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)
                ?.isLowRamDevice == true
        ),
        search = { source, q -> repository.searchNovels(q, source = source) }
    )
    private var globalResults: List<SourceSearchResult> = emptyList()
    private var globalSources: List<Source> = emptyList()
    // Books found under other titles, by source id, and the alias map that folds them into the main groups.
    private var altExtra: Map<String, List<NovelPreview>> = emptyMap()
    private var altAliases: Map<String, String> = emptyMap()
    private var altJob: Job? = null

    private class GlobalSnapshot(
        val gen: Int,
        val results: List<SourceSearchResult>,
        val pinned: Set<String>,
        val aliases: Map<String, String>,
        val types: Map<String, String>,
    )

    // Cache of normalized titles, used only by the publisher's single consumer, so each arrival does incremental work.
    private val normMemo = HashMap<String, String>()
    // The generation globalResults belong to, so a queued publish never pairs a new generation with the previous search's list.
    private var globalResultsGen = -1
    private val globalPublisher = LatestPublisher<GlobalSnapshot, SearchUiState.SuccessGrouped>(
        scope = viewModelScope,
        snapshot = {
            GlobalSnapshot(globalResultsGen, mergeAltResults(globalResults, altExtra), _pinnedSourceIds.value, altAliases, globalTypes)
        },
        compute = { s -> buildGlobalState(s.results, s.pinned, { id -> s.types[id] ?: "NOVEL" }, s.aliases, normMemo) },
        isCurrent = { s -> _allSourcesMode.value && searchGeneration.isCurrent(s.gen) },
        assign = { _uiState.value = it },
    )

    private val appCtx = appContext.applicationContext
    private val altLookup = AltTitleLookup(
        enabled = { CatalogPrefs(appCtx).enabled },
        lookup = { t, comic -> Catalogs.altTitles(appCtx).lookup(t, comic) },
    )

    private val _altTitles = MutableStateFlow<AltTitlesUi>(AltTitlesUi.Idle)
    val altTitles: StateFlow<AltTitlesUi> = _altTitles.asStateFlow()

    private val _catalogsEnabled = MutableStateFlow(CatalogPrefs(appCtx).enabled)
    /** The Settings switch for the public catalogs; re-read by [refreshCatalogs] when the screen is shown. */
    val catalogsEnabled: StateFlow<Boolean> = _catalogsEnabled.asStateFlow()
    fun refreshCatalogs() { _catalogsEnabled.value = CatalogPrefs(appCtx).enabled }

    /**
     * "Try other titles": looks up other titles of the searched book (only the query is sent, only with the catalogs
     * on) and searches the same sources for up to three of them. Runs on an explicit tap only.
     */
    fun tryOtherTitles() {
        val query = globalQuery
        if (!_allSourcesMode.value || query.isBlank() || _altTitles.value is AltTitlesUi.Searching) return
        refreshCatalogs()
        if (!_catalogsEnabled.value) return
        val gen = searchGeneration.current()
        altJob?.cancel()
        _altTitles.value = AltTitlesUi.Searching
        altJob = viewModelScope.launch {
            val comic = globalSources.isNotEmpty() && globalSources.all { globalTypes[it.id] == "MANGA" } ||
                _searchType.value == SearchTypeFilter.COMICS
            val result = altLookup.lookupTitles(query, comic)
            if (!searchGeneration.isCurrent(gen)) return@launch
            if (result.timedOut) _altTitles.value = AltTitlesUi.Done(emptyList(), timedOut = true)
            else searchAltTitles(result.titles, gen)
        }
    }

    // ── Save this search: the query, the type and the current filters go to the saved searches ──
    private val _saveMessage = MutableStateFlow<String?>(null)
    val saveMessage: StateFlow<String?> = _saveMessage.asStateFlow()
    /** True when the field text is the query of the last global search (what "Save this search" would save). */
    fun canSaveSearch(text: String): Boolean = globalQuery.isNotBlank() && text.trim() == globalQuery.trim()
    fun saveMessageShown() { _saveMessage.value = null }

    fun saveSearch() {
        // Only what the user sees and has searched: the text must match the last global search.
        val query = globalQuery.trim()
        if (query.isEmpty() || query != _searchQuery.value.trim()) return
        val filters = _filters.value
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                SavedSearchRepository.get(appCtx).saveQuery(query, _searchType.value, if (filters.active) encodeCrossFilters(filters) else null)
            }
            _saveMessage.value = saveResultMessage(result)
        }
    }

    // ── Surprise me: one random book from a source's popular list (installed sources only, no catalogs) ──
    private val _surprise = MutableStateFlow<SurpriseOutcome?>(null)
    val surprise: StateFlow<SurpriseOutcome?> = _surprise.asStateFlow()
    private val _surprising = MutableStateFlow(false)
    val surprising: StateFlow<Boolean> = _surprising.asStateFlow()
    fun surpriseHandled() { _surprise.value = null }

    /**
     * Picks a book at random: from the selected source's popular list, or in all-sources mode from page 1 to 3 of
     * the popular list of a random source of the current type. Library books and Not interested ones are left out.
     */
    fun surpriseMe() {
        if (_surprising.value) return
        _surprising.value = true
        viewModelScope.launch {
            try {
                val excl = withContext(Dispatchers.IO) { loadSurpriseExclusions(AppDatabase.getDatabase(appCtx), RecPrefs(appCtx).adultSources) }
                val pick = if (_allSourcesMode.value) pickFromRandomSources(excl) else {
                    val src = _selectedSource.value ?: run { _surprise.value = SurpriseOutcome.Nothing; return@launch }
                    val comic = withContext(Dispatchers.Default) { sourceIsComic(src) == true }
                    val list = _popularNovels.value.ifEmpty { fetchPopularWithTimeout(src, 1) ?: run { _surprise.value = SurpriseOutcome.TimedOut; return@launch } }
                    pickSurprise(list, { if (comic) "MANGA" else "NOVEL" }, excl)
                }
                _surprise.value = pick?.let { SurpriseOutcome.Pick(it) } ?: SurpriseOutcome.Nothing
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _surprise.value = SurpriseOutcome.Nothing
            } finally {
                _surprising.value = false
            }
        }
    }

    /** The popular list of [src], or null on a timeout or failure. */
    private suspend fun fetchPopularWithTimeout(src: Source, page: Int): List<NovelPreview>? = try {
        withContext(Dispatchers.IO) { kotlinx.coroutines.withTimeoutOrNull(CHECK_TIMEOUT_MS) { repository.getPopularNovels(page, src) } }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun pickFromRandomSources(excl: SurpriseExclusions): NovelPreview? {
        val adult = RecPrefs(appCtx).adultSources
        val nsfw = PluginManager.installed.value.filter { it.nsfw }.map { it.sourceId }.toSet()
        val candidates = withContext(Dispatchers.Default) {
            filterSourcesByType(
                availableSources.filter { it.id !in _excludedSourceIds.value && (adult || it.id !in nsfw) },
                _searchType.value, ::sourceIsComic,
            ).map { it to (sourceIsComic(it) == true) }
        }.shuffled().take(SURPRISE_SOURCE_TRIES)
        for ((src, comic) in candidates) {
            val list = try {
                withContext(Dispatchers.IO) {
                    kotlinx.coroutines.withTimeoutOrNull(CHECK_TIMEOUT_MS) { repository.getPopularNovels((1..3).random(), src) }
                }.orEmpty()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            pickSurprise(list, { if (comic) "MANGA" else "NOVEL" }, excl)?.let { return it }
        }
        return null
    }

    /** Searches [titles] over the current sources, one title after the other, and folds the books into the groups. */
    private suspend fun searchAltTitles(titles: List<String>, gen: Int) {
        val query = globalQuery
        altAliases = aliasMap(query, titles)
        if (titles.isNotEmpty()) publishGlobal()
        for (t in titles) {
            if (!searchGeneration.isCurrent(gen)) return
            globalSearcher.search(globalSources, t).collect { r ->
                val found = (r.status as? SourceSearchStatus.Found)?.novels.orEmpty()
                if (found.isNotEmpty() && searchGeneration.isCurrent(gen)) {
                    altExtra = altExtra + (r.sourceId to ((altExtra[r.sourceId].orEmpty() + found).distinctBy { it.id }))
                    publishGlobal()
                }
            }
        }
        if (searchGeneration.isCurrent(gen)) _altTitles.value = AltTitlesUi.Done(titles)
    }
    // Content type per source of the current global search ("MANGA" or "NOVEL"), read off the main thread.
    private var globalTypes: Map<String, String> = emptyMap()
    private var globalQuery = ""
    private val globalRetryJobs = mutableListOf<Job>()

    init {
        loadPopularNovels()
        // Other screens ask for a global search through SearchRequests.
        viewModelScope.launch {
            SearchRequests.pending.collect { req ->
                if (req == null) return@collect
                SearchRequests.pending.value = null
                selectAllSources()
                req.type?.let { setSearchType(it) }
                onSearchQueryChange(req.query)
                searchNow()
                // Titles that came with the request (a chart entry, "Find elsewhere") need no catalog call.
                val alts = req.altTitles.filter { it.isNotBlank() }.take(AltTitleLookup.MAX_ALT_SEARCHES)
                if (alts.isNotEmpty()) {
                    val job = searchJob
                    // Becomes altJob once the search has finished (starting a search resets altJob), so a newer search cancels it.
                    viewModelScope.launch {
                        job?.join()
                        if (job?.isCancelled == true) return@launch
                        altJob = coroutineContext[Job]
                        val gen = searchGeneration.current()
                        _altTitles.value = AltTitlesUi.Searching
                        searchAltTitles(alts.take(AltTitleLookup.MAX_ALT_SEARCHES), gen)
                    }
                }
            }
        }
        // Saving a source's settings makes its popular list and results stale.
        viewModelScope.launch {
            SourceManager.sourceChanges.collect { id ->
                if (!_allSourcesMode.value && id == _selectedSource.value?.id) {
                    loadPopularNovels()
                    if (_searchQuery.value.isNotBlank()) searchNow()
                }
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
        val next = SourceManager.getDefaultSource()
        if (next === current) return
        popularJob?.cancel()
        _selectedSource.value = next
        _popularNovels.value = emptyList()
        if (!_allSourcesMode.value) {
            // An all-sources search doesn't depend on the selected source, so it keeps running.
            searchJob?.cancel()
            _searchQuery.value = ""
            _uiState.value = SearchUiState.Initial
            loadPopularNovels()
        }
    }

    fun retryPopular() = loadPopularNovels()

    fun selectSource(source: Source, loadPopular: Boolean = true) {
        // Track recency even for a re-select — "used" is what matters.
        recordRecent(source.id)

        // Re-selecting the same source is a no-op — unless we're leaving
        // all-sources mode, where it's a real mode switch.
        if (!_allSourcesMode.value && _selectedSource.value?.id == source.id) return
        _allSourcesMode.value = false

        // Cancel any ongoing requests
        cancelCheck()
        searchJob?.cancel()
        cancelGlobalRetries()
        popularJob?.cancel()

        _selectedSource.value = source
        _searchQuery.value = ""
        _uiState.value = SearchUiState.Initial
        _popularNovels.value = emptyList()
        if (loadPopular) loadPopularNovels() else popularPending = true
    }

    private fun loadPopularNovels() {
        // Cancel previous popular novels request
        popularJob?.cancel()
        popularPending = false

        // Keep the previous list on screen while reloading; the screen shows a progress bar over it.
        _popularStatus.value = PopularStatus.Loading
        popularJob = viewModelScope.launch {
            // Capture the source at the start of the request
            val requestSource = _selectedSource.value ?: run {
                _popularNovels.value = emptyList()
                _popularStatus.value = PopularStatus.Error(SourceManager.NO_SOURCES_MESSAGE)
                return@launch
            }

            try {
                val novels = repository.getPopularNovels(source = requestSource)
                ensureActive()

                // Only update if source hasn't changed during the request
                if (_selectedSource.value?.id == requestSource.id) {
                    _popularNovels.value = novels
                    _popularStatus.value = if (emptyCatalogIsBlocked(novels, requestSource.baseUrl)) {
                        PopularStatus.Error(BROWSER_CHECK_MESSAGE)
                    } else PopularStatus.Loaded
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Error", e)
                ensureActive()
                if (_selectedSource.value?.id == requestSource.id) {
                    _popularNovels.value = emptyList()
                    _popularStatus.value = PopularStatus.Error(catalogErrorMessage(e, requestSource.baseUrl))
                }
            }
        }
    }

    fun onSearchQueryChange(query: String) {
        _searchQuery.value = query

        searchJob?.cancel()

        if (query.isBlank()) {
            // Invalidate any search still running outside searchJob (e.g. a settings reload).
            searchGeneration.invalidate()
            cancelGlobalRetries()
            cancelCheck()
            if (popularPending && !_allSourcesMode.value) loadPopularNovels()
            _uiState.value = SearchUiState.Initial
            return
        }

        searchJob = viewModelScope.launch {
            delay(500)
            performSearch(query)
        }
    }

    fun searchNow() {
        val query = _searchQuery.value
        if (query.isBlank()) return

        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            performSearch(query)
        }
    }

    private suspend fun performSearch(query: String) {
        if (_allSourcesMode.value) {
            performGlobalSearch(query)
            return
        }

        _uiState.value = SearchUiState.Loading

        // Capture the source and a generation at the start of the request
        val requestSource = _selectedSource.value ?: run {
            _uiState.value = SearchUiState.Error(SourceManager.NO_SOURCES_MESSAGE)
            return
        }
        val gen = searchGeneration.begin()

        try {
            val results = repository.searchNovels(query, source = requestSource)
            currentCoroutineContext().ensureActive()

            // Only update if neither the source nor the search has changed during the request
            if (_selectedSource.value?.id == requestSource.id && searchGeneration.isCurrent(gen)) {
                _uiState.value = if (emptyCatalogIsBlocked(results, requestSource.baseUrl)) {
                    SearchUiState.Error(BROWSER_CHECK_MESSAGE)
                } else if (results.isEmpty()) {
                    SearchUiState.Success(emptyList())
                } else {
                    SearchUiState.Success(results)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (_selectedSource.value?.id == requestSource.id && searchGeneration.isCurrent(gen)) {
                _uiState.value = SearchUiState.Error(catalogErrorMessage(e, requestSource.baseUrl))
            }
        }
    }


    /** Regroups the latest results on a background thread; always the newest state wins (see [LatestPublisher]). */
    private fun publishGlobal() = globalPublisher.request()

    private fun replaceGlobal(result: SourceSearchResult) {
        globalResults = globalResults.filter { it.sourceId != result.sourceId } + result
        publishGlobal()
    }

    /** Pinned sources, then recently used, then the rest: the ones the user cares about start first. */
    private fun globalSearchOrder(sources: List<Source>): List<Source> {
        val pinned = _pinnedSourceIds.value
        val recent = _recentSourceIds.value
        return sources.sortedWith(
            compareBy<Source>({ it.id !in pinned }, { recent.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } })
        )
    }

    private fun cancelGlobalRetries() {
        globalRetryJobs.forEach { it.cancel() }
        globalRetryJobs.clear()
    }

    /**
     * Fan-out search across every source (see [GlobalSearcher]). Each source's group is shown as
     * soon as it answers; a slow, failing or challenged source is listed with a Retry or Open
     * instead of holding up the rest.
     */
    private suspend fun performGlobalSearch(query: String) {
        cancelGlobalRetries()
        val gen = searchGeneration.begin()
        cancelCheck()
        _checkedDetails.value = emptyMap()
        _checkFailed.value = emptySet()
        altJob?.cancel()
        altExtra = emptyMap()
        altAliases = emptyMap()
        _altTitles.value = AltTitlesUi.Idle
        val type = _searchType.value
        // Reading a plugin's type may compile its script: off the main thread.
        val sources = globalSearchOrder(
            withContext(Dispatchers.Default) {
                filterSourcesByType(
                    globalSearchSources(
                        availableSources, { it.id },
                        _pinnedSourceIds.value, _excludedSourceIds.value, _pinnedOnly.value,
                    ), type, ::sourceIsComic,
                )
            }
        )
        globalTypes = withContext(Dispatchers.Default) {
            sources.associate { it.id to if (sourceIsComic(it) == true) "MANGA" else "NOVEL" }
        }
        globalQuery = query
        globalSources = sources
        globalResults = sources.map { SourceSearchResult(it.id, it.name, SourceSearchStatus.Searching) }
        globalResultsGen = gen
        publishGlobal()

        val started = System.currentTimeMillis()
        globalSearcher.search(sources, query).collect { result ->
            Logger.d(TAG, "${System.currentTimeMillis() - started}ms [${result.sourceName}] ${result.status.summary()}")
            // Ignore stale results if the user left all-sources mode or searched again
            if (_allSourcesMode.value && searchGeneration.isCurrent(gen)) replaceGlobal(result)
        }
        Logger.d(TAG, "all ${sources.size} sources in ${System.currentTimeMillis() - started}ms")
    }

    /** Searches one source of the current global search again. */
    fun retryGlobalSource(sourceId: String) {
        if (!_allSourcesMode.value) return
        val source = SourceManager.getSource(sourceId) ?: return
        val gen = searchGeneration.current()
        val query = globalQuery
        // A row that needed a browser check solves it in the foreground on retry instead of probing again.
        val blocked = globalResults.any { it.sourceId == sourceId && it.status == SourceSearchStatus.NeedsBrowserCheck }
        replaceGlobal(SourceSearchResult(source.id, source.name, SourceSearchStatus.Searching))
        globalRetryJobs += viewModelScope.launch {
            val result = globalSearcher.searchOne(source, query, probe = !blocked)
            if (_allSourcesMode.value && searchGeneration.isCurrent(gen)) replaceGlobal(result)
        }
    }

    /** Leaves global search for [sourceId] and runs the same query there, where a browser check can run. */
    fun openSourceWithQuery(sourceId: String) {
        val source = SourceManager.getSource(sourceId) ?: return
        val query = globalQuery
        // Search only: a popular-list request on the same plugin would queue the search behind it.
        selectSource(source, loadPopular = false)
        _searchQuery.value = query
        searchNow()
    }

    private fun SourceSearchStatus.summary(): String = when (this) {
        is SourceSearchStatus.Found -> "${novels.size} results"
        is SourceSearchStatus.Failed -> "failed: $message"
        else -> javaClass.simpleName
    }

    companion object {
        private const val TAG = "GlobalSearch"
        private const val PREFS_NAME = "source_picker_prefs"
        private const val PREF_PINNED = "pinned_source_ids"
        private const val PREF_RECENTS = "recent_source_ids"
        private const val MAX_RECENTS = 5
        private const val CHECK_TIMEOUT_MS = 10_000L
        private const val SURPRISE_SOURCE_TRIES = 3

        fun provideFactory(
            repository: NovelRepository,
            appContext: android.content.Context
        ): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SearchViewModel(repository, appContext.applicationContext) as T
                }
            }
        }
    }
}