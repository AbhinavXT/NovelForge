package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.ui.components.SkeletonNovelList
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import com.abhinavxt.novelforge.ui.viewmodel.TitleGroup
import com.abhinavxt.novelforge.ui.viewmodel.CrossFilters
import com.abhinavxt.novelforge.ui.viewmodel.CheckedDetails
import com.abhinavxt.novelforge.ui.viewmodel.applyFilters
import com.abhinavxt.novelforge.ui.viewmodel.entriesToCheck
import com.abhinavxt.novelforge.ui.viewmodel.filterPreviews
import com.abhinavxt.novelforge.ui.viewmodel.withDetails
import com.abhinavxt.novelforge.ui.viewmodel.genresSeen
import com.abhinavxt.novelforge.data.Tags
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.ui.components.NoExtensions
import com.abhinavxt.novelforge.data.source.SearchTypeFilter
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.health.SourceHealthStore
import com.abhinavxt.novelforge.data.source.net.WebCookies
import com.abhinavxt.novelforge.ui.viewmodel.browserFetchOffer
import com.abhinavxt.novelforge.ui.viewmodel.isBrowserCheckMessage
import com.abhinavxt.novelforge.ui.components.OfflineBanner
import com.abhinavxt.novelforge.ui.components.SourcePickerSheet
import com.abhinavxt.novelforge.ui.viewmodel.PopularStatus
import com.abhinavxt.novelforge.ui.viewmodel.SearchUiState
import com.abhinavxt.novelforge.ui.viewmodel.SearchViewModel
import com.abhinavxt.novelforge.util.NetworkMonitor

