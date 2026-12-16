package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.net.WebCookies
import com.abhinavxt.novelforge.ui.viewmodel.FeedMode
import com.abhinavxt.novelforge.ui.viewmodel.FeedRow
import com.abhinavxt.novelforge.ui.viewmodel.RankedBook
import com.abhinavxt.novelforge.ui.viewmodel.FeedViewModel
import com.abhinavxt.novelforge.ui.viewmodel.SourceSearchStatus

/** Latest releases: one horizontal row per source; one source failing never blanks the rest. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(
    onBackClick: () -> Unit,
    onNovelClick: (NovelPreview) -> Unit,
    onOpenWebView: (url: String, title: String) -> Unit = { _, _ -> },
    viewModel: FeedViewModel = viewModel(
        factory = FeedViewModel.provideFactory(LocalContext.current.applicationContext)
    ),
) {
    val state by viewModel.state.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Latest") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refresh, enabled = !state.loading) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                },
            )
        }
    ) { padding ->
      Column(Modifier.fillMaxSize().padding(padding)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            FeedMode.values().forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = state.mode == mode,
                    onClick = { viewModel.setMode(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index, FeedMode.values().size),
                ) { Text(if (mode == FeedMode.LATEST) "Latest" else "Popular") }
            }
        }
        if (state.rows.isEmpty()) {
            Text(
                "No sources to show. Pin a source, or open a few, to see their latest here.",
                modifier = Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.outline,
            )
        } else if (state.mode == FeedMode.POPULAR) {
            PopularList(state.ranked, state.loading, onNovelClick)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(state.rows, key = { it.sourceId }) { row ->
                    FeedRowItem(row, onNovelClick, viewModel::retry, onOpenWebView)
                }
            }
        }
      }
    }
}

/** The merged Popular ranking; books listed by more of your sources come first. */
@Composable
private fun PopularList(ranked: List<RankedBook>, loading: Boolean, onNovelClick: (NovelPreview) -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        if (loading) item {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("  Still collecting from your sources", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!loading && ranked.isEmpty()) item {
            Text(
                "Nothing popular was listed by your sources.",
                modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.outline,
            )
        }
        items(ranked, key = { it.preview.id }) { book ->
            Row(
                Modifier.fillMaxWidth().clickable { onNovelClick(book.preview) }.padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AsyncImage(
                    model = book.preview.coverUrl,
                    contentDescription = "Cover of ${book.preview.title}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(56.dp, 80.dp).clip(MaterialTheme.shapes.small),
                )
                Column(Modifier.weight(1f)) {
                    Text(book.preview.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    if (book.preview.author.isNotBlank()) {
                        Text(book.preview.author, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                    Text(
                        if (book.sourceCount == 1) "On 1 source: ${book.sourceNames.first()}"
                        else "On ${book.sourceCount} sources: ${book.sourceNames.joinToString(", ")}",
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun FeedRowItem(
    row: FeedRow,
    onNovelClick: (NovelPreview) -> Unit,
    onRetry: (String) -> Unit,
    onOpenWebView: (url: String, title: String) -> Unit,
) {
    Column {
        Text(
            text = "${row.sourceName} · ${row.label}",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        when (val s = row.status) {
            SourceSearchStatus.Searching -> CircularProgressIndicator(
                modifier = Modifier.padding(16.dp).size(24.dp), strokeWidth = 2.dp
            )
            is SourceSearchStatus.Found -> LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(s.novels, key = { it.id }) { novel ->
                    Column(Modifier.width(100.dp).clickable { onNovelClick(novel) }) {
                        AsyncImage(
                            model = novel.coverUrl,
                            contentDescription = "Cover of ${novel.title}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(100.dp, 140.dp).clip(MaterialTheme.shapes.small),
                        )
                        Text(
                            novel.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            SourceSearchStatus.Empty -> Text(
                "Nothing listed.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            SourceSearchStatus.TimedOut -> ProblemLine("The source took too long to respond.") {
                OutlinedButton(onClick = { onRetry(row.sourceId) }) { Text("Retry") }
            }
            SourceSearchStatus.NeedsBrowserCheck ->
                ProblemLine("The site is asking for a browser check (Cloudflare).") {
                    val site = WebCookies.siteUrlFor(SourceManager.getSource(row.sourceId))
                    if (site != null) {
                        OutlinedButton(onClick = { onOpenWebView(site, row.sourceName) }) { Text("Open in WebView") }
                    }
                    OutlinedButton(onClick = { onRetry(row.sourceId) }) { Text("Retry") }
                }
            is SourceSearchStatus.Failed -> ProblemLine(s.message) {
                OutlinedButton(onClick = { onRetry(row.sourceId) }) { Text("Retry") }
            }
        }
    }
}

@Composable
private fun ProblemLine(message: String, action: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            message, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(1f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { action() }
    }
}
