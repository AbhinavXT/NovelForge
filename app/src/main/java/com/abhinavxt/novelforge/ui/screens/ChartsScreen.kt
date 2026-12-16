package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.abhinavxt.novelforge.data.catalog.CatalogEntry
import com.abhinavxt.novelforge.data.catalog.CatalogProvider
import com.abhinavxt.novelforge.data.catalog.ChartType
import com.abhinavxt.novelforge.data.catalog.kinds
import com.abhinavxt.novelforge.ui.viewmodel.ChartsViewModel

/**
 * Public charts from AniList or MangaUpdates, only with the catalogs setting on. Entries can be looked up on
 * the user's own sources; [onFindOnSources] runs after the request is set (Charts is opened from Search, so the
 * default of going back lands on the Search screen that picks the request up).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChartsScreen(
    onBack: () -> Unit,
    onFindOnSources: () -> Unit = onBack,
    viewModel: ChartsViewModel = viewModel(),
) {
    val s by viewModel.state.collectAsState()
    LaunchedEffect(Unit) { viewModel.refreshEnabled() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Charts") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (s.enabled) IconButton(onClick = viewModel::reload) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (!s.enabled) {
                OffCard(onEnable = { viewModel.setEnabled(true) })
            } else {
                val uri = LocalUriHandler.current
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ChipRow(CatalogProvider.entries, s.provider, { it.label }, viewModel::selectProvider)
                            ChipRow(ChartType.entries, s.type, { it.label }, viewModel::selectType)
                            ChipRow(s.provider.kinds, s.kind, { it.label }, viewModel::selectKind)
                            if (s.stale) Text(
                                "Showing a saved copy; the refresh failed.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (s.loading) item {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                    s.error?.let { msg ->
                        item {
                            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(msg, color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = viewModel::reload) { Text("Try again") }
                            }
                        }
                    }
                    items(s.entries, key = { "${it.provider}:${it.id}" }) { entry ->
                        EntryCard(
                            entry,
                            onFind = { viewModel.findOnMySources(entry, s.type); onFindOnSources() },
                            onOpen = entry.siteUrl?.let { url -> { uri.openUri(url) } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OffCard(onEnable: () -> Unit) {
    var on by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Public charts are off", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                Text(
                    "Sends only the chart you pick to AniList or MangaUpdates; nothing about your library, " +
                        "history or likes. No account is used. Cover pictures load from their servers while this " +
                        "screen is open. You can turn this off again, or clear what it saved, in Settings, under " +
                        "Discovery (Public catalogs).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Use public catalogs", Modifier.weight(1f))
                    Switch(checked = on, onCheckedChange = { on = it; if (it) onEnable() })
                }
            }
        }
    }
}

@Composable
private fun <T> ChipRow(items: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(items) { item ->
            FilterChip(selected = item == selected, onClick = { onSelect(item) }, label = { Text(label(item)) })
        }
    }
}

@Composable
private fun EntryCard(entry: CatalogEntry, onFind: () -> Unit, onOpen: (() -> Unit)?) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AsyncImage(
                model = entry.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(width = 72.dp, height = 104.dp).clip(RoundedCornerShape(6.dp))
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(entry.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (entry.altTitles.isNotEmpty()) Text(
                    entry.altTitles.take(2).joinToString(" / "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                val meta = listOfNotNull(entry.format, entry.status, entry.chapters?.let { "$it chapters" }).joinToString(" · ")
                if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall)
                if (entry.genres.isNotEmpty()) Text(
                    entry.genres.take(4).joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Column {
                    OutlinedButton(onClick = onFind) { Text("Find on my sources") }
                    if (onOpen != null) TextButton(onClick = onOpen) { Text("Open on ${entry.provider.label}") }
                }
            }
        }
    }
}