@Composable
fun SearchScreen(
    repository: NovelRepository,
    onNovelClick: (NovelPreview) -> Unit,
    networkMonitor: NetworkMonitor,
    onBrowseClick: () -> Unit = {},
    onAnnasArchiveClick: (query: String) -> Unit = {},
    onCatalogsClick: () -> Unit = {},
    onLatestClick: () -> Unit = {},
    onChartsClick: () -> Unit = {},
    onWatchesClick: () -> Unit = {},
    onOpenWebView: (url: String, title: String) -> Unit = { _, _ -> },
    onNavigateToPlugins: () -> Unit = {},
    viewModel: SearchViewModel = viewModel(
        factory = SearchViewModel.provideFactory(
            repository,
            LocalContext.current.applicationContext
        )
    )
) {
    val uiState by viewModel.uiState.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val popularNovels by viewModel.popularNovels.collectAsState()
    val popularStatus by viewModel.popularStatus.collectAsState()
    val currentSource by viewModel.selectedSource.collectAsState()
    val allSourcesMode by viewModel.allSourcesMode.collectAsState()
    val byTitle by viewModel.byTitle.collectAsState()
    val filters by viewModel.filters.collectAsState()
    val checkedDetails by viewModel.checkedDetails.collectAsState()
    val checkFailed by viewModel.checkFailed.collectAsState()
    val checking by viewModel.checking.collectAsState()
    val altTitles by viewModel.altTitles.collectAsState()
    val catalogsEnabled by viewModel.catalogsEnabled.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { viewModel.refreshCatalogs() }
    val saveMessage by viewModel.saveMessage.collectAsState()
    val surprise by viewModel.surprise.collectAsState()
    val surprising by viewModel.surprising.collectAsState()
    val toastContext = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(saveMessage) {
        saveMessage?.let {
            android.widget.Toast.makeText(toastContext, it, android.widget.Toast.LENGTH_SHORT).show()
            viewModel.saveMessageShown()
        }
    }
    androidx.compose.runtime.LaunchedEffect(surprise) {
        when (val o = surprise) {
            null -> return@LaunchedEffect
            is com.abhinavxt.novelforge.ui.viewmodel.SurpriseOutcome.Pick -> onNovelClick(o.novel)
            com.abhinavxt.novelforge.ui.viewmodel.SurpriseOutcome.Nothing ->
                android.widget.Toast.makeText(toastContext, com.abhinavxt.novelforge.ui.viewmodel.SURPRISE_NOTHING_MESSAGE, android.widget.Toast.LENGTH_SHORT).show()
            com.abhinavxt.novelforge.ui.viewmodel.SurpriseOutcome.TimedOut ->
                android.widget.Toast.makeText(toastContext, com.abhinavxt.novelforge.ui.viewmodel.SURPRISE_TIMEOUT_MESSAGE, android.widget.Toast.LENGTH_SHORT).show()
        }
        viewModel.surpriseHandled()
    }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val keyboardController = LocalSoftwareKeyboardController.current

    // ── Outer column ──
    // No horizontal padding so the OfflineBanner spans full-width.
    // The original 16dp horizontal padding moves to the inner column
    // that wraps the search/results content.
    Column(modifier = Modifier.fillMaxSize()) {
        // ★ Offline banner — full width, slides in/out with network state.
        OfflineBanner(monitor = networkMonitor)

        // Inner column: original content with the horizontal + vertical
        // padding that used to be on the root Column.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            // Source selection: [All sources] [<current source> v]
            // The full list moved into SourcePickerSheet — a 36-chip LazyRow
            // was unscannable and the selected chip could sit off-screen.
            var showSourcePicker by rememberSaveable { mutableStateOf(false) }
            val pinnedIds by viewModel.pinnedSourceIds.collectAsState()
            val recentIds by viewModel.recentSourceIds.collectAsState()
            val excludedIds by viewModel.excludedSourceIds.collectAsState()
            val pinnedOnly by viewModel.pinnedOnly.collectAsState()
            val sourceHealth by SourceHealthStore.health.collectAsState()

            // The shortcuts wrap onto as many lines as they need, so none (Surprise me, Saved searches) sits off-screen.
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                // Browse leads to the filterable per-source catalog screen.
                FilterChip(
                    selected = false,
                    onClick = onBrowseClick,
                    label = { Text("Browse") }
                )
                FilterChip(
                    selected = false,
                    onClick = onLatestClick,
                    label = { Text("Latest") }
                )
                FilterChip(
                    selected = false,
                    onClick = onChartsClick,
                    label = { Text("Charts") }
                )
                FilterChip(
                    selected = false,
                    onClick = onWatchesClick,
                    label = { Text("Saved searches") }
                )
                FilterChip(
                    selected = false,
                    enabled = !surprising && currentSource != null,
                    onClick = { viewModel.surpriseMe() },
                    label = { Text(if (surprising) "Picking..." else "Surprise me") }
                )
                // Not a source like the others (whole EPUBs, not chapters), so
                // it opens its own screen, carrying over whatever was typed.
                FilterChip(
                    selected = false,
                    onClick = { onAnnasArchiveClick(searchQuery) },
                    label = { Text("Anna's Archive") }
                )
                FilterChip(
                    selected = false,
                    onClick = onCatalogsClick,
                    label = { Text("Catalogs") }
                )
            }
            // Everything below searches installed sources.
            val selectedSource = currentSource
            if (selectedSource == null) {
                NoExtensions(onNavigateToPlugins)
                return@Column
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                FilterChip(
                    selected = allSourcesMode,
                    onClick = { viewModel.selectAllSources() },
                    label = { Text("All sources") }
                )
                FilterChip(
                    selected = !allSourcesMode,
                    onClick = { showSourcePicker = true },
                    label = {
                        Text(
                            text = selectedSource.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = "Choose source"
                        )
                    }
                )
            }

            if (showSourcePicker) {
                SourcePickerSheet(
                    sources = viewModel.availableSources,
                    selectedSourceId = if (allSourcesMode) null else selectedSource.id,
                    pinnedIds = pinnedIds,
                    recentIds = recentIds,
                    health = sourceHealth,
                    onSelect = { source ->
                        viewModel.selectSource(source)
                        showSourcePicker = false
                    },
                    onTogglePin = { viewModel.togglePin(it) },
                    onDismiss = { showSourcePicker = false },
                    excludedIds = excludedIds,
                    onToggleExcluded = { viewModel.toggleExcluded(it) },
                )
            }

            if (allSourcesMode) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    FilterChip(
                        selected = !pinnedOnly,
                        onClick = { viewModel.setPinnedOnly(false) },
                        label = { Text("All") }
                    )
                    FilterChip(
                        selected = pinnedOnly,
                        onClick = { viewModel.setPinnedOnly(true) },
                        label = { Text("Pinned only") }
                    )
                }
                val searchType by viewModel.searchType.collectAsState()
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    listOf(
                        SearchTypeFilter.ALL to "Novels & comics",
                        SearchTypeFilter.NOVELS to "Novels",
                        SearchTypeFilter.COMICS to "Manga & comics",
                    ).forEach { (type, label) ->
                        FilterChip(
                            selected = searchType == type,
                            onClick = { viewModel.setSearchType(type) },
                            label = { Text(label) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = filters.active,
                        onClick = { showFilters = true },
                        label = { Text(if (filters.active) "Filters on" else "Filters") },
                    )
                    if (viewModel.canSaveSearch(searchQuery)) androidx.compose.material3.AssistChip(
                        onClick = viewModel::saveSearch,
                        label = { Text("Save this search") },
                    )
                }
                if (showFilters) {
                    val seen = (uiState as? SearchUiState.SuccessGrouped)?.titleGroups.orEmpty()
                    CrossFilterSheet(
                        filters = filters,
                        genreChoices = genresSeen(seen, checkedDetails),
                        onChange = viewModel::setFilters,
                        onDismiss = { showFilters = false },
                    )
                }
                if (pinnedOnly && pinnedIds.isEmpty()) {
                    Text(
                        "No pinned sources yet. Pin some from the source picker.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { viewModel.onSearchQueryChange(it) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(
                        if (allSourcesMode) "Search all sources..."
                        else "Search on ${selectedSource.name}...",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search"
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.onSearchQueryChange("") }) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = "Clear"
                            )
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        viewModel.searchNow()
                        keyboardController?.hide()
                    }
                )
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Content based on state
            when (val state = uiState) {
                is SearchUiState.Initial -> {
                    if (allSourcesMode) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "Search across all ${viewModel.availableSources.size} sources",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Copies of the same book from several sources are shown as one",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    } else if (popularNovels.isNotEmpty()) {
                        if (popularStatus == PopularStatus.Loading) {
                            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        Text(
                            text = "Popular on ${selectedSource.name}",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        NovelList(
                            novels = popularNovels,
                            onNovelClick = onNovelClick
                        )
                    } else when (val status = popularStatus) {
                        is PopularStatus.Error -> ErrorWithRetry(
                            message = status.message,
                            onRetry = { viewModel.retryPopular() },
                            onLoadThroughBrowser = browserFetchOffer(selectedSource)
                                ?.takeIf { isBrowserCheckMessage(status.message) }
                                ?.let { js -> { js.enableBrowserFetch(); viewModel.retryPopular() } },
                            onOpenWebView = WebCookies.siteUrlFor(selectedSource)
                                ?.takeIf { isBrowserCheckMessage(status.message) }
                                ?.let { site -> { onOpenWebView(site, selectedSource.name) } }
                        )
                        PopularStatus.Loaded -> Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Nothing popular on ${selectedSource.name} right now",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        PopularStatus.Loading -> SkeletonNovelList()
                    }
                }

                is SearchUiState.Loading -> {
                    SkeletonNovelList()
                }

                is SearchUiState.Success -> {
                    if (state.novels.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "No novels found",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Try a different search term",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    } else {
                        Text(
                            text = "${state.novels.size} results",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        NovelList(
                            novels = state.novels,
                            onNovelClick = onNovelClick
                        )
                    }
                }

                is SearchUiState.SuccessGrouped -> {
                    if (state.groups.isEmpty() && state.searching == 0 && state.problems.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "No novels found",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "No source had results for this search",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    } else {
                        GroupedNovelList(
                            state = state,
                            repository = repository,
                            byTitle = byTitle,
                            filters = filters,
                            details = checkedDetails,
                            failedChecks = checkFailed,
                            checking = checking,
                            altTitles = altTitles,
                            catalogsEnabled = catalogsEnabled,
                            onTryOtherTitles = viewModel::tryOtherTitles,
                            onClearFilters = { viewModel.setFilters(CrossFilters()) },
                            onCheckDetails = viewModel::checkDetails,
                            onByTitleChange = viewModel::setByTitle,
                            onNovelClick = onNovelClick,
                            onRetrySource = viewModel::retryGlobalSource,
                            onOpenSource = viewModel::openSourceWithQuery,
                            onOpenWebView = onOpenWebView
                        )
                    }
                }

                is SearchUiState.Error -> ErrorWithRetry(
                    message = state.message,
                    onRetry = { viewModel.searchNow() },
                    onLoadThroughBrowser = browserFetchOffer(selectedSource)
                        ?.takeIf { isBrowserCheckMessage(state.message) }
                        ?.let { js -> { js.enableBrowserFetch(); viewModel.searchNow() } },
                    onOpenWebView = WebCookies.siteUrlFor(selectedSource)
                        ?.takeIf { isBrowserCheckMessage(state.message) }
                        ?.let { site -> { onOpenWebView(site, selectedSource.name) } }
                )
            }
        }
    }
}

