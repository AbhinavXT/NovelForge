package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.ui.components.NovelCover
import com.abhinavxt.novelforge.ui.viewmodel.NovelDetailViewModel
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.tts.M4BAudiobookBuilder
import com.abhinavxt.novelforge.AppConfig
import com.abhinavxt.novelforge.data.NovelDownloadState
import com.abhinavxt.novelforge.data.database.BookmarkEntity
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel

// ─────────────────────────────────────────────────────────────────
// Split out of the original NovelDetailScreen.kt (Phase 3 refactor).
// Same package, pure move — no behavior change. Declarations used
// across files were promoted private → internal.
// ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NovelDetailContent(
    novel: Novel,
    isInLibrary: Boolean,
    onSetReadingPosition: (Chapter) -> Unit = {},
    onMarkReadUpTo: (Chapter) -> Unit = {},
    onMarkUnreadFrom: (Chapter) -> Unit = {},
    isLocalNovel: Boolean,
    isArchived: Boolean = false,
    downloadState: NovelDownloadState?,
    downloadingChapters: Set<String>,
    exportingChapters: Set<String>,
    audioExportedChapters: Set<String>,
    exportState: com.abhinavxt.novelforge.data.tts.AudioExporter.ExportState,
    bookmarks: List<BookmarkEntity>,
    bookmarkCount: Int,
    highlights: List<com.abhinavxt.novelforge.data.database.HighlightEntity> = emptyList(),
    highlightCount: Int = 0,
    newChapterCount: Int = 0,
    onMarkUpdateSeen: () -> Unit = {},
    onDeleteHighlight: (Long) -> Unit = {},
    onUpdateHighlightNote: (Long, String?) -> Unit = { _, _ -> },
    onToggleLibrary: () -> Unit,
    onChapterClick: (chapterId: String, chapterUrl: String) -> Unit,
    onReimport: () -> Unit = {},
    reimporting: Boolean = false,
    onDownloadChapter: (Chapter) -> Unit,
    onExportChapterAudio: (Chapter) -> Unit,
    onExportAllAudio: () -> Unit,
    onMakeAudiobook: () -> Unit = {},
    onExportRangeAudio: (fromChapter: Int, toChapter: Int) -> Unit,
    onCancelExport: () -> Unit,
    availableVoices: List<com.abhinavxt.novelforge.data.tts.VoiceInfo>,
    currentVoice: com.abhinavxt.novelforge.data.tts.VoiceInfo?,
    onVoiceSelected: (com.abhinavxt.novelforge.data.tts.VoiceInfo) -> Unit,
    onDownloadAll: () -> Unit,
    onDownloadNext: (count: Int?) -> Unit,
    onDownloadRange: (fromChapter: Int, toChapter: Int) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onUpdateBookmarkNote: (Long, String?) -> Unit,
    onBookmarkClick: (BookmarkEntity) -> Unit,
    onShowModelDownload: () -> Unit,
    onDeleteChapterDownload: (Chapter) -> Unit = {},
    pendingDeletes: Set<String> = emptySet(),
    onUndoChapterDelete: (Chapter) -> Unit = {},
    currentReadingChapterId: String? = null,
    hasProgress: Boolean = false,
    currentChapterNumber: Int = 0,
    currentPageIndex: Int = 0,
    chaptersDescending: Boolean = false,
    chapterSortMode: com.abhinavxt.novelforge.data.ChapterSortMode = com.abhinavxt.novelforge.data.ChapterSortMode.SOURCE,
    onChapterSortModeChange: (com.abhinavxt.novelforge.data.ChapterSortMode) -> Unit = {},
    groupPrefs: com.abhinavxt.novelforge.data.GroupPrefs = com.abhinavxt.novelforge.data.GroupPrefs(),
    onGroupPrefsChange: (com.abhinavxt.novelforge.data.GroupPrefs) -> Unit = {},
    chapterTitleMode: com.abhinavxt.novelforge.data.ChapterTitleMode = com.abhinavxt.novelforge.data.ChapterTitleMode.TITLE_AND_NUMBER,
    onChapterTitleModeChange: (com.abhinavxt.novelforge.data.ChapterTitleMode) -> Unit = {},
    groupByVolume: Boolean = false,
    onGroupByVolumeChange: (Boolean) -> Unit = {},
    onToggleChapterOrder: () -> Unit = {},
    estimatedTimeToFinish: String? = null,
    m4bBuildState: M4BAudiobookBuilder.BuildState = M4BAudiobookBuilder.BuildState.Idle,
    onGenerateM4B: () -> Unit = {},
    onCancelM4B: () -> Unit = {},
    onResetM4B: () -> Unit = {},
    viewModel: com.abhinavxt.novelforge.ui.viewmodel.NovelDetailViewModel? = null,
    /** Merged book: chapter id to the source name, for chapters a non-main source serves. */
    chapterSources: Map<String, String> = emptyMap(),
    /** Merged book: opens the "Read from..." choice for a chapter. Null when the book is not merged. */
    onReadFrom: ((Chapter) -> Unit)? = null,
    /** Merged book: the source line ("Royal Road + NovelBin"), opening the Sources sheet. */
    mergedSourcesLabel: String? = null,
    onOpenSources: () -> Unit = {},
    onOpenNovel: (novelId: String, novelUrl: String) -> Unit = { _, _ -> },
    onOpenTag: (tag: String, contentType: String) -> Unit = { _, _ -> },
    /** Raw-language book: the chip's label and action. Null for books already in the reader's language. */
    rawChip: Pair<String, () -> Unit>? = null,
    modifier: Modifier = Modifier
) {
    // Audio export, voices and M4B all read chapter text; a comic has none.
    val isComic = novel.contentType == "MANGA"
    var searchQuery by remember { mutableStateOf("") }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    // Chapter filters and multi-select live in the view model (remembered per series, survive recomposition).
    var localFilters by remember { mutableStateOf(com.abhinavxt.novelforge.data.ChapterFilters()) }
    val vmFilters = viewModel?.filters?.collectAsState()?.value
    val filters = vmFilters ?: localFilters
    fun updateFilters(next: com.abhinavxt.novelforge.data.ChapterFilters) {
        if (viewModel != null) viewModel.setFilters(next) else localFilters = next
    }
    val selection = viewModel?.selection?.collectAsState()?.value ?: emptySet()
    val chapterBookmarkIds = viewModel?.chapterBookmarkIds?.collectAsState()?.value ?: emptySet()
    val anyBookmarkIds = viewModel?.bookmarkedChapterIds?.collectAsState()?.value ?: emptySet()
    val selectionMode = selection.isNotEmpty()
    androidx.activity.compose.BackHandler(enabled = selectionMode) { viewModel?.clearChapterSelection() }
    LaunchedEffect(novel.chapters) { viewModel?.pruneSelection(novel.chapters.map { it.id }.toSet()) }
    var showDownloadRangeDialog by remember { mutableStateOf(false) }
    var showExportRangeDialog by remember { mutableStateOf(false) }
    val hasUploadDates = remember(novel.chapters) { novel.chapters.any { it.uploadDate != null } }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // Filter chapters based on search query and download filter
    val filteredChapters = remember(
        novel.chapters, searchQuery, filters, chaptersDescending, chapterSortMode, pendingDeletes, groupPrefs,
        chapterBookmarkIds, anyBookmarkIds, currentChapterNumber, hasProgress
    ) {
        buildChapterRows(
            com.abhinavxt.novelforge.data.orderChapters(novel.chapters, chapterSortMode, chaptersDescending),
            false, filters, searchQuery, pendingDeletes, groupPrefs,
            bookmarked = chapterBookmarkIds + anyBookmarkIds,
            isRead = { com.abhinavxt.novelforge.ui.viewmodel.isChapterRead(it.number, currentChapterNumber, hasProgress) }
        )
    }
    val volumeHeaders = remember(filteredChapters, groupByVolume) {
        if (groupByVolume) com.abhinavxt.novelforge.data.volumeHeaders(filteredChapters.map { it.chapter.title }) else emptyMap()
    }
    val displayedIds = remember(filteredChapters) { filteredChapters.map { it.chapter.id } }

    // Auto-scroll to current reading chapter on first load (the rows as filtered, not all chapters)
    var hasScrolledToReading by remember { mutableStateOf(false) }
    LaunchedEffect(novel.chapters, currentReadingChapterId) {
        if (!hasScrolledToReading && currentReadingChapterId != null && searchQuery.isBlank()) {
            val chapterIndex = filteredChapters.indexOfFirst { it.chapter.id == currentReadingChapterId }
            if (chapterIndex >= 0) {
                // Offset: header, description, tabRow, statusCard, stickyHeader(voice+search+filter) = 5
                listState.scrollToItem(5 + chapterIndex)
                hasScrolledToReading = true
            }
        }
    }
    LaunchedEffect(selectedTab) { if (selectedTab != 0) viewModel?.clearChapterSelection() }

    // ── Scanlator groups (parsed from "[Group]" at the end of chapter titles) ──
    val groups = remember(novel.chapters) { com.abhinavxt.novelforge.data.chapterGroups(novel.chapters) }
    var showGroupsDialog by remember { mutableStateOf(false) }
    var showDisplayDialog by remember { mutableStateOf(false) }
    if (showDisplayDialog) {
        ChapterDisplayDialog(
            titleMode = chapterTitleMode,
            onTitleModeChange = onChapterTitleModeChange,
            groupByVolume = groupByVolume,
            onGroupByVolumeChange = onGroupByVolumeChange,
            onDismiss = { showDisplayDialog = false }
        )
    }
    if (showGroupsDialog) {
        GroupsDialog(
            groups = groups,
            prefs = groupPrefs,
            onChange = onGroupPrefsChange,
            onDismiss = { showGroupsDialog = false }
        )
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize()
    ) {
        // Novel header (cover, title, buttons) — unchanged
        item {
            val liked = viewModel?.liked?.collectAsState()?.value ?: false
            NovelHeader(
                novel = novel,
                isInLibrary = isInLibrary,
                liked = liked,
                onToggleLiked = { viewModel?.toggleLiked() },
                rating = viewModel?.rating?.collectAsState()?.value ?: 0,
                onRate = { viewModel?.rate(it) },
                isLocalNovel = isLocalNovel,
                isArchived = isArchived,
                downloadState = downloadState,
                estimatedTimeToFinish = estimatedTimeToFinish,
                finishForecast = viewModel?.finishForecast?.collectAsState()?.value,
                onToggleLibrary = onToggleLibrary,
                hasProgress = hasProgress,
                currentChapterNumber = currentChapterNumber,
                currentPageIndex = currentPageIndex,
                onReimport = onReimport,
                reimporting = reimporting,
                onStartReading = {
                    val target = com.abhinavxt.novelforge.data.manga.readButtonChapterId(
                        novel.chapters.map { it.id }, currentReadingChapterId
                    )
                    novel.chapters.firstOrNull { it.id == target }?.let { chapter ->
                        onChapterClick(chapter.id, chapter.url)
                    }
                },
                mergedSourcesLabel = mergedSourcesLabel,
                onOpenSources = onOpenSources,
                onDownloadAll = onDownloadAll,
                onDownloadNext = onDownloadNext
            )
        }

        // ── NEW: Update changelog banner ────────────────────────
        // Shows when UpdateCheckerWorker found new chapters since
        // the user last viewed this novel. Auto-dismisses after 5 seconds.
        if (newChapterCount > 0) {
            item {
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(5000)
                    onMarkUpdateSeen()
                }

                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "$newChapterCount new chapter${if (newChapterCount > 1) "s" else ""} available!",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = "Since you last checked",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                            )
                        }
                    }
                }
            }
        }

        item {
            NovelDescription(description = novel.description)
        }

        if (rawChip != null) item {
            AssistChip(
                onClick = rawChip.second,
                label = { Text(rawChip.first) },
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }

        item {
            TagChips(novel.genres, onTagClick = { onOpenTag(it, novel.contentType) })
        }

        // On demand: it goes to the network. Above the tabs, since the chapter list below can be thousands long.
        if (viewModel != null) item {
            MoreLikeThis(viewModel, novel, onOpenNovel)
        }

        // ===== TAB ROW: Chapters / Bookmarks =====
        item {
            TabRow(
                selectedTabIndex = selectedTab,
                modifier = Modifier.fillMaxWidth()
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Chapters (${novel.chapters.size})") },
                    icon = {
                        Icon(
                            imageVector = Icons.Default.List,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )

                run {
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("Bookmarks") },
                        icon = {
                            // Show a badge with count when there are bookmarks
                            if (bookmarkCount > 0) {
                                BadgedBox(
                                    badge = {
                                        Badge { Text("$bookmarkCount") }
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Bookmark,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = Icons.Default.BookmarkBorder,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    )
                }
            }
        }

        // ===== TAB CONTENT =====
        when (selectedTab) {
            0 -> {
                // ===== CHAPTERS TAB =====

                // Compact status + actions card
                item {
                    val downloadedCount = novel.chapters.count { it.isDownloaded }
                    val exportedCount = audioExportedChapters.size
                    val totalCount = novel.chapters.size
                    val isAnyExporting = exportingChapters.isNotEmpty()

                    if (!isComic && (downloadedCount > 0 || exportedCount > 0 || !isLocalNovel) && AppConfig.ONLINE_SOURCES_ENABLED) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            ),
                            shape = MaterialTheme.shapes.medium
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                // Stats row
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (downloadedCount > 0) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                Icons.Default.DownloadDone,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = "$downloadedCount/$totalCount",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    if (exportedCount > 0) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                Icons.Default.MusicNote,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = MaterialTheme.colorScheme.tertiary
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = "$exportedCount/$totalCount",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.tertiary
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.weight(1f))

                                    // Export actions
                                    if (isAnyExporting) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Exporting…",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.outline
                                        )
                                        TextButton(
                                            onClick = onCancelExport,
                                            modifier = Modifier.heightIn(min = 28.dp),
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text("Cancel", style = MaterialTheme.typography.labelSmall)
                                        }
                                    } else {
                                        TextButton(
                                            onClick = onMakeAudiobook,
                                            modifier = Modifier.heightIn(min = 28.dp),
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text(
                                                text = androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.make_audiobook_short),
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                        if (exportedCount < totalCount) {
                                            TextButton(
                                                onClick = onExportAllAudio,
                                                modifier = Modifier.heightIn(min = 28.dp),
                                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.GraphicEq,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = if (exportedCount == 0) "Export" else "Export (${totalCount - exportedCount})",
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            }
                                            TextButton(
                                                onClick = { showExportRangeDialog = true },
                                                modifier = Modifier.heightIn(min = 28.dp),
                                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                            ) {
                                                Text("Range", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // M4B Audiobook generation — appears when all chapters are exported
                val allChaptersExported = audioExportedChapters.size == novel.chapters.size
                        && novel.chapters.isNotEmpty()
                if (!isComic && allChaptersExported) {
                    item {
                        OutlinedButton(
                            onClick = {
                                when (m4bBuildState) {
                                    is M4BAudiobookBuilder.BuildState.Building -> onCancelM4B()
                                    is M4BAudiobookBuilder.BuildState.Complete -> onResetM4B()
                                    is M4BAudiobookBuilder.BuildState.Error -> {
                                        onResetM4B()
                                        onGenerateM4B()
                                    }
                                    else -> onGenerateM4B()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                Icons.Default.GraphicEq,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            when (m4bBuildState) {
                                is M4BAudiobookBuilder.BuildState.Idle ->
                                    Text("Generate M4B Audiobook")
                                is M4BAudiobookBuilder.BuildState.Building -> {
                                    val s = m4bBuildState as M4BAudiobookBuilder.BuildState.Building
                                    Text("${s.phase} ${s.currentChapter}/${s.totalChapters} — Tap to Cancel")
                                }
                                is M4BAudiobookBuilder.BuildState.Complete ->
                                    Text("Audiobook ready! Tap to reset")
                                is M4BAudiobookBuilder.BuildState.Error -> {
                                    val s = m4bBuildState as M4BAudiobookBuilder.BuildState.Error
                                    Text("Error — Tap to retry")
                                }
                            }
                        }

                        // Progress indicator during build
                        if (m4bBuildState is M4BAudiobookBuilder.BuildState.Building) {
                            val buildState = m4bBuildState as M4BAudiobookBuilder.BuildState.Building
                            LinearProgressIndicator(
                                progress = { buildState.progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                            )
                            Text(
                                text = buildState.phase,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                            )
                        }

                        // Show file path on completion
                        if (m4bBuildState is M4BAudiobookBuilder.BuildState.Complete) {
                            val completeState = m4bBuildState as M4BAudiobookBuilder.BuildState.Complete
                            Text(
                                text = if (completeState.parts > 1) "Saved ${completeState.parts} parts in ${java.io.File(completeState.filePath).parent ?: completeState.filePath.substringBeforeLast('/')}" else "Saved: ${completeState.filePath}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                            )
                        }

                        // Show error message
                        if (m4bBuildState is M4BAudiobookBuilder.BuildState.Error) {
                            val errorState = m4bBuildState as M4BAudiobookBuilder.BuildState.Error
                            Text(
                                text = errorState.message,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                // Voice picker + search bar + filters — sticky
                stickyHeader {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                    ) {
                        // Voice picker row
                        if (!isComic) {
                            AudioVoicePicker(
                                availableVoices = availableVoices,
                                currentVoice = currentVoice,
                                onVoiceSelected = onVoiceSelected,
                                onShowModelDownload = onShowModelDownload
                            )
                        }

                        // Search + filter in one block
                        ChapterSearchBar(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            resultCount = filteredChapters.size,
                            totalCount = novel.chapters.size
                        )

                        val downloadedCount = novel.chapters.count { it.isDownloaded }
                        if (selectionMode && viewModel != null) {
                            val selectedChapters = filteredChapters.map { it.chapter }.filter { it.id in selection }
                            ChapterSelectionBar(
                                count = selection.size,
                                selected = selectedChapters,
                                allChapters = novel.chapters,
                                canDownload = !isLocalNovel && AppConfig.ONLINE_SOURCES_ENABLED,
                                canDeleteDownload = com.abhinavxt.novelforge.data.manga.isRemoteComic(novel.id, novel.contentType),
                                chapterBookmarked = chapterBookmarkIds,
                                currentChapterNumber = currentChapterNumber,
                                hasProgress = hasProgress,
                                onClose = { viewModel.clearChapterSelection() },
                                onSelectAll = { viewModel.selectAllChapters(displayedIds) },
                                onInvert = { viewModel.invertChapterSelection(displayedIds) },
                                onFillRange = { viewModel.fillChapterRange(displayedIds) },
                                onDownload = { viewModel.enqueueDownload(it); viewModel.clearChapterSelection() },
                                onDeleteDownload = { viewModel.deleteChapterDownloads(it); viewModel.clearChapterSelection() },
                                onBookmark = { viewModel.toggleChapterBookmarks(it); viewModel.clearChapterSelection() },
                                onMarkReadUpTo = { onMarkReadUpTo(it); viewModel.clearChapterSelection() },
                                onMarkUnreadFrom = { onMarkUnreadFrom(it); viewModel.clearChapterSelection() },
                                onStartReading = { onSetReadingPosition(it); viewModel.clearChapterSelection() },
                                onReadFrom = onReadFrom?.let { f -> { c -> f(c); viewModel.clearChapterSelection() } }
                            )
                        } else Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                            FilterChip(
                                selected = !filters.isActive,
                                onClick = { updateFilters(com.abhinavxt.novelforge.data.ChapterFilters()) },
                                label = { Text("All", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.heightIn(min = 28.dp)
                            )
                            FilterChip(
                                selected = filters.unread,
                                onClick = { updateFilters(filters.copy(unread = !filters.unread)) },
                                label = { Text("Unread", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.heightIn(min = 28.dp)
                            )
                            if (downloadedCount > 0 || filters.downloaded) {
                                FilterChip(
                                    selected = filters.downloaded,
                                    onClick = { updateFilters(filters.copy(downloaded = !filters.downloaded)) },
                                    label = { Text("Downloaded ($downloadedCount)", style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier.heightIn(min = 28.dp)
                                )
                            }
                            if (anyBookmarkIds.isNotEmpty() || chapterBookmarkIds.isNotEmpty() || filters.bookmarked) {
                                FilterChip(
                                    selected = filters.bookmarked,
                                    onClick = { updateFilters(filters.copy(bookmarked = !filters.bookmarked)) },
                                    label = { Text("Bookmarked", style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier.heightIn(min = 28.dp)
                                )
                            }

                            if (groups.size >= 2) {
                                FilterChip(
                                    selected = !groupPrefs.isDefault,
                                    onClick = { showGroupsDialog = true },
                                    label = { Text("Groups", style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier.heightIn(min = 28.dp)
                                )
                            }

                            FilterChip(
                                selected = chapterSortMode == com.abhinavxt.novelforge.data.ChapterSortMode.NUMBER,
                                onClick = {
                                    onChapterSortModeChange(
                                        if (chapterSortMode == com.abhinavxt.novelforge.data.ChapterSortMode.NUMBER)
                                            com.abhinavxt.novelforge.data.ChapterSortMode.SOURCE
                                        else com.abhinavxt.novelforge.data.ChapterSortMode.NUMBER
                                    )
                                },
                                label = { Text("By number", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.heightIn(min = 28.dp)
                            )
                            if (hasUploadDates || chapterSortMode == com.abhinavxt.novelforge.data.ChapterSortMode.DATE) {
                                FilterChip(
                                    selected = chapterSortMode == com.abhinavxt.novelforge.data.ChapterSortMode.DATE,
                                    onClick = {
                                        onChapterSortModeChange(
                                            if (chapterSortMode == com.abhinavxt.novelforge.data.ChapterSortMode.DATE)
                                                com.abhinavxt.novelforge.data.ChapterSortMode.SOURCE
                                            else com.abhinavxt.novelforge.data.ChapterSortMode.DATE
                                        )
                                    },
                                    label = { Text("By date", style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier.heightIn(min = 28.dp)
                                )
                            }
                            FilterChip(
                                selected = chapterTitleMode != com.abhinavxt.novelforge.data.ChapterTitleMode.TITLE_AND_NUMBER || groupByVolume,
                                onClick = { showDisplayDialog = true },
                                label = { Text("Display", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.heightIn(min = 28.dp)
                            )
                            IconButton(onClick = onToggleChapterOrder, modifier = Modifier.size(28.dp)) {
                                Icon(
                                    imageVector = if (chaptersDescending) Icons.Default.ArrowDownward else Icons.Default.ArrowUpward,
                                    contentDescription = if (chaptersDescending) "Newest first. Tap for oldest first" else "Oldest first. Tap for newest first",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            if (!isLocalNovel && AppConfig.ONLINE_SOURCES_ENABLED) {
                                TextButton(
                                    onClick = { showDownloadRangeDialog = true },
                                    modifier = Modifier.heightIn(min = 28.dp),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Range", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            }
                        }

                        HorizontalDivider()
                    }
                }

                if (novel.chapters.isEmpty() && isComic) {
                    item {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No chapters can be read here. This source only links to the publisher's site for this title.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                } else if (filteredChapters.isEmpty() && filters.isActive && searchQuery.isBlank()) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "No chapters match these filters",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                            TextButton(onClick = { updateFilters(com.abhinavxt.novelforge.data.ChapterFilters()) }) {
                                Text("Clear filters")
                            }
                        }
                    }
                } else if (filteredChapters.isEmpty() && searchQuery.isNotBlank()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No chapters found for \"$searchQuery\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = filteredChapters,
                        key = { _, row -> row.chapter.id }
                    ) { index, row ->
                        val chapter = row.chapter
                        volumeHeaders[index]?.let { volume ->
                            Text(
                                text = "Volume $volume",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
                            )
                        }
                        ChapterListItem(
                            pendingDelete = row.pendingDelete,
                            onUndoDelete = { onUndoChapterDelete(chapter) },
                            chapter = chapter,
                            isDownloading = chapter.id in downloadingChapters,
                            isExporting = chapter.id in exportingChapters,
                            isAudioExported = chapter.id in audioExportedChapters,
                            exportState = exportState,
                            isLocalNovel = isLocalNovel,
                            isComic = isComic,
                            titleMode = chapterTitleMode,
                            isRead = com.abhinavxt.novelforge.ui.viewmodel.isChapterRead(chapter.number, currentChapterNumber, hasProgress),
                            canDeleteDownload = com.abhinavxt.novelforge.data.manga.isRemoteComic(novel.id, novel.contentType),
                            onDeleteDownload = { onDeleteChapterDownload(chapter) },
                            selectionMode = selectionMode,
                            selected = chapter.id in selection,
                            sourceLabel = chapterSources[chapter.id],
                            bookmark = when {
                                chapter.id in chapterBookmarkIds -> ChapterBookmarkMark.Chapter
                                chapter.id in anyBookmarkIds -> ChapterBookmarkMark.Page
                                else -> ChapterBookmarkMark.None
                            },
                            onClick = {
                                if (selectionMode) viewModel?.toggleChapterSelected(chapter.id)
                                else if (com.abhinavxt.novelforge.data.manga.needsComicReimport(isArchived, novel.contentType, isLocalNovel)) onReimport() else onChapterClick(chapter.id, chapter.url)
                            },
                            onLongPress = { viewModel?.longPressChapter(chapter.id, displayedIds) },
                            onDownload = { onDownloadChapter(chapter) },
                            onExportAudio = { onExportChapterAudio(chapter) },
                            onCancelExport = onCancelExport
                        )
                    }
                }
            }

            1 -> {
                // ===== BOOKMARKS TAB =====

                if (bookmarks.isEmpty()) {
                    // Empty state with helpful instructions
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    imageVector = Icons.Default.BookmarkBorder,
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp),
                                    tint = MaterialTheme.colorScheme.outline
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = "No bookmarks yet",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.outline
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (isComic) "Press and hold a page while reading to bookmark it"
                                    else "Long-press any paragraph while reading to bookmark it",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.outline,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    items(
                        items = bookmarks,
                        key = { it.id }
                    ) { bookmark ->
                        BookmarkListItem(
                            bookmark = bookmark,
                            isComic = isComic,
                            onClick = {
                                // A whole-chapter bookmark has no position: open the chapter at its start.
                                if (com.abhinavxt.novelforge.data.isChapterBookmark(bookmark)) onChapterClick(bookmark.chapterId, bookmark.chapterUrl)
                                else onBookmarkClick(bookmark)
                            },
                            onDelete = { onDeleteBookmark(bookmark.id) },
                            onEditNote = { note -> onUpdateBookmarkNote(bookmark.id, note) }
                        )
                    }
                }
            }
        }
    }

    // Download Range Dialog
    if (showDownloadRangeDialog) {
        DownloadRangeDialog(
            totalChapters = novel.chapters.size,
            onConfirm = { from, to ->
                onDownloadRange(from, to)
                showDownloadRangeDialog = false
            },
            chapterTitleAt = { novel.chapters.getOrNull(it - 1)?.title },
            onDismiss = { showDownloadRangeDialog = false }
        )
    }

    // Export Range Dialog
    if (showExportRangeDialog) {
        val res = androidx.compose.ui.platform.LocalContext.current.resources
        DownloadRangeDialog(
            totalChapters = novel.chapters.size,
            title = "Export Chapters as Audio",
            confirmLabel = "Export",
            description = "Export a range of chapters as audio files. Already exported chapters are skipped.",
            chapterTitleAt = { novel.chapters.getOrNull(it - 1)?.title },
            initialFrom = com.abhinavxt.novelforge.data.tts.positionOfChapterNumber(
                novel.chapters, { it.number }, currentChapterNumber, hasProgress
            ) ?: 1,
            selectionSummary = { from, to ->
                val counts = com.abhinavxt.novelforge.data.tts.countRangeExport(
                    novel.chapters, { it.id }, audioExportedChapters, from, to
                )
                if (counts.alreadyExported == 0) res.getQuantityString(com.abhinavxt.novelforge.R.plurals.audio_export_range_count, counts.toExport, counts.toExport)
                else res.getQuantityString(com.abhinavxt.novelforge.R.plurals.audio_export_range_count_done, counts.toExport, counts.toExport, counts.alreadyExported)
            },
            onConfirm = { from, to ->
                onExportRangeAudio(from, to)
                showExportRangeDialog = false
            },
            onDismiss = { showExportRangeDialog = false }
        )
    }
}

@Composable
private fun ChapterSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    resultCount: Int,
    totalCount: Int
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        placeholder = { Text("Search chapters or enter number") },
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = "Search"
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = "Clear search"
                    )
                }
            }
        },
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        supportingText = if (query.isNotBlank()) {
            { Text("$resultCount of $totalCount chapters") }
        } else null
    )
}

/** Per-series scanlator group choices: show or hide each group, star preferred ones, hide duplicate numbers. */
@Composable
private fun GroupsDialog(
    groups: List<Pair<String, Int>>,
    prefs: com.abhinavxt.novelforge.data.GroupPrefs,
    onChange: (com.abhinavxt.novelforge.data.GroupPrefs) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scanlation groups") },
        text = {
            Column {
                LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                    items(groups.size) { i ->
                        val (name, count) = groups[i]
                        val preferred = name in prefs.preferred
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Checkbox(
                                checked = name !in prefs.hidden,
                                onCheckedChange = { show ->
                                    onChange(prefs.copy(hidden = if (show) prefs.hidden - name else prefs.hidden + name))
                                }
                            )
                            Text(
                                "$name ($count)", modifier = Modifier.weight(1f), maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                            IconButton(onClick = {
                                onChange(prefs.copy(preferred = if (preferred) prefs.preferred - name else prefs.preferred + name))
                            }) {
                                Icon(
                                    imageVector = if (preferred) Icons.Default.Star else Icons.Default.StarBorder,
                                    contentDescription = if (preferred) "Remove $name from preferred" else "Prefer $name"
                                )
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Hide duplicate chapter numbers", modifier = Modifier.weight(1f))
                    androidx.compose.material3.Switch(
                        checked = prefs.dedupe,
                        onCheckedChange = { onChange(prefs.copy(dedupe = it)) }
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = {
            if (!prefs.isDefault) {
                TextButton(onClick = { onChange(com.abhinavxt.novelforge.data.GroupPrefs()) }) { Text("Reset") }
            }
        }
    )
}


/** The refresh button; while a load runs it is a spinner, so a tap visibly does something and cannot repeat. */
@Composable
private fun MoreLikeRefresh(loading: Boolean, onClick: () -> Unit) {
    if (loading) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(20.dp).semantics { contentDescription = "Loading similar books" }, strokeWidth = 2.dp)
    } else IconButton(onClick = onClick) { Icon(Icons.Default.Refresh, contentDescription = "Refresh suggestions") }
}

@Composable
private fun MoreLikeThis(viewModel: NovelDetailViewModel, novel: Novel, onOpen: (String, String) -> Unit) {
    val state by viewModel.moreLike.collectAsState()
    val items = state.items
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        when {
            state.loading && items.isNullOrEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("Finding similar books...", style = MaterialTheme.typography.bodyMedium)
            }
            items == null -> Column {
                OutlinedButton(onClick = { viewModel.loadMoreLike(novel) }) { Text("More like this") }
                if (state.failed) Text("Could not load suggestions. Try again.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            items.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Nothing found", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
                MoreLikeRefresh(state.loading) { viewModel.loadMoreLike(novel) }
            }
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("More like this", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    MoreLikeRefresh(state.loading) { viewModel.loadMoreLike(novel) }
                }
                if (state.failed) Text("Could not refresh suggestions. Try again.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(items, key = { it.id }) { c ->
                        Column(
                            Modifier.width(100.dp).clickable(onClickLabel = "Open details") {
                                onOpen(c.id, SourceManager.constructNovelUrl(c.id))
                            }
                        ) {
                            NovelCover(coverUrl = c.coverUrl, width = 100.dp, height = 140.dp)
                            Spacer(Modifier.height(6.dp))
                            Text(c.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
