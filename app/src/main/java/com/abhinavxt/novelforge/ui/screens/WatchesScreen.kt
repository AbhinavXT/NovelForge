package com.abhinavxt.novelforge.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.data.discovery.SavedSearchRepository
import com.abhinavxt.novelforge.ui.components.NovelCover
import com.abhinavxt.novelforge.ui.viewmodel.WatchRow
import com.abhinavxt.novelforge.ui.viewmodel.WatchesViewModel

/** Saved searches and watched tags: new-match badges, matches per watch, run now, notify and Wi-Fi switches. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WatchesScreen(
    onBack: () -> Unit,
    onOpenNovel: (novelId: String) -> Unit = {},
    viewModel: WatchesViewModel = viewModel(factory = WatchesViewModel.provideFactory(LocalContext.current))
) {
    val rows by viewModel.rows.collectAsState()
    val selected by viewModel.selected.collectAsState()
    val matches by viewModel.matches.collectAsState()
    val newSince by viewModel.newSince.collectAsState()
    val running by viewModel.running.collectAsState()
    val wifiOnly by viewModel.wifiOnly.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Ticks once a minute so "Checked N ago" stays current while the screen is open.
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(60_000); nowMs = System.currentTimeMillis() } }
    var toDelete by remember { mutableStateOf<WatchRow?>(null) }
    val open = rows.firstOrNull { it.search.id == selected }
    BackHandler(enabled = open != null) { viewModel.close() }

    toDelete?.let { row ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Delete saved search?") },
            text = { Text("\"${row.search.query}\" and its matches will be removed.") },
            confirmButton = { TextButton(onClick = { viewModel.delete(row.search.id); toDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } }
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(open?.search?.query ?: "Saved searches", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { if (open != null) viewModel.close() else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (open == null && rows.isNotEmpty()) {
                        IconButton(onClick = {
                            if (running) scope.launch { snackbar.showSnackbar("Already running. Results appear here when it finishes.") }
                            else viewModel.runNow()
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = if (running) "Running" else "Run now")
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (open != null) {
            LazyColumn(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (matches.isEmpty()) item {
                    Text("No matches yet. The first run only records what is already there; new books show up here.",
                        Modifier.padding(16.dp), color = MaterialTheme.colorScheme.outline)
                }
                items(matches, key = { it.itemKey }) { m ->
                    Row(Modifier.fillMaxWidth().clickable { onOpenNovel(m.novelId) }.padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        NovelCover(coverUrl = m.coverUrl, width = 48.dp, height = 68.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            if (m.author.isNotBlank()) Text(m.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                        if (m.firstSeenAt > newSince) Badge { Text("New") }
                    }
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                item {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Wi-Fi only")
                            Text("Daily checks wait for an unmetered network.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                        Switch(checked = wifiOnly, onCheckedChange = viewModel::setWifiOnly)
                    }
                    HorizontalDivider()
                }
                if (rows.isEmpty()) item {
                    Text("Nothing saved yet. Save a search from Search all sources, or watch a tag from its page.",
                        Modifier.padding(16.dp), color = MaterialTheme.colorScheme.outline)
                }
                items(rows, key = { it.search.id }) { row -> WatchItem(row, viewModel, nowMs, onDelete = { toDelete = row }) }
            }
        }
    }
}

@Composable
private fun WatchItem(row: WatchRow, vm: WatchesViewModel, nowMs: Long, onDelete: () -> Unit) {
    val s = row.search
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Show matches") { vm.open(row) }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.query, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            val kind = if (s.kind == SavedSearchRepository.KIND_TAG) "Tag" else "Search"
            Text("$kind - ${s.contentType.orEmpty().lowercase().replaceFirstChar { it.uppercase() }}".trimEnd(' ', '-'),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            Text(lastChecked(s.lastRunAt, nowMs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            if (row.noSource) Text("No pinned or recent source of this type, so it is not checked. Pin one in Search.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (row.newCount > 0) Badge { Text("${row.newCount} new") }
        Switch(checked = s.notify, onCheckedChange = { vm.setNotify(s.id, it) }, modifier = Modifier.padding(horizontal = 8.dp))
        IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "Delete ${s.query}") }
    }
}

private fun lastChecked(at: Long?, nowMs: Long): String {
    if (at == null) return "Not checked yet"
    val mins = (nowMs - at) / 60_000
    return "Checked " + when {
        mins < 1 -> "just now"
        mins < 60 -> "$mins min ago"
        mins < 48 * 60 -> "${mins / 60} h ago"
        else -> "${mins / (24 * 60)} days ago"
    }
}