@Composable
private fun ErrorWithRetry(
    message: String,
    onRetry: () -> Unit,
    onLoadThroughBrowser: (() -> Unit)? = null,
    onOpenWebView: (() -> Unit)? = null,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Error",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.outline,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onOpenWebView != null) {
                    androidx.compose.material3.Button(onClick = onOpenWebView) { Text("Open in WebView") }
                }
                if (onLoadThroughBrowser != null) {
                    androidx.compose.material3.Button(onClick = onLoadThroughBrowser) { Text("Load through browser") }
                }
                OutlinedButton(onClick = onRetry) { Text("Retry") }
            }
        }
    }
}

@Composable
private fun NovelList(
    novels: List<NovelPreview>,
    onNovelClick: (NovelPreview) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(
            items = novels.distinctBy { it.id },
            key = { it.id }
        ) { novel ->
            NovelListItem(
                novel = novel,
                onClick = { onNovelClick(novel) }
            )
        }
    }
}

@Composable
private fun NovelListItem(
    novel: NovelPreview,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            // Cover image or placeholder
            if (novel.coverUrl != null) {
                AsyncImage(
                    model = novel.coverUrl,
                    contentDescription = "Cover of ${novel.title}",
                    modifier = Modifier.size(60.dp, 80.dp)
                )
            } else {
                Box(
                    modifier = Modifier.size(60.dp, 80.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Book,
                        contentDescription = null,
                        modifier = Modifier.size(32.dp),
                        tint = MaterialTheme.colorScheme.outline
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = novel.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(2.dp))

                Text(
                    text = novel.author,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(2.dp))

                // Show source badge
                Text(
                    text = novel.source,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                com.abhinavxt.novelforge.ui.components.MergedMemberLabel(novelId = novel.id)

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = novel.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Global-search results: a progress line while sources are still answering, a header and the
 * novels for each source with results, then the sources that couldn't be searched (Retry, or
 * Open for a browser check) and a count of the ones with nothing. One LazyColumn so scroll
 * state spans all groups; keyed items keep the scroll position as groups stream in.
 */
@Composable
private fun GroupedNovelList(
    state: SearchUiState.SuccessGrouped,
    repository: NovelRepository,
    byTitle: Boolean,
    filters: CrossFilters,
    details: Map<String, CheckedDetails>,
    failedChecks: Set<String>,
    checking: Boolean,
    altTitles: com.abhinavxt.novelforge.ui.viewmodel.AltTitlesUi,
    catalogsEnabled: Boolean,
    onTryOtherTitles: () -> Unit,
    onClearFilters: () -> Unit,
    onCheckDetails: (List<com.abhinavxt.novelforge.ui.viewmodel.GroupEntry>) -> Unit,
    onByTitleChange: (Boolean) -> Unit,
    onNovelClick: (NovelPreview) -> Unit,
    onRetrySource: (String) -> Unit,
    onOpenSource: (String) -> Unit,
    onOpenWebView: (url: String, title: String) -> Unit
) {
    var picking by remember { mutableStateOf<TitleGroup?>(null) }
    var explainCatalogs by remember { mutableStateOf(false) }
    if (explainCatalogs) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { explainCatalogs = false },
            title = { Text("Try other titles") },
            text = {
                Text(
                    "This looks up other names of the book (for example the English or romanized one) on AniList or " +
                        "MangaUpdates, then searches your sources for them. It sends only the title you searched, " +
                        "nothing about your library. It is off until you turn on Public catalogs in Settings, under Discovery."
                )
            },
            confirmButton = { TextButton(onClick = { explainCatalogs = false }) { Text("OK") } },
        )
    }
    val filtered = remember(state.titleGroups, filters, details) { applyFilters(state.titleGroups, filters, details) }
    val allToCheck = remember(filtered, filters, details, failedChecks) {
        entriesToCheck(filtered.shown + filtered.unknown, filters, details, limit = Int.MAX_VALUE, failed = failedChecks)
    }
    val toCheck = remember(allToCheck) { allToCheck.take(com.abhinavxt.novelforge.ui.viewmodel.CHECK_DETAILS_CAP) }
    picking?.let { group ->
        SourcePickerForBook(
            group = group,
            repository = repository,
            details = details,
            onPick = { picking = null; onNovelClick(it) },
            onDismiss = { picking = null },
        )
    }
    Column(modifier = Modifier.fillMaxSize()) {
        if (state.searching > 0) {
            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                text = "Searched ${state.total - state.searching} of ${state.total} sources",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 4.dp)
            )
            if (state.groups.isEmpty()) {
                SkeletonNovelList()
                return@Column
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "view_toggle") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = byTitle, onClick = { onByTitleChange(true) }, label = { Text("By title") })
                    FilterChip(selected = !byTitle, onClick = { onByTitleChange(false) }, label = { Text("By source") })
                }
            }
            if (state.searching == 0) item(key = "alt_titles") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.AssistChip(
                        enabled = altTitles !is com.abhinavxt.novelforge.ui.viewmodel.AltTitlesUi.Searching,
                        onClick = { if (catalogsEnabled) onTryOtherTitles() else explainCatalogs = true },
                        label = {
                            Text(
                                if (altTitles is com.abhinavxt.novelforge.ui.viewmodel.AltTitlesUi.Searching) "Searching other titles..."
                                else "Try other titles"
                            )
                        },
                    )
                    (altTitles as? com.abhinavxt.novelforge.ui.viewmodel.AltTitlesUi.Done)?.let { done ->
                        Text(
                            text = if (done.timedOut) "The catalog took too long to answer. Try again later."
                            else if (done.titles.isEmpty()) "No other titles found" else "Also searched: " + done.titles.joinToString(", "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            if (filters.active) {
                item(key = "filter_status") {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (filtered.hidden > 0) "Filters on · ${filtered.hidden} hidden" else "Filters on · nothing hidden",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onClearFilters) { Text("Clear") }
                        }
                        if (toCheck.isNotEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(enabled = !checking, onClick = { onCheckDetails(toCheck) }) {
                                    Text(
                                        if (checking) "Checking..."
                                        else if (allToCheck.size > toCheck.size) "Check details (${toCheck.size} of ${allToCheck.size})"
                                        else "Check details (${toCheck.size})"
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = allToCheck.count { it.preview.id in failedChecks }.let { n ->
                                        if (n > 0) "$n couldn't be read. Tap to try again." else "Opens each book's page on its source"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
            if (byTitle) {
                items(
                    items = filtered.shown,
                    key = { "title_${it.key}_${it.entries.first().preview.id}" }
                ) { group ->
                    TitleGroupCard(
                        group = group,
                        onClick = {
                            if (group.sourceCount == 1) onNovelClick(group.entries.first().preview) else picking = group
                        }
                    )
                }
                if (filtered.unknown.isNotEmpty()) {
                    item(key = "unknown_header") {
                        Text(
                            text = "Unknown status or details · ${filtered.unknown.size}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                        )
                    }
                    items(
                        items = filtered.unknown,
                        key = { "unknown_${it.key}_${it.entries.first().preview.id}" }
                    ) { group ->
                        TitleGroupCard(
                            group = group,
                            onClick = {
                                if (group.sourceCount == 1) onNovelClick(group.entries.first().preview) else picking = group
                            }
                        )
                    }
                }
            }
            if (!byTitle) state.groups.forEach { group ->
                val novels = filterPreviews(group.novels, filters, details)
                if (novels.isEmpty()) return@forEach
                item(key = "header_${group.sourceId}") {
                    Text(
                        text = "${group.sourceName} · ${novels.size}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                    )
                }
                items(
                    items = novels.distinctBy { it.id },
                    key = { "${group.sourceId}_${it.id}" }
                ) { novel ->
                    NovelListItem(
                        novel = novel,
                        onClick = { onNovelClick(novel) }
                    )
                }
            }
            if (state.problems.isNotEmpty()) {
                item(key = "problems_header") {
                    Text(
                        text = "Couldn't search",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 16.dp, bottom = 2.dp)
                    )
                }
                items(items = state.problems, key = { "problem_${it.sourceId}" }) { problem ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = problem.sourceName, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = problem.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        if (problem.needsBrowser) {
                            val site = WebCookies.siteUrlFor(SourceManager.getSource(problem.sourceId))
                            if (site != null) {
                                OutlinedButton(onClick = { onOpenWebView(site, problem.sourceName) }) { Text("Open in WebView") }
                            } else {
                                OutlinedButton(onClick = { onOpenSource(problem.sourceId) }) { Text("Open") }
                            }
                        } else {
                            OutlinedButton(onClick = { onRetrySource(problem.sourceId) }) { Text("Retry") }
                        }
                    }
                }
            }
            if (state.emptyCount > 0) {
                item(key = "empty_count") {
                    Text(
                        text = if (state.emptyCount == 1) "No results from 1 source"
                        else "No results from ${state.emptyCount} sources",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 16.dp)
                    )
                }
            }
        }
    }
}

/** One book found in one or more sources: cover, title, author and a "N sources" chip. */
@Composable
private fun TitleGroupCard(group: TitleGroup, onClick: () -> Unit) {
    val first = group.entries.first().preview
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            if (group.cover != null) {
                AsyncImage(
                    model = group.cover,
                    contentDescription = "Cover of ${group.title}",
                    modifier = Modifier.size(60.dp, 80.dp)
                )
            } else {
                Box(modifier = Modifier.size(60.dp, 80.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Book,
                        contentDescription = null,
                        modifier = Modifier.size(32.dp),
                        tint = MaterialTheme.colorScheme.outline
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (group.author.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = group.author,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (group.sourceCount > 1) "${group.sourceCount} sources" else group.entries.first().sourceName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                if (group.sourceCount == 1) {
                    com.abhinavxt.novelforge.ui.components.MergedMemberLabel(novelId = first.id)
                }
                if (first.description.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = first.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** Bottom sheet listing each source that has the book: its name, chapter count when known, "In library" if owned. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcePickerForBook(
    group: TitleGroup,
    repository: NovelRepository,
    details: Map<String, CheckedDetails>,
    onPick: (NovelPreview) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text(group.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "Open it from which source?",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            LazyColumn {
                items(items = group.entries, key = { "${it.sourceId}_${it.preview.id}" }) { entry ->
                    val owned by produceState(false, entry.preview.id) { value = repository.isInLibrary(entry.preview.id) }
                    val detail = listOfNotNull(
                        entry.preview.withDetails(details).chapterCount?.let { "$it chapters" },
                        "In library".takeIf { owned },
                    ).joinToString(" · ")
                    Column(
                        modifier = Modifier.fillMaxWidth().clickable { onPick(entry.preview) }.padding(vertical = 10.dp)
                    ) {
                        Text(entry.sourceName, style = MaterialTheme.typography.bodyLarge)
                        if (detail.isNotEmpty()) {
                            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Filter sheet for Search all sources. Genre chips cycle off, include (must have), exclude (must
 * not have); the chips are the genres seen in the current results plus any already chosen.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CrossFilterSheet(
    filters: CrossFilters,
    genreChoices: List<String>,
    onChange: (CrossFilters) -> Unit,
    onDismiss: () -> Unit,
) {
    var typed by remember { mutableStateOf("") }
    val chosen = Tags.distinct(filters.include.toList() + filters.exclude.toList())
    val chips = Tags.distinct(chosen + genreChoices)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Filters", style = MaterialTheme.typography.titleMedium)
            Text(
                "Only results where the source tells us the value can be filtered. The rest are listed apart as unknown.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Completed only", modifier = Modifier.weight(1f))
                Switch(checked = filters.completedOnly, onCheckedChange = { onChange(filters.copy(completedOnly = it)) })
            }
            OutlinedTextField(
                value = filters.minChapters?.toString().orEmpty(),
                onValueChange = { t -> onChange(filters.copy(minChapters = t.filter { it.isDigit() }.take(5).toIntOrNull())) },
                label = { Text("Minimum chapters") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            Text("Genres: tap to include, tap again to exclude", style = MaterialTheme.typography.labelLarge)
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                chips.forEach { g ->
                    val k = Tags.key(g)
                    val inc = filters.include.any { Tags.key(it) == k }
                    val exc = filters.exclude.any { Tags.key(it) == k }
                    FilterChip(
                        selected = inc || exc,
                        onClick = {
                            val i = filters.include.filter { Tags.key(it) != k }.toSet()
                            val e = filters.exclude.filter { Tags.key(it) != k }.toSet()
                            onChange(
                                when {
                                    inc -> filters.copy(include = i, exclude = e + g)
                                    exc -> filters.copy(include = i, exclude = e)
                                    else -> filters.copy(include = i + g, exclude = e)
                                }
                            )
                        },
                        label = { Text((if (exc) "Not " else "") + g) },
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text("Add a genre") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    enabled = Tags.key(typed).isNotEmpty(),
                    onClick = { onChange(filters.copy(include = filters.include + Tags.display(typed))); typed = "" }
                ) { Text("Add") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Show results with unknown values", modifier = Modifier.weight(1f))
                Switch(checked = filters.showUnknown, onCheckedChange = { onChange(filters.copy(showUnknown = it)) })
            }
            TextButton(onClick = { onChange(CrossFilters(showUnknown = filters.showUnknown)) }) { Text("Reset filters") }
        }
    }
}
