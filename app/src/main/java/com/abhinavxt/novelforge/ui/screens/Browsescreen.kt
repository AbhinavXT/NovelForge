package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.ui.components.SkeletonCoverGrid
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as lazyListItems
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.ui.components.NoExtensions
import com.abhinavxt.novelforge.data.source.FilterOption
import com.abhinavxt.novelforge.data.source.health.SourceHealthStore
import com.abhinavxt.novelforge.ui.components.SourcePickerSheet
import com.abhinavxt.novelforge.data.source.net.WebCookies
import com.abhinavxt.novelforge.ui.viewmodel.BrowseViewModel
import com.abhinavxt.novelforge.ui.viewmodel.isBrowserCheckMessage

/**
 * Per-source catalog browsing with category / sort / genre filters (where the
 * source supports them — see BrowseSource). Plain sources show their popular
 * list unfiltered.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun BrowseScreen(
    onBackClick: () -> Unit,
    onNovelClick: (NovelPreview) -> Unit,
    onOpenWebView: (url: String, title: String) -> Unit = { _, _ -> },
    onNavigateToPlugins: () -> Unit = {},
    viewModel: BrowseViewModel = viewModel(
        factory = BrowseViewModel.provideFactory(
            LocalContext.current.applicationContext
        )
    )
) {
    val currentSource by viewModel.selectedSource.collectAsState()
    val selectedSource = currentSource ?: run {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Browse") },
                    navigationIcon = {
                        IconButton(onClick = onBackClick) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                )
            }
        ) { padding ->
            NoExtensions(onNavigateToPlugins, Modifier.padding(padding))
        }
        return
    }
    val filters by viewModel.filters.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()
    val selectedOrderBy by viewModel.selectedOrderBy.collectAsState()
    val selectedTag by viewModel.selectedTag.collectAsState()
    val browseCatalog by viewModel.catalog.collectAsState()
    val searchResults by viewModel.searchResults.collectAsState()
    val submittedQuery by viewModel.searchQuery.collectAsState()
    val pinnedIds by viewModel.pinnedSourceIds.collectAsState()
    val presets by viewModel.presets.collectAsState()
    var presetToDelete by remember { mutableStateOf<String?>(null) }
    var showSavePreset by rememberSaveable { mutableStateOf(false) }
    var presetName by rememberSaveable { mutableStateOf("") }
    val recentIds by viewModel.recentSourceIds.collectAsState()
    val sourceHealth by SourceHealthStore.health.collectAsState()

    var showSourcePicker by rememberSaveable { mutableStateOf(false) }
    // Which filter sheet is open: null / "category" / "orderBy" / "tag"
    var openFilter by rememberSaveable { mutableStateOf<String?>(null) }

    // Search mode and the field text survive rotation / process death.
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var queryText by rememberSaveable { mutableStateOf("") }
    val searching = searchActive && submittedQuery != null
    val catalog = if (searching) searchResults else browseCatalog
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    // Separate grid states so browse scroll position survives a search.
    val browseGridState = rememberLazyGridState()
    val searchGridState = rememberLazyGridState()

    // After process death the VM is empty but the saved query remains: resubmit.
    LaunchedEffect(Unit) {
        if (searchActive && submittedQuery == null && queryText.isNotBlank()) {
            viewModel.search(queryText)
        }
    }
    LaunchedEffect(searchActive) {
        if (searchActive && submittedQuery == null) focusRequester.requestFocus()
    }
    fun closeSearch() {
        searchActive = false
        queryText = ""
        viewModel.clearSearch()
        focusManager.clearFocus()
    }
    androidx.activity.compose.BackHandler(enabled = searchActive) { closeSearch() }

    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val siteUrl = WebCookies.siteUrlFor(selectedSource)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searchActive) {
                        TextField(
                            value = queryText,
                            onValueChange = { queryText = it },
                            singleLine = true,
                            placeholder = { Text("Search ${selectedSource.name}") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                viewModel.search(queryText)
                                focusManager.clearFocus()
                            }),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                                unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                                focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                            ),
                            trailingIcon = {
                                if (queryText.isNotEmpty()) {
                                    IconButton(onClick = {
                                        queryText = ""
                                        viewModel.clearSearch()
                                        focusRequester.requestFocus()
                                    }) {
                                        Icon(Icons.Default.Close, contentDescription = "Clear search text")
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .semantics { contentDescription = "Search ${selectedSource.name}" }
                        )
                    } else {
                        Text("Browse")
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (searchActive) closeSearch() else onBackClick() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (searchActive) "Close search" else "Back"
                        )
                    }
                },
                actions = {
                    if (!searchActive) {
                        IconButton(onClick = { searchActive = true }) {
                            Icon(Icons.Default.Search, contentDescription = "Search ${selectedSource.name}")
                        }
                    }
                    if (siteUrl != null) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Open site in WebView") },
                                    onClick = {
                                        menuOpen = false
                                        onOpenWebView(siteUrl, selectedSource.name)
                                    }
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // ── Source + filter chip row ─────────────────────────
            // Source search takes only a query (no filters), so filter chips are hidden while searching.
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
            ) {
                FilterChip(
                    selected = true,
                    onClick = { showSourcePicker = true },
                    label = {
                        Text(
                            text = selectedSource.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    trailingIcon = {
                        Icon(Icons.Default.ArrowDropDown, contentDescription = "Choose source")
                    }
                )
                if (!searching && filters.categories.isNotEmpty()) {
                    FilterDropChip(
                        placeholder = "Category",
                        options = filters.categories,
                        selectedValue = selectedCategory,
                        onClick = { openFilter = "category" }
                    )
                }
                if (!searching && filters.orderBys.isNotEmpty()) {
                    FilterDropChip(
                        placeholder = "Sort",
                        options = filters.orderBys,
                        selectedValue = selectedOrderBy,
                        onClick = { openFilter = "orderBy" }
                    )
                }
                if (!searching && filters.tags.isNotEmpty()) {
                    FilterDropChip(
                        placeholder = "Genre",
                        options = filters.tags,
                        selectedValue = selectedTag,
                        onClick = { openFilter = "tag" }
                    )
                }
            }

            val canSavePreset = !searching &&
                (selectedCategory != null || selectedOrderBy != null || selectedTag != null)
            if (!searching && (presets.isNotEmpty() || canSavePreset)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                ) {
                    if (canSavePreset) {
                        AssistChip(
                            onClick = { presetName = ""; showSavePreset = true },
                            label = { Text("Save as preset") }
                        )
                    }
                    presets.forEach { preset ->
                        val changed = viewModel.presetChanged(preset)
                        // A real Surface rather than a disabled chip: a disabled chip
                        // swallows touches before the click handlers see them.
                        Surface(
                            shape = AssistChipDefaults.shape,
                            color = Color.Transparent,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.combinedClickable(
                                onClickLabel = "Apply preset ${preset.name}",
                                onClick = { viewModel.applyPreset(preset) },
                                onLongClickLabel = "Delete preset ${preset.name}",
                                onLongClick = { presetToDelete = preset.name },
                            )
                        ) {
                            Text(
                                if (changed) "${preset.name} (changed)" else preset.name,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .heightIn(min = 32.dp)
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // ── Catalog grid ─────────────────────────────────────
            when {
                catalog.isLoadingInitial -> SkeletonCoverGrid()

                catalog.error != null -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = catalog.error ?: "Failed to load",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isBrowserCheckMessage(catalog.error) && siteUrl != null) {
                                Button(onClick = { onOpenWebView(siteUrl, selectedSource.name) }) {
                                    Text("Open in WebView")
                                }
                            }
                            val retry = { if (searching) viewModel.retrySearch() else viewModel.reload() }
                            if (isBrowserCheckMessage(catalog.error)) {
                                com.abhinavxt.novelforge.ui.viewmodel.browserFetchOffer(selectedSource)?.let { js ->
                                    Button(onClick = { js.enableBrowserFetch(); retry() }) { Text("Load through browser") }
                                }
                            }
                            OutlinedButton(onClick = { retry() }) { Text("Retry") }
                        }
                    }
                }

                catalog.items.isEmpty() && catalog.endReached -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (searching) "No results for \"$submittedQuery\""
                        else "Nothing here — try different filters",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                }

                else -> {
                    val gridState = if (searching) searchGridState else browseGridState

                    // Infinite scroll: fire when within 6 items of the end.
                    val shouldLoadMore by remember {
                        derivedStateOf {
                            val info = gridState.layoutInfo
                            val lastVisible =
                                info.visibleItemsInfo.lastOrNull()?.index ?: 0
                            lastVisible >= info.totalItemsCount - 6
                        }
                    }
                    LaunchedEffect(shouldLoadMore, catalog.items.size) {
                        if (shouldLoadMore && !searching) viewModel.loadMore()
                    }

                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(minSize = 105.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(
                            start = 16.dp, end = 16.dp, bottom = 16.dp
                        ),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(catalog.items, key = { it.id }) { novel ->
                            NovelGridCard(novel = novel, onClick = { onNovelClick(novel) })
                        }
                        if (catalog.loadMoreError != null) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = catalog.loadMoreError ?: "Failed to load more",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    OutlinedButton(onClick = { viewModel.retryLoadMore() }) { Text("Retry") }
                                }
                            }
                        }
                        if (catalog.isLoadingMore) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.height(24.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSourcePicker) {
        SourcePickerSheet(
            sources = viewModel.availableSources,
            selectedSourceId = selectedSource.id,
            pinnedIds = pinnedIds,
            recentIds = recentIds,
            health = sourceHealth,
            onSelect = { source ->
                if (source.id != selectedSource.id) closeSearch()
                viewModel.selectSource(source)
                showSourcePicker = false
            },
            onTogglePin = { viewModel.togglePin(it) },
            onDismiss = { showSourcePicker = false }
        )
    }

    if (showSavePreset) {
        AlertDialog(
            onDismissRequest = { showSavePreset = false },
            title = { Text("Save filters as preset") },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    singleLine = true,
                    label = { Text("Name") }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = presetName.isNotBlank(),
                    onClick = { viewModel.savePreset(presetName); showSavePreset = false }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showSavePreset = false }) { Text("Cancel") } }
        )
    }
    presetToDelete?.let { name ->
        AlertDialog(
            onDismissRequest = { presetToDelete = null },
            title = { Text("Delete preset?") },
            text = { Text("\"$name\" will be removed.") },
            confirmButton = {
                TextButton(onClick = { viewModel.deletePreset(name); presetToDelete = null }) {
                    Text("Delete")
                }
            },
            dismissButton = { TextButton(onClick = { presetToDelete = null }) { Text("Cancel") } }
        )
    }

    // Generic single-select sheet for whichever filter chip was tapped.
    val filterSheet: Triple<String, List<FilterOption>, String?>? = when (openFilter) {
        "category" -> Triple("Category", filters.categories, selectedCategory)
        "orderBy" -> Triple("Sort", filters.orderBys, selectedOrderBy)
        "tag" -> Triple("Genre", filters.tags, selectedTag)
        else -> null
    }
    if (filterSheet != null) {
        FilterOptionSheet(
            title = filterSheet.first,
            options = filterSheet.second,
            selectedValue = filterSheet.third,
            onSelect = { value ->
                when (openFilter) {
                    "category" -> viewModel.selectCategory(value)
                    "orderBy" -> viewModel.selectOrderBy(value)
                    "tag" -> viewModel.selectTag(value)
                }
                openFilter = null
            },
            onDismiss = { openFilter = null }
        )
    }
}

@Composable
private fun FilterDropChip(
    placeholder: String,
    options: List<FilterOption>,
    selectedValue: String?,
    onClick: () -> Unit,
) {
    val label = options.find { it.value == selectedValue }?.label ?: placeholder
    FilterChip(
        selected = selectedValue != null,
        onClick = onClick,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingIcon = {
            Icon(Icons.Default.ArrowDropDown, contentDescription = placeholder)
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterOptionSheet(
    title: String,
    options: List<FilterOption>,
    selectedValue: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            item(key = "__header") {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            item(key = "__default") {
                FilterOptionRow(
                    label = "Default",
                    selected = selectedValue == null,
                    onClick = { onSelect(null) }
                )
            }
            lazyListItems(
                options, key = { it.value }
            ) { option ->
                FilterOptionRow(
                    label = option.label,
                    selected = option.value == selectedValue,
                    onClick = { onSelect(option.value) }
                )
            }
        }
    }
}

@Composable
private fun FilterOptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodyLarge,
        color = if (selected) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    )
}

@Composable
private fun NovelGridCard(novel: NovelPreview, onClick: () -> Unit) {
    Card(modifier = Modifier.clickable(onClick = onClick)) {
        Column {
            AsyncImage(
                model = novel.coverUrl,
                contentDescription = novel.title,
                contentScale = ContentScale.Crop,
                onError = { state ->
                    if (com.abhinavxt.novelforge.BuildConfig.DEBUG) {
                        android.util.Log.w("BrowseCover", "cover failed: ${novel.coverUrl} - ${state.result.throwable}")
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
            )
            Text(
                text = novel.title,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(6.dp)
            )
            com.abhinavxt.novelforge.ui.components.MergedMemberLabel(
                novelId = novel.id,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp)
            )
        }
    }
}