package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.abhinavxt.novelforge.data.DownloadManager
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.DownloadQueueStatus
import com.abhinavxt.novelforge.ui.theme.LocalEinkMode
import com.abhinavxt.novelforge.ui.components.OfflineBanner
import com.abhinavxt.novelforge.ui.viewmodel.DownloadsViewModel
import com.abhinavxt.novelforge.ui.viewmodel.browserFetchOffer
import com.abhinavxt.novelforge.ui.viewmodel.isBrowserCheckMessage
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.saveable.rememberSaveable
import com.abhinavxt.novelforge.util.NetworkMonitor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.abhinavxt.novelforge.data.manga.HostLimitedImageHttp

data class NovelDownloadInfo(
    val novelId: String,
    val novelTitle: String,
    val coverUrl: String?,
    val downloadedChapters: Int,
    val totalChapters: Int,
    val sizeBytes: Long
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    repository: NovelRepository,
    downloadManager: DownloadManager,
    onBackClick: () -> Unit,
    onNovelClick: (novelId: String) -> Unit,
    networkMonitor: NetworkMonitor,
    onOpenWebView: (url: String, title: String) -> Unit = { _, _ -> },
    viewModel: DownloadsViewModel = viewModel(
        factory = DownloadsViewModel.provideFactory(repository, downloadManager)
    )
) {
    val downloadedNovels by viewModel.sortedNovels.collectAsState()
    val sortBySize by viewModel.sortBySize.collectAsState()
    val selected by viewModel.selected.collectAsState()
    val tempCacheChapters by viewModel.tempCacheChapters.collectAsState()
    val totalStorageUsed by viewModel.totalStorageUsed.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()

    var showDeleteDialog by remember { mutableStateOf<NovelDownloadInfo?>(null) }
    var showBulkDelete by remember { mutableStateOf(false) }
    var showClearCache by remember { mutableStateOf(false) }
    val selecting = selected.isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (selecting) "${selected.size} selected" else "Downloads") },
                navigationIcon = {
                    if (selecting) {
                        IconButton(onClick = { viewModel.clearSelection() }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear selection")
                        }
                    } else {
                        IconButton(onClick = onBackClick) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Go back"
                            )
                        }
                    }
                },
                actions = {
                    if (selecting) {
                        IconButton(onClick = { showBulkDelete = true }) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Delete downloads",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            )
        }
    ) { paddingValues ->
        // ── Outer column ──
        // Applies Scaffold paddingValues once, holds banner + inner content.
        // No horizontal padding here so the OfflineBanner can span full width.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // ★ Offline banner — edge-to-edge, below the top bar.
            OfflineBanner(monitor = networkMonitor)

            // Inner column: original content with its original 16dp padding
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            ) {
                QueueSection(viewModel, onOpenWebView)

                PagesPerSiteSetting(viewModel)

                // Storage info
                Card(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Storage,
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )

                        Spacer(modifier = Modifier.width(16.dp))

                        Column {
                            Text(
                                text = "Storage Used",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = formatBytes(totalStorageUsed),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (tempCacheChapters > 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Temporary reader cache: $tempCacheChapters chapters",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { showClearCache = true }) { Text("Clear") }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Sort", style = MaterialTheme.typography.labelLarge)
                    FilterChip(selected = sortBySize, onClick = { viewModel.setSortBySize(true) }, label = { Text("Size") })
                    FilterChip(selected = !sortBySize, onClick = { viewModel.setSortBySize(false) }, label = { Text("Title") })
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Downloaded novels list
                if (isLoading) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                } else if (downloadedNovels.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Default.Storage,
                                contentDescription = null,
                                modifier = Modifier.size(64.dp),
                                tint = MaterialTheme.colorScheme.outline
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "No downloads yet",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Downloaded chapters will appear here",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(
                            items = downloadedNovels,
                            key = { it.novelId }
                        ) { novelInfo ->
                            DownloadedNovelItem(
                                novelInfo = novelInfo,
                                isSelected = novelInfo.novelId in selected,
                                onClick = {
                                    if (selecting) viewModel.toggleSelected(novelInfo.novelId)
                                    else onNovelClick(novelInfo.novelId)
                                },
                                onLongClick = { viewModel.toggleSelected(novelInfo.novelId) },
                                onDeleteClick = { showDeleteDialog = novelInfo }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showBulkDelete) {
        val chosen = downloadedNovels.filter { it.novelId in selected }
        AlertDialog(
            onDismissRequest = { showBulkDelete = false },
            title = { Text("Delete Downloads?") },
            text = {
                Text(
                    "Delete the downloaded chapters of ${chosen.size} titles? This will free up " +
                        "${formatBytes(chosen.sumOf { it.sizeBytes })}. Imported books are never touched."
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.deleteSelected(); showBulkDelete = false }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { showBulkDelete = false }) { Text("Cancel") } }
        )
    }

    if (showClearCache) {
        AlertDialog(
            onDismissRequest = { showClearCache = false },
            title = { Text("Clear temporary cache?") },
            text = { Text("Chapters you read without downloading are deleted. They load again when opened.") },
            confirmButton = {
                TextButton(onClick = { viewModel.clearTempCache(); showClearCache = false }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { showClearCache = false }) { Text("Cancel") } }
        )
    }

    // Delete confirmation dialog
    showDeleteDialog?.let { novelInfo ->
        AlertDialog(
            onDismissRequest = { showDeleteDialog = null },
            title = { Text("Delete Downloads?") },
            text = {
                Text(
                    "Delete all ${novelInfo.downloadedChapters} downloaded chapters " +
                            "for \"${novelInfo.novelTitle}\"? This will free up " +
                            "${formatBytes(novelInfo.sizeBytes)}."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteDownloadsForNovel(novelInfo.novelId)
                        showDeleteDialog = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

// Comic page requests in flight per image host, for the reader and downloads.
@Composable
private fun PagesPerSiteSetting(viewModel: DownloadsViewModel) {
    val pages by viewModel.pagesPerSite.collectAsState()
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Pages at once per site", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(
                onClick = { viewModel.setPagesPerSite(pages - 1) },
                enabled = pages > HostLimitedImageHttp.MIN_PER_HOST,
                modifier = Modifier.semantics { contentDescription = "Fewer pages at once" }
            ) { Text("−") }
            Text("$pages", style = MaterialTheme.typography.titleSmall)
            TextButton(
                onClick = { viewModel.setPagesPerSite(pages + 1) },
                enabled = pages < HostLimitedImageHttp.MAX_PER_HOST,
                modifier = Modifier.semantics { contentDescription = "More pages at once" }
            ) { Text("+") }
        }
        Text(
            "Comic pages. Higher values can make some sites slow you down or block you.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline
        )
    }
}

// The chapters waiting to download, with the controls for the queue as a whole.
// Shown only while there is something in it.
@Composable
private fun QueueSection(viewModel: DownloadsViewModel, onOpenWebView: (url: String, title: String) -> Unit) {
    val items by viewModel.queueItems.collectAsState()
    val summary by viewModel.queueSummary.collectAsState()
    val heldRows by viewModel.heldRows.collectAsState()
    if (items.isEmpty()) return
    val eink = LocalEinkMode.current

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            val sourcesAtOnce by viewModel.sourcesAtOnce.collectAsState()
            var cardMenu by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Queue", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Box {
                    IconButton(onClick = { cardMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Queue options")
                    }
                    DropdownMenu(expanded = cardMenu, onDismissRequest = { cardMenu = false }) {
                        (1..3).forEach { n ->
                            DropdownMenuItem(
                                text = { Text("Sources at once: $n" + if (n == sourcesAtOnce) " (current)" else "") },
                                onClick = { viewModel.setSourcesAtOnce(n); cardMenu = false }
                            )
                        }
                        if (summary.failed > 0) {
                            DropdownMenuItem(
                                text = { Text("Retry all failed") },
                                onClick = { viewModel.retryFailed(); cardMenu = false }
                            )
                        }
                    }
                }
            }
            val parts = buildList {
                if (summary.downloading > 0) add("${summary.downloading} downloading")
                if (summary.queued > 0) add("${summary.queued} queued")
                if (summary.failed > 0) add("${summary.failed} failed")
            }
            val statusLine = parts.joinToString(", ") + if (summary.paused) " (paused)" else ""
            if (statusLine.isNotEmpty()) {
                Text(
                    text = statusLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (summary.paused) {
                    OutlinedButton(onClick = { viewModel.resumeQueue() }) { Text("Resume") }
                } else if (summary.pending > 0) {
                    OutlinedButton(onClick = { viewModel.pauseQueue() }) { Text("Pause") }
                }
                OutlinedButton(onClick = { viewModel.cancelQueue() }) { Text("Cancel all") }
            }

            BrowserCheckPanels(heldRows, viewModel, onOpenWebView)

            Spacer(modifier = Modifier.height(8.dp))
            // Capped so a queue of hundreds of chapters can't push the rest of the screen away.
            val grouped = items.groupBy { it.novelId }
            LazyColumn(modifier = Modifier.heightIn(max = 340.dp)) {
                grouped.forEach { (novelId, rows) ->
                    item(key = "novel_$novelId") {
                        var seriesMenu by remember { mutableStateOf(false) }
                        Row(
                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${rows.first().novelTitle} (${rows.size})",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Box {
                                IconButton(onClick = { seriesMenu = true }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Series options")
                                }
                                DropdownMenu(expanded = seriesMenu, onDismissRequest = { seriesMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Move to top") },
                                        onClick = { viewModel.moveToTop(novelId); seriesMenu = false }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Cancel this series") },
                                        onClick = { viewModel.cancelSeries(novelId); seriesMenu = false }
                                    )
                                }
                            }
                        }
                    }
                    items(rows, key = { it.chapterId }) { row ->
                        QueueRow(
                            row = row,
                            eink = eink,
                            onRemove = { viewModel.removeFromQueue(row.chapterId) },
                            onRetry = {
                                val sourceNovelId = heldRows.firstOrNull { it.chapterId == row.chapterId }?.sourceNovelId
                                if (isBrowserCheckMessage(row.error) && sourceNovelId != null) viewModel.retryBrowserCheck(sourceNovelId)
                                else viewModel.retryOne(row.chapterId)
                            }
                        )
                    }
                }
            }
        }
    }
    Spacer(modifier = Modifier.height(16.dp))
}

/**
 * One block per source that stopped on a browser check: open the site to pass it, or (for a plugin with
 * Load through browser off) switch that on, then put the source's chapters back in line.
 */
@Composable
private fun BrowserCheckPanels(
    heldRows: List<com.abhinavxt.novelforge.data.database.HeldRow>,
    viewModel: DownloadsViewModel,
    onOpenWebView: (url: String, title: String) -> Unit
) {
    // Keyed by the source that serves each row (a merged row's origin novel), as the worker does.
    val blocked = heldRows.groupBy { com.abhinavxt.novelforge.data.sourceKey(it.sourceNovelId) }
    if (blocked.isEmpty()) return
    // Back from Open site: put the source's chapters back in line; a site that still asks holds them again.
    var openedFor by rememberSaveable { mutableStateOf<String?>(null) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            val novelId = openedFor
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && novelId != null) {
                openedFor = null
                com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.forgetFailures()
                viewModel.retryBrowserCheck(novelId)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    blocked.forEach { (_, rows) ->
        val novelId = rows.first().sourceNovelId
        val source = remember(novelId) { com.abhinavxt.novelforge.data.source.SourceManager.getSourceFromNovelId(novelId) }
        val siteUrl = remember(source) { com.abhinavxt.novelforge.data.source.net.WebCookies.siteUrlFor(source) }
        val offer = remember(source) { browserFetchOffer(source) }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "${source?.name ?: "A source"} needs a browser check (${rows.size} chapter${if (rows.size == 1) "" else "s"})",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.error
        )
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (siteUrl != null) OutlinedButton(onClick = {
                openedFor = novelId
                // The page where the check fires: a held chapter, else the site root.
                val chapterUrl = rows.firstNotNullOfOrNull { r ->
                    r.chapterUrl?.takeIf { com.abhinavxt.novelforge.data.source.net.WebCookies.isHttps(it) }
                }
                onOpenWebView(chapterUrl ?: siteUrl, source?.name.orEmpty())
            }) { Text("Open site") }
            if (offer != null) OutlinedButton(onClick = { viewModel.loadThroughBrowserAndRetry(novelId) }) {
                Text("Load through browser and retry")
            }
            OutlinedButton(onClick = { viewModel.retryBrowserCheck(novelId) }) { Text("Retry") }
        }
    }
}

@Composable
private fun QueueRow(
    row: com.abhinavxt.novelforge.data.database.DownloadQueueEntity,
    eink: Boolean,
    onRemove: () -> Unit,
    onRetry: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.chapterTitle,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (row.status == DownloadQueueStatus.FAILED || isBrowserCheckMessage(row.error)) {
                Text(
                    text = if (row.status == DownloadQueueStatus.FAILED) "Failed: ${row.error ?: "unknown error"}"
                    else "Waiting: ${row.error}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        when (row.status) {
            DownloadQueueStatus.DOWNLOADING ->
                // A spinning indicator is an animation; e-ink shows the word instead.
                if (eink) {
                    Text("Downloading", style = MaterialTheme.typography.bodySmall)
                } else {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            DownloadQueueStatus.FAILED ->
                IconButton(onClick = onRetry) {
                    Icon(Icons.Default.Refresh, contentDescription = "Retry this chapter")
                }
            else -> {
                if (isBrowserCheckMessage(row.error)) {
                    IconButton(onClick = onRetry) {
                        Icon(Icons.Default.Refresh, contentDescription = "Retry this source")
                    }
                }
                IconButton(onClick = onRemove) {
                    Icon(Icons.Default.Close, contentDescription = "Remove from queue")
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadedNovelItem(
    novelInfo: NovelDownloadInfo,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        colors = if (isSelected) {
            androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        } else {
            androidx.compose.material3.CardDefaults.cardColors()
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Cover
            if (novelInfo.coverUrl != null) {
                AsyncImage(
                    model = novelInfo.coverUrl,
                    contentDescription = null,
                    modifier = Modifier.size(50.dp, 70.dp),
                    contentScale = ContentScale.Crop
                )
            } else {
                Surface(
                    modifier = Modifier.size(50.dp, 70.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Book,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = novelInfo.novelTitle,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = "${novelInfo.downloadedChapters} of ${novelInfo.totalChapters} chapters",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )

                Text(
                    text = formatBytes(novelInfo.sizeBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }

            // Delete button
            IconButton(onClick = onDeleteClick) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete downloads",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

// Helper function to format bytes to human readable
private fun formatBytes(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        bytes < 1024 * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
        else -> "${bytes / (1024 * 1024 * 1024)} GB"
    }
}