package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.data.recs.RecScheduler
import com.abhinavxt.novelforge.ui.components.DailyGoalBar
import androidx.compose.runtime.remember
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import com.abhinavxt.novelforge.ui.viewmodel.RecCard
import com.abhinavxt.novelforge.ui.viewmodel.RecsState
import com.abhinavxt.novelforge.ui.viewmodel.RecsUi
import com.abhinavxt.novelforge.ui.viewmodel.recsLastRunText
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.ui.components.NovelCover
import com.abhinavxt.novelforge.ui.components.novelCoverShared
import com.abhinavxt.novelforge.ui.viewmodel.ContinueReadingData
import com.abhinavxt.novelforge.ui.viewmodel.HomeViewModel
import java.util.Calendar
import com.abhinavxt.novelforge.ui.components.OfflineBanner
import com.abhinavxt.novelforge.util.NetworkMonitor

/**
 * Home = dashboard (Phase 4 rework).
 *
 * Previously Home showed the FULL library grid, duplicating the
 * Library tab with a different layout — two canonical views of the
 * same collection. Home is now a dashboard:
 *
 *   greeting + streak line
 *   Continue Reading rail
 *   Recently Updated rail   (novels with unseen new chapters)
 *   From Your Library rail  (10 most recent covers + "See all")
 *
 * The Library tab is the single canonical collection view, with
 * search and a grid/list toggle.
 */
