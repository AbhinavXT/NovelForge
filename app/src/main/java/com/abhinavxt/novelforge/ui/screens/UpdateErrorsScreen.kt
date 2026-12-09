package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.UpdateErrorEntity
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.net.WebCookies
import com.abhinavxt.novelforge.ui.viewmodel.UpdateErrorsViewModel
import kotlinx.coroutines.launch

/** Titles whose last update check failed, grouped by error. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateErrorsScreen(
    repository: NovelRepository,
    onBackClick: () -> Unit,
    onNovelClick: (novelId: String) -> Unit,
    onOpenWebView: (url: String, title: String) -> Unit,
    viewModel: UpdateErrorsViewModel = viewModel(
        factory = UpdateErrorsViewModel.provideFactory(repository, LocalContext.current)
    )
) {
    val groups by viewModel.groups.collectAsState()
    val scope = rememberCoroutineScope()
    var migrateNovel by remember { mutableStateOf<Novel?>(null) }
    // A merged book has no single source to move from.
    val mergedIds by repository.observeMergedEntryIds().collectAsState(initial = emptySet())
    val all = groups.orEmpty().flatMap { it.items }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Failed updates") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (all.isNotEmpty()) {
                        TextButton(onClick = { viewModel.retryAll(all.map { it.novelId }) }) { Text("Retry all") }
                        TextButton(onClick = { viewModel.clearAll() }) { Text("Clear") }
                    }
                }
            )
        }
    ) { padding ->
        if (groups != null && all.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding).padding(24.dp)) {
                Text("No titles failed their last update check.", style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                groups.orEmpty().forEach { group ->
                    item(key = "h-${group.message}") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(group.message, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text(
                                    "${group.items.size} title" + if (group.items.size == 1) "" else "s",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { viewModel.retryAll(group.items.map { it.novelId }) }) { Text("Retry group") }
                        }
                    }
                    items(group.items, key = { it.novelId }) { err ->
                        ErrorRow(
                            err,
                            onOpen = { onNovelClick(err.novelId) },
                            onRetry = { viewModel.retry(err.novelId) },
                            onDismiss = { viewModel.dismiss(err.novelId) },
                            onWebView = { url -> onOpenWebView(url, err.novelTitle) },
                            onMove = if (err.novelId in mergedIds) null else {
                                { scope.launch { migrateNovel = viewModel.loadNovel(err.novelId) } }
                            }
                        )
                    }
                }
            }
        }
    }

    migrateNovel?.let { n ->
        MigrateSourceDialog(novel = n, repository = repository, onDismiss = { migrateNovel = null })
    }
}

@Composable
private fun ErrorRow(
    err: UpdateErrorEntity,
    onOpen: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onWebView: (String) -> Unit,
    onMove: (() -> Unit)?
) {
    val siteUrl = remember(err.novelId) {
        WebCookies.siteUrlFor(SourceManager.getSourceFromNovelId(err.novelId))
    }
    Column(Modifier.fillMaxWidth()) {
        Text(err.novelTitle, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = onOpen) { Text("Open") }
            TextButton(onClick = onRetry) { Text("Retry") }
            if (siteUrl != null) TextButton(onClick = { onWebView(siteUrl) }) { Text("WebView") }
            if (onMove != null) TextButton(onClick = onMove) { Text("Move") }
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}
