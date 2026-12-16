package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.ui.components.NovelCover
import com.abhinavxt.novelforge.ui.viewmodel.TagSourceState
import com.abhinavxt.novelforge.ui.viewmodel.TagViewModel

/** Books for one tag: those in the library, plus an on-demand search of the installed sources. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagScreen(
    repository: NovelRepository,
    tag: String,
    contentType: String,
    onBackClick: () -> Unit,
    /** (book id, source id of a search result or the id itself for a library book) */
    onOpenNovel: (novelId: String) -> Unit,
    viewModel: TagViewModel = viewModel(
        key = "tag:$contentType:$tag",
        factory = TagViewModel.provideFactory(repository, LocalContext.current, tag, contentType)
    )
) {
    val library by viewModel.library.collectAsState()
    val sources by viewModel.sources.collectAsState()
    val watched by viewModel.watched.collectAsState()
    val watchMessage by viewModel.watchMessage.collectAsState()
    val surprise by viewModel.surprise.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(surprise) {
        when (val o = surprise) {
            null -> return@LaunchedEffect
            is com.abhinavxt.novelforge.ui.viewmodel.SurpriseOutcome.Pick -> onOpenNovel(o.novel.id)
            com.abhinavxt.novelforge.ui.viewmodel.SurpriseOutcome.TimedOut -> snackbar.showSnackbar(com.abhinavxt.novelforge.ui.viewmodel.SURPRISE_TIMEOUT_MESSAGE)
            com.abhinavxt.novelforge.ui.viewmodel.SurpriseOutcome.Nothing -> snackbar.showSnackbar(com.abhinavxt.novelforge.ui.viewmodel.SURPRISE_NOTHING_MESSAGE)
        }
        viewModel.surpriseHandled()
    }
    LaunchedEffect(watchMessage) { watchMessage?.let { snackbar.showSnackbar(it); viewModel.watchMessageShown() } }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    TextButton(onClick = viewModel::surpriseMe) { Text("Surprise me") }
                    TextButton(onClick = viewModel::watchTag, enabled = !watched) { Text(if (watched) "Watching" else "Watch this tag") }
                }
            )
        }
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(100.dp),
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("In your library (${library.size})") }
            if (library.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { Hint("No book in your library has this tag.") }
            }
            items(library, key = { "lib:${it.id}" }) { n -> BookTile(n.coverUrl, n.title) { onOpenNovel(n.id) } }

            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Spacer(Modifier.height(8.dp))
                    SectionTitle("Search sources")
                    Spacer(Modifier.height(8.dp))
                    when (val s = sources) {
                        TagSourceState.Idle -> OutlinedButton(onClick = viewModel::searchSources) { Text("Search installed sources for \"$tag\"") }
                        TagSourceState.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("Searching sources...", style = MaterialTheme.typography.bodyMedium)
                        }
                        is TagSourceState.Failed -> Column {
                            Text(s.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                            OutlinedButton(onClick = viewModel::searchSources) { Text("Try again") }
                        }
                        is TagSourceState.Done -> if (s.items.isEmpty()) Hint("Nothing found in your sources.")
                    }
                }
            }
            (sources as? TagSourceState.Done)?.let { done ->
                items(done.items, key = { "src:${it.id}" }) { p -> BookTile(p.coverUrl, p.title) { onOpenNovel(p.id) } }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) =
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

@Composable
private fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)

@Composable
private fun BookTile(coverUrl: String?, title: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Open details", onClick = onClick)) {
        NovelCover(coverUrl = coverUrl, width = 100.dp, height = 140.dp)
        Spacer(Modifier.height(6.dp))
        Text(title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