@Composable
fun HomeScreen(
    repository: NovelRepository,
    readingStatsTracker: com.abhinavxt.novelforge.data.ReadingStatsTracker? = null,
    onBrowseClick: () -> Unit,
    onNovelClick: (novelId: String) -> Unit,
    onContinueReading: (novelId: String, chapterId: String, chapterUrl: String, novelUrl: String) -> Unit = { novelId, _, _, _ -> onNovelClick(novelId) },
    onOpenAudiobook: (id: String) -> Unit = {},
    onSeeLibrary: () -> Unit = {},
    onSeeUpdates: () -> Unit = {},
    onSeeHighlights: () -> Unit = {},
    onOpenHighlight: OpenHighlight = { _, _, _, _ -> },
    networkMonitor: NetworkMonitor,
    viewModel: HomeViewModel = viewModel(
        factory = LocalContext.current.applicationContext.let { ctx -> remember(ctx) {
            HomeViewModel.provideFactory(
                repository,
                readingStatsTracker,
                ctx,
                refreshRecs = { RecScheduler.offMain { runNow(ctx) } },
                recsRunning = RecScheduler.isRunning(ctx)
            )
        } }
    )
) {
    val libraryNovels by viewModel.libraryNovels.collectAsState()
    val continueReadingList by viewModel.continueReadingList.collectAsState()
    val rereadList by viewModel.rereadList.collectAsState()
    val readingActivity by viewModel.readingActivity.collectAsState()
    val recentlyUpdated by viewModel.recentlyUpdated.collectAsState()
    val recs by viewModel.recsUi.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    // The feature can be switched off or run in Settings; pick that up when returning here.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) viewModel.reloadRecs()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(viewModel) {
        viewModel.recsDismissed.collect { card ->
            val result = snackbar.showSnackbar("Hidden \"${card.title}\"", actionLabel = "Undo", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) viewModel.undoDismissRec(card)
        }
    }
    LaunchedEffect(viewModel) { viewModel.recMessages.collect { snackbar.showSnackbar(it) } }
    val themePreferences = (LocalContext.current.applicationContext as? com.abhinavxt.novelforge.NovelReaderApplication)?.themePreferences

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 16.dp)
    ) {
        OfflineBanner(monitor = networkMonitor)

        // ── Greeting header ─────────────────────────────────────
        val greeting = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 0..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
        Text(
            text = greeting,
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Text(
            text = if (libraryNovels.isNotEmpty()) {
                val count = libraryNovels.size
                "$count ${if (count == 1) "title" else "titles"} in your library"
            } else "Start building your library",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
        )

        // ── Reading activity — compact inline ─────────────────
        // Minimal single-line display: streak + today's stats.
        if (readingActivity.currentStreak > 0 || readingActivity.todayMinutes > 0) {
            val parts = mutableListOf<String>()
            if (readingActivity.currentStreak > 0) {
                parts.add("${readingActivity.currentStreak}-day streak")
            }
            if (readingActivity.todayMinutes > 0) {
                parts.add("${readingActivity.todayMinutes} min today")
            }
            if (readingActivity.todayChapters > 0) {
                parts.add("${readingActivity.todayChapters} ch today")
            }
            Text(
                text = parts.joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            )
        }

        val incognito by (themePreferences?.incognito ?: kotlinx.coroutines.flow.MutableStateFlow(false)).collectAsState()
        if (incognito) {
            Text(
                text = "Incognito · reading isn't being recorded",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            )
        }
        val goalMinutes by (themePreferences?.dailyGoalMinutes ?: kotlinx.coroutines.flow.MutableStateFlow(0)).collectAsState()
        if (goalMinutes > 0) {
            DailyGoalBar(
                todayMinutes = readingActivity.todayMinutes,
                goalMinutes = goalMinutes,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }

        if (libraryNovels.isEmpty()) {
            // ── Empty state ─────────────────────────────────────
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(32.dp)
                ) {
                    Text(
                        text = "📚",
                        fontSize = 56.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Your library awaits",
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Browse novels or import an EPUB to get started",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                    Button(onClick = onBrowseClick) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Browse Novels")
                    }
                }
            }
        } else {
            // ── Dashboard sections — scrollable column of rails ──
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                Spacer(modifier = Modifier.height(20.dp))

                // ── Continue Reading ────────────────────────────
                if (continueReadingList.isNotEmpty()) {
                    SectionHeader(title = "Continue Reading")
                    Spacer(modifier = Modifier.height(10.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp)
                    ) {
                        items(
                            items = continueReadingList,
                            key = { it.novel.id }
                        ) { data ->
                            ContinueReadingCard(
                                data = data,
                                onClick = {
                                    if (data.audiobookId != null) onOpenAudiobook(data.audiobookId) else onContinueReading(
                                        data.novel.id,
                                        data.chapterId,
                                        data.chapterUrl,
                                        data.novelUrl
                                    )
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }

                // ── Recommended (computed on this phone; Home only reads the cache) ──
                RecommendedSection(
                    ui = recs,
                    onRefresh = viewModel::refreshRecs,
                    onOpen = { viewModel.recOpened(it); onNovelClick(it.id) },
                    onDismiss = viewModel::dismissRec,
                    onLike = viewModel::likeRec,
                    onToggleCollapsed = { viewModel.setRecsCollapsed(!recs.collapsed) },
                    onShown = viewModel::recShown
                )

                // ── A highlight from the past, a different one each day ──
                var sharingHighlight by remember { mutableStateOf<com.abhinavxt.novelforge.data.database.HighlightWithBook?>(null) }
                sharingHighlight?.let { item ->
                    com.abhinavxt.novelforge.ui.components.QuoteCardSheet(
                        quote = item.highlight.selectedText,
                        bookTitle = item.novelTitle,
                        author = item.novelAuthor,
                        highlightColor = item.highlight.color,
                        onDismiss = { sharingHighlight = null }
                    )
                }
                val allHighlights by remember { repository.getAllHighlightsWithBook() }.collectAsState(initial = emptyList())
                highlightOfTheDay(allHighlights, java.time.LocalDate.now().toEpochDay())?.let { today ->
                    SectionHeader(title = "From Your Highlights", action = "See all", onAction = onSeeHighlights)
                    Spacer(modifier = Modifier.height(10.dp))
                    HighlightCard(today, onOpenHighlight, Modifier.padding(horizontal = 16.dp), onShare = { sharingHighlight = it })
                    Spacer(modifier = Modifier.height(24.dp))
                }

                // ── Recently Updated ────────────────────────────
                // Only shown when the update checker found new chapters
                // the user hasn't opened yet. Tapping navigates to the
                // detail screen (which clears the badge itself).
                if (recentlyUpdated.isNotEmpty()) {
                    SectionHeader(
                        title = "Recently Updated",
                        action = "See all",
                        onAction = onSeeUpdates
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp)
                    ) {
                        items(
                            items = recentlyUpdated,
                            key = { it.id }
                        ) { novel ->
                            CoverRailItem(
                                novel = novel,
                                showNewChip = true,
                                onClick = { onNovelClick(novel.id) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }

                // ── From Your Library ───────────────────────────
                // 3×3 grid of the newest novels (getAllNovels() is
                // ORDER BY lastUpdatedAt DESC, so take(9) = 9 latest).
                // Static chunked Rows, not LazyVerticalGrid — a lazy
                // grid can't be nested inside this verticalScroll
                // Column (infinite-height constraint), and 9 items
                // don't need laziness. Overflow lives behind "See all"
                // → the Library tab, the canonical collection view.
                SectionHeader(
                    title = "From Your Library",
                    action = "See all",
                    onAction = onSeeLibrary
                )
                Spacer(modifier = Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    libraryNovels.take(9).chunked(3).forEach { rowNovels ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            rowNovels.forEach { novel ->
                                Box(
                                    modifier = Modifier.weight(1f),
                                    contentAlignment = Alignment.TopCenter
                                ) {
                                    CoverRailItem(
                                        novel = novel,
                                        onClick = { onNovelClick(novel.id) }
                                    )
                                }
                            }
                            // Keep cell widths stable on a short last row
                            repeat(3 - rowNovels.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                // ── Read it again ───────────────────────────────
                if (rereadList.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(24.dp))
                    SectionHeader(title = "Read it again")
                    Spacer(modifier = Modifier.height(10.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp)
                    ) {
                        items(items = rereadList, key = { it.id }) { novel ->
                            Box(modifier = Modifier.width(110.dp)) {
                                CoverRailItem(novel = novel, onClick = { onNovelClick(novel.id) })
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
        SnackbarHost(snackbar)
    }
}

// ── Section header with optional trailing action ─────────────────
@Composable
private fun SectionHeader(
    title: String,
    action: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium
        )
        if (action != null && onAction != null) {
            TextButton(onClick = onAction) {
                Text(
                    text = action,
                    style = MaterialTheme.typography.labelMedium
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

// ── Cover rail item: cover + title, optional "New" chip ──────────
@Composable
private fun CoverRailItem(
    novel: Novel,
    showNewChip: Boolean = false,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(100.dp)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box {
            NovelCover(
                coverUrl = novel.coverUrl,
                modifier = Modifier.novelCoverShared(novel.id),
                width = 100.dp,
                height = 140.dp
            )
            if (showNewChip) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = MaterialTheme.shapes.extraSmall,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                ) {
                    Text(
                        text = "New",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = novel.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

// ── Continue Reading card ────────────────────────────────────────
// Compact card for horizontal scroll — cover + title + progress
@Composable
private fun ContinueReadingCard(
    data: ContinueReadingData,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .width(260.dp)
            .clickable(onClick = onClick),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp)
        ) {
            // Cover with progress overlay
            val progress = if (data.totalChapters > 0)
                data.currentChapter.toFloat() / data.totalChapters.toFloat()
            else 0f

            NovelCover(
                coverUrl = data.novel.coverUrl,
                modifier = Modifier.novelCoverShared(data.novel.id),
                width = 56.dp,
                height = 78.dp,
                progress = progress
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = data.novel.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(2.dp))

                Text(
                    text = data.chapterTitle.ifEmpty { "Chapter ${data.currentChapter}" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(6.dp))

                if (data.audiobookId != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Headphones, contentDescription = null,
                            modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Audiobook",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    return@Column
                }

                // Animated progress bar
                val animatedProgress by animateFloatAsState(
                    targetValue = progress,
                    animationSpec = tween(durationMillis = 800, easing = EaseOutCubic),
                    label = "continueReadingProgress"
                )
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier.fillMaxWidth(),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )

                Spacer(modifier = Modifier.height(3.dp))

                Text(
                    text = "${data.currentChapter} / ${data.totalChapters}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }
    }
}

// ── Recommended: one rail per content type, or a state card ──────
@Composable
private fun RecommendedSection(
    ui: RecsUi,
    onRefresh: () -> Unit,
    onOpen: (RecCard) -> Unit,
    onDismiss: (RecCard) -> Unit,
    onLike: (RecCard) -> Unit,
    onShown: (RecCard) -> Unit,
    onToggleCollapsed: () -> Unit
) {
    if (ui.state == RecsState.OFF) return
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Recommended", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (ui.running) {
            Box(Modifier.size(48.dp).semantics { contentDescription = "Finding recommendations" }, contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        } else if (ui.state != RecsState.COLD) {
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh recommendations")
            }
        }
        IconButton(onClick = onToggleCollapsed, modifier = Modifier.semantics { stateDescription = if (ui.collapsed) "Collapsed" else "Expanded" }) {
            Icon(
                if (ui.collapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                contentDescription = if (ui.collapsed) "Expand recommendations" else "Collapse recommendations"
            )
        }
    }
    // Collapsed composes nothing below the header, so no card is counted as shown meanwhile.
    if (ui.collapsed) { Spacer(modifier = Modifier.height(24.dp)); return }
    when (ui.state) {
        RecsState.ROWS -> {
            RecRow("Novels", ui.novels, onOpen, onDismiss, onLike, onShown)
            RecRow("Manga & comics", ui.manga, onOpen, onDismiss, onLike, onShown)
        }
        RecsState.COLD -> RecMessage("Read a few books and NovelForge will suggest similar titles from your sources.")
        RecsState.LOADING -> RecMessage("Looking through your sources...")
        RecsState.FIND_FIRST -> RecMessage("Suggestions are worked out on this phone from your sources.", "Find recommendations", onRefresh)
        RecsState.EMPTY -> RecMessage(
            "No suggestions from your sources right now." +
                (recsLastRunText(ui.lastRun) { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(it) }
                    ?.let { " Last run: $it." } ?: ""),
            "Refresh", onRefresh
        )
        RecsState.OFF -> Unit
    }
    Spacer(modifier = Modifier.height(24.dp))
}

@Composable
private fun RecMessage(text: String, button: String? = null, onClick: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
        if (button != null) {
            Spacer(Modifier.height(8.dp))
            Button(onClick = onClick) { Text(button) }
        }
    }
}

@Composable
private fun RecRow(label: String, cards: List<RecCard>, onOpen: (RecCard) -> Unit, onDismiss: (RecCard) -> Unit, onLike: (RecCard) -> Unit, onShown: (RecCard) -> Unit) {
    if (cards.isEmpty()) return
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.outline,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    )
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
        items(cards, key = { it.id }) { card ->
            // Home is a scrolling Column, so composed does not mean seen: count once, when half the card is on screen.
            var counted by remember(card.dismissKey, card.batchAt) { mutableStateOf(false) }
            Box(Modifier.onGloballyPositioned {
                if (!counted && it.size.width > 0 && it.size.height > 0) {
                    val b = it.boundsInWindow() // already clipped by the scroll and row viewports
                    if (b.width * b.height >= 0.5f * it.size.width * it.size.height) { counted = true; onShown(card) }
                }
            }) { RecCardItem(card, { onOpen(card) }, { onDismiss(card) }, { onLike(card) }) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecCardItem(card: RecCard, onClick: () -> Unit, onDismiss: () -> Unit, onLike: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(
            modifier = Modifier
                .width(100.dp)
                .combinedClickable(onClickLabel = "Open details", onLongClickLabel = "More actions", onClick = onClick, onLongClick = { menu = true })
                // Same action for TalkBack users without needing a long-press.
                .semantics(mergeDescendants = true) {
                    contentDescription = "${card.title}. ${card.caption}"
                    customActions = listOf(
                        CustomAccessibilityAction("Like") { onLike(); true },
                        CustomAccessibilityAction("Not interested") { onDismiss(); true }
                    )
                }
        ) {
            NovelCover(coverUrl = card.coverUrl, width = 100.dp, height = 140.dp)
            Spacer(Modifier.height(6.dp))
            Text(card.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                card.caption,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Like") }, onClick = { menu = false; onLike() })
            DropdownMenuItem(text = { Text("Not interested") }, onClick = { menu = false; onDismiss() })
        }
    }
}
