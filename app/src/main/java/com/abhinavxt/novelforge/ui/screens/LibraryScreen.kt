package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.data.source.SourceManager
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.RadioButton
import com.abhinavxt.novelforge.data.database.ReadingStatus
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import com.abhinavxt.novelforge.data.HiddenLibrary
import com.abhinavxt.novelforge.ui.components.AppLock
import com.abhinavxt.novelforge.ui.components.credentialIntent
import com.abhinavxt.novelforge.ui.components.requestDeviceCredential
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.ManageSearch
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import android.widget.Toast
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import com.abhinavxt.novelforge.data.epub.DocumentFormat
import com.abhinavxt.novelforge.data.epub.LibraryFolder
import com.abhinavxt.novelforge.util.AnnotationExporter
import com.abhinavxt.novelforge.util.EpubExporter
import kotlinx.coroutines.launch
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.abhinavxt.novelforge.data.LibraryCoverSize
import com.abhinavxt.novelforge.data.LibraryGridStyle
import com.abhinavxt.novelforge.data.LibraryGroupBy
import com.abhinavxt.novelforge.data.LibraryViewMode
import com.abhinavxt.novelforge.data.database.CategoryEntity
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ThemePreferences
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.ui.components.BookProgressBar
import com.abhinavxt.novelforge.ui.components.CoverProgressBar
import com.abhinavxt.novelforge.ui.components.FinishedBadge
import com.abhinavxt.novelforge.ui.components.NovelCover
import com.abhinavxt.novelforge.ui.components.novelCoverShared
import com.abhinavxt.novelforge.ui.components.OfflineBanner
import com.abhinavxt.novelforge.ui.components.ArchiveProblemDialog
import com.abhinavxt.novelforge.ui.viewmodel.BookProgress
import com.abhinavxt.novelforge.ui.viewmodel.ImportState
import com.abhinavxt.novelforge.ui.viewmodel.LibraryFilter
import com.abhinavxt.novelforge.ui.viewmodel.LibraryTypeFilter
import com.abhinavxt.novelforge.ui.viewmodel.isComic
import com.abhinavxt.novelforge.ui.viewmodel.LibrarySort
import com.abhinavxt.novelforge.ui.viewmodel.unreadFor
import com.abhinavxt.novelforge.ui.viewmodel.LibraryViewModel
import com.abhinavxt.novelforge.ui.viewmodel.showNoCategoriesText
import com.abhinavxt.novelforge.util.NetworkMonitor
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    repository: NovelRepository,
    themePreferences: ThemePreferences,
    onNovelClick: (String) -> Unit,
    onTextSearchClick: () -> Unit = {},
    onHighlightsClick: () -> Unit = {},
    onVocabularyClick: () -> Unit = {},
    /** Hands a pasted URL to the add-from-URL screen. */
    onImportUrlClick: (String) -> Unit = {},
    onAnnasArchiveClick: () -> Unit = {},
    onCatalogsClick: () -> Unit = {},
    /** Opens the reading-list import screen (route reading_list_import). */
    onImportReadingListClick: () -> Unit = {},
    onComicHistoryClick: () -> Unit = {},
    networkMonitor: NetworkMonitor,
    viewModel: LibraryViewModel = viewModel(
        factory = LibraryViewModel.provideFactory(repository, LocalContext.current)
    )
) {
    val novels by viewModel.libraryNovels.collectAsState()
    val importState by viewModel.importState.collectAsState()
    val currentFilter by viewModel.currentFilter.collectAsState()
    val typeFilter by viewModel.typeFilter.collectAsState()
    val tagFilter by viewModel.tagFilter.collectAsState()
    val tagCounts by viewModel.tagCounts.collectAsState()
    var showTagDialog by remember { mutableStateOf(false) }
    val currentSort by viewModel.currentSort.collectAsState()
    val novelsWithUpdates by viewModel.novelsWithUpdates.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val viewMode by themePreferences.libraryViewMode.collectAsState()
    val coverSize by themePreferences.libraryCoverSize.collectAsState()
    val gridStyle by themePreferences.libraryGridStyle.collectAsState()
    val groupBy by viewModel.groupBy.collectAsState()
    val groups by viewModel.groups.collectAsState()
    val selectedGroupKey by viewModel.selectedGroupKey.collectAsState()
    val showUnread by themePreferences.libraryShowUnread.collectAsState()
    val showDownloaded by themePreferences.libraryShowDownloaded.collectAsState()
    val bookCounts by viewModel.bookCounts.collectAsState()
    val bookProgress by viewModel.bookProgress.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val manageCategories by viewModel.manageCategories.collectAsState()
    val selectedCategoryId by viewModel.selectedCategoryId.collectAsState()
    val novelCategoryMap by viewModel.novelCategoryMap.collectAsState()
    val archivedIds by viewModel.archivedIds.collectAsState()
    val selection by viewModel.selection.collectAsState()
    val selecting = selection.isNotEmpty()
    var bulkCategories by remember { mutableStateOf(false) }
    var bulkStatus by remember { mutableStateOf(false) }
    var bulkConfirm by remember { mutableStateOf<BulkConfirm?>(null) }
    // Back leaves selection mode first, before leaving the screen.
    androidx.activity.compose.BackHandler(enabled = selecting) { viewModel.clearSelection() }

    // ── Screen-level dialog state (Phase 6) ──────────────────────
    // Long-pressing a novel (list or grid) opens the options dialog;
    // from there the user can edit categories or remove the novel.
    var optionsNovel by remember { mutableStateOf<Novel?>(null) }
    var categoriesNovel by remember { mutableStateOf<Novel?>(null) }
    var statusNovel by remember { mutableStateOf<Novel?>(null) }
    var migrateNovel by remember { mutableStateOf<Novel?>(null) }
    // A merged book has no single source to move from.
    val mergedIds by repository.observeMergedEntryIds().collectAsState(initial = emptySet())
    val readingStatuses by viewModel.readingStatuses.collectAsState()
    var removeNovel by remember { mutableStateOf<Novel?>(null) }
    var showManageCategories by remember { mutableStateOf(false) }

    // ── Add-to-library entry points ──────────────────────────────
    // The FAB now offers two: an EPUB file, or any web page URL.
    var addMenuExpanded by remember { mutableStateOf(false) }
    if (showTagDialog) {
        TagPickerDialog(tagCounts, tagFilter, onPick = viewModel::setTagFilter, onDismiss = { showTagDialog = false })
    }
    var showUrlDialog by remember { mutableStateOf(false) }

    val exportScope = rememberCoroutineScope()
    val exportContext = LocalContext.current

    // Hidden titles: revealing asks for the device credential (nothing to ask when no screen lock is set).
    val revealed by viewModel.revealed.collectAsState()
    var libraryMenu by remember { mutableStateOf(false) }
    val credentialLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) HiddenLibrary.reveal(exportContext)
    }
    val revealHidden = {
        val activity = generateSequence(exportContext) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()
        if (activity == null || !AppLock.hasScreenLock(exportContext)) {
            HiddenLibrary.reveal(exportContext)
        } else {
            val handled = requestDeviceCredential(
                activity, "Show hidden titles",
                onSuccess = { HiddenLibrary.reveal(exportContext) },
                onFail = {}
            )
            if (!handled) credentialIntent(exportContext, "Show hidden titles")
                ?.let { credentialLauncher.launch(it) } ?: HiddenLibrary.reveal(exportContext)
        }
    }

    // ── Archive prompts ──────────────────────────────────────────
    // A restore that needs the user (file missing, file changed) arrives as
    // an event; it is copied into local state so the dialog outlives the
    // event being consumed.
    var archiveProblem by remember {
        mutableStateOf<com.abhinavxt.novelforge.ui.viewmodel.ArchiveEvent.NeedsFile?>(null)
    }
    var locateFor by remember { mutableStateOf<Novel?>(null) }
    val locateFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val novel = locateFor
        locateFor = null
        if (uri != null && novel != null) viewModel.restore(novel, fileUri = uri)
    }
    val snackbarHostState = remember { SnackbarHostState() }
    // Collected once for the screen's lifetime. Keying the effect on the
    // event instead would restart it as each event is consumed, cancelling
    // the snackbar it had just opened.
    LaunchedEffect(viewModel) {
        viewModel.archiveEvent.collect { event ->
            when (event) {
                // A snackbar, not a toast: the refusal reasons run to two or
                // three lines, which a toast truncates.
                is com.abhinavxt.novelforge.ui.viewmodel.ArchiveEvent.Message ->
                    snackbarHostState.showSnackbar(event.text, duration = SnackbarDuration.Long)
                is com.abhinavxt.novelforge.ui.viewmodel.ArchiveEvent.NeedsFile ->
                    archiveProblem = event
            }
        }
    }
    archiveProblem?.let { event ->
        ArchiveProblemDialog(
            problem = event.problem,
            onLocateFile = {
                archiveProblem = null
                locateFor = event.novel
                locateFileLauncher.launch(DocumentFormat.PICKER_MIME_TYPES)
            },
            onRestoreAnyway = {
                archiveProblem = null
                viewModel.restoreAnyway(event.novel)
            },
            onDismiss = { archiveProblem = null }
        )
    }

    optionsNovel?.let { novel ->
        NovelOptionsDialog(
            novel = novel,
            isArchived = novel.id in archivedIds,
            onArchive = {
                optionsNovel = null
                viewModel.archive(novel)
            },
            onRestore = {
                optionsNovel = null
                viewModel.restore(novel)
            },
            onEditCategories = {
                optionsNovel = null
                categoriesNovel = novel
            },
            onSetStatus = {
                optionsNovel = null
                statusNovel = novel
            },
            onMigrate = if (SourceManager.getSourceFromNovelId(novel.id) != null && novel.id !in mergedIds) {
                {
                    optionsNovel = null
                    migrateNovel = novel
                }
            } else null,
            onExportAnnotations = {
                optionsNovel = null
                exportScope.launch {
                    val result = AnnotationExporter.exportAndShare(
                        context = exportContext,
                        repository = repository,
                        novelId = novel.id,
                        novelTitle = novel.title
                    )
                    if (result is AnnotationExporter.ExportResult.Empty) {
                        Toast.makeText(
                            exportContext,
                            "No highlights or notes in \"${novel.title}\" yet",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else if (result is AnnotationExporter.ExportResult.Error) {
                        Toast.makeText(exportContext, result.message, Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onExportEpub = {
                optionsNovel = null
                Toast.makeText(exportContext, "Exporting EPUB…", Toast.LENGTH_SHORT).show()
                exportScope.launch {
                    // An archived book has no stored text to export; bring
                    // it back first. On failure the restore prompt is up.
                    if (!viewModel.ensureRestored(novel)) return@launch
                    val result = EpubExporter.exportAndShare(
                        context = exportContext,
                        repository = repository,
                        novelId = novel.id,
                        novelTitle = novel.title
                    )
                    when (result) {
                        is EpubExporter.ExportResult.Empty -> Toast.makeText(
                            exportContext,
                            "No downloaded chapters in \"${novel.title}\" — download some first",
                            Toast.LENGTH_SHORT
                        ).show()
                        is EpubExporter.ExportResult.Error -> Toast.makeText(
                            exportContext, result.message, Toast.LENGTH_SHORT
                        ).show()
                        is EpubExporter.ExportResult.Shared -> { /* share sheet is up */ }
                    }
                }
            },
            onRemove = {
                optionsNovel = null
                removeNovel = novel
            },
            onDismiss = { optionsNovel = null }
        )
    }

    if (bulkCategories && selecting) {
        val initial = remember(selection, novelCategoryMap) {
            com.abhinavxt.novelforge.ui.viewmodel.categoryDialogState(selection, novelCategoryMap)
        }
        BulkCategoryDialog(
            categories = categories,
            initial = initial,
            onSave = { final ->
                val (add, remove) = com.abhinavxt.novelforge.ui.viewmodel.categoryChanges(initial, final)
                viewModel.applyCategoryChanges(add, remove)
                bulkCategories = false
            },
            onManageCategories = {
                bulkCategories = false
                showManageCategories = true
            },
            onDismiss = { bulkCategories = false }
        )
    }

    if (bulkStatus && selecting) {
        ReadingStatusDialog(
            current = null,
            onPick = {
                viewModel.setSelectedStatus(it)
                bulkStatus = false
            },
            onDismiss = { bulkStatus = false }
        )
    }

    bulkConfirm?.let { action ->
        val n = selection.size
        val titles = if (n == 1) "1 title" else "$n titles"
        AlertDialog(
            onDismissRequest = { bulkConfirm = null },
            title = {
                Text(
                    when (action) {
                        BulkConfirm.MARK_READ -> "Mark $titles read?"
                        BulkConfirm.MARK_UNREAD -> "Mark $titles unread?"
                        BulkConfirm.REMOVE -> "Remove $titles from library?"
                    }
                )
            },
            text = {
                Text(
                    when (action) {
                        BulkConfirm.MARK_READ ->
                            "The reading position moves to the last chapter and the status becomes Completed. Nothing is deleted."
                        BulkConfirm.MARK_UNREAD ->
                            "The reading position moves back to the first chapter. Nothing is deleted."
                        BulkConfirm.REMOVE ->
                            "Their chapters, downloads, highlights and progress are removed from this device."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when (action) {
                            BulkConfirm.MARK_READ -> viewModel.markSelectedRead(true)
                            BulkConfirm.MARK_UNREAD -> viewModel.markSelectedRead(false)
                            BulkConfirm.REMOVE -> viewModel.removeSelectedFromLibrary()
                        }
                        bulkConfirm = null
                    }
                ) { Text(if (action == BulkConfirm.REMOVE) "Remove" else "Confirm") }
            },
            dismissButton = { TextButton(onClick = { bulkConfirm = null }) { Text("Cancel") } }
        )
    }

    migrateNovel?.let { novel ->
        MigrateSourceDialog(novel = novel, repository = repository, onDismiss = { migrateNovel = null })
    }

    statusNovel?.let { novel ->
        ReadingStatusDialog(
            current = readingStatuses[novel.id],
            onPick = {
                viewModel.setReadingStatus(novel.id, it)
                statusNovel = null
            },
            onDismiss = { statusNovel = null }
        )
    }

    categoriesNovel?.let { novel ->
        CategoryAssignDialog(
            novel = novel,
            categories = categories,
            initialSelected = novelCategoryMap[novel.id] ?: emptySet(),
            onSave = { ids ->
                viewModel.setNovelCategories(novel.id, ids)
                categoriesNovel = null
            },
            onManageCategories = {
                categoriesNovel = null
                showManageCategories = true
            },
            onDismiss = { categoriesNovel = null }
        )
    }

    removeNovel?.let { novel ->
        AlertDialog(
            onDismissRequest = { removeNovel = null },
            title = { Text("Remove from library?") },
            text = { Text("\"${novel.title}\" will be removed from your library.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.removeFromLibrary(novel.id)
                        removeNovel = null
                    }
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { removeNovel = null }) { Text("Cancel") }
            }
        )
    }

    if (showManageCategories) {
        ManageCategoriesDialog(
            categories = manageCategories,
            revealed = revealed,
            onCreate = { name -> viewModel.createCategory(name) },
            onDelete = { id -> viewModel.deleteCategory(id) },
            onUpdate = { id -> viewModel.updateCategory(id) },
            onSetHidden = { id, hidden -> viewModel.setCategoryHidden(id, hidden) },
            onDismiss = { showManageCategories = false }
        )
    }

    // File picker launcher for importable documents (.epub, .txt, .md).
    // Multi-select, because the realistic case is a reader who already
    // owns a shelf of books and wants them all in, not one at a time.
    val epubPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) viewModel.importDocuments(uris)
    }
    val onboardingAction by com.abhinavxt.novelforge.data.Onboarding.pendingAction.collectAsState()
    LaunchedEffect(onboardingAction) {
        if (com.abhinavxt.novelforge.data.Onboarding.pendingAction.compareAndSet(
                com.abhinavxt.novelforge.data.Onboarding.Action.IMPORT_EPUB, null)
        ) epubPickerLauncher.launch(DocumentFormat.PICKER_MIME_TYPES)
    }

    // Library folder — the reader keeps books on disk for other apps and
    // wants them here without copying anything. Read permission only: this
    // folder is a source, and NovelForge never writes into it.
    val context = LocalContext.current
    var libraryFolderUri by remember {
        mutableStateOf(LibraryFolder.getFolderUri(context))
    }
    val libraryFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            // Without persisting, the grant dies with the process and the
            // next scan finds a folder it can no longer open.
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            LibraryFolder.setFolderUri(context, uri.toString())
            libraryFolderUri = uri.toString()
            viewModel.scanLibraryFolder()
        }
    }

    // Recomputed when the menu opens and after any import settles, so the
    // entry appears as soon as a book is deleted and disappears once the
    // removed books have been pulled back in.
    val removedCount by remember(addMenuExpanded, importState) {
        mutableStateOf(LibraryFolder.getIgnoredUris(context).size)
    }

    // Snackbar for import results

    // Refresh downloads when screen is shown
    LaunchedEffect(Unit) {
        viewModel.refreshDownloads()
    }

    LaunchedEffect(importState) {
        when (val state = importState) {
            is ImportState.Success -> {
                snackbarHostState.showSnackbar(
                    message = "Imported \"${state.title}\" (${state.chapterCount} ${if (state.chapterCount == 1) "chapter" else "chapters"})",
                    duration = SnackbarDuration.Short
                )
                viewModel.clearImportState()
            }
            is ImportState.Error -> {
                snackbarHostState.showSnackbar(
                    message = state.message,
                    duration = SnackbarDuration.Long
                )
                viewModel.clearImportState()
            }
            is ImportState.AlreadyInLibrary -> {
                snackbarHostState.showSnackbar(
                    message = "Already in your library as \"${state.existingTitle}\"",
                    duration = SnackbarDuration.Short
                )
                viewModel.clearImportState()
            }
            is ImportState.BatchDone -> {
                val books = if (state.imported == 1) "book" else "books"
                // Duplicates are reported, never buried, but they read as
                // part of a successful run rather than as failures — the
                // import did the right thing by skipping them.
                val dupeNote = when (state.duplicates) {
                    0 -> ""
                    1 -> " · 1 already in your library"
                    else -> " · ${state.duplicates} already in your library"
                }
                val message = when {
                    state.imported == 0 && state.failed == 0 && state.duplicates > 0 ->
                        "Nothing new — ${state.duplicates} already in your library"
                    state.imported == 0 && state.failed == 0 ->
                        "Nothing new — everything in the folder is already here"
                    state.failed == 0 -> "Imported ${state.imported} $books$dupeNote"
                    state.imported == 0 -> state.firstError
                        ?: "None of the ${state.failed} files could be imported"
                    else -> "Imported ${state.imported} $books$dupeNote · " +
                            "${state.failed} failed (${state.firstError})"
                }
                snackbarHostState.showSnackbar(
                    message = message,
                    duration = if (state.failed == 0) SnackbarDuration.Short
                    else SnackbarDuration.Long
                )
                viewModel.clearImportState()
            }
            else -> {}
        }
    }

    if (showUrlDialog) {
        SaveWebPageDialog(
            onDismiss = { showUrlDialog = false },
            onConfirm = { url ->
                showUrlDialog = false
                onImportUrlClick(url)
            }
        )
    }

    // A folder of page images becomes one comic.
    val comicFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) viewModel.importComicFolder(uri) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            // Two ways to add a book now, so the FAB opens a menu instead
            // of firing the file picker directly. Box is the anchor —
            // DropdownMenu positions itself against its parent.
            Box {
                FloatingActionButton(onClick = { addMenuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Add to library"
                    )
                }
                DropdownMenu(
                    expanded = addMenuExpanded,
                    onDismissRequest = { addMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Import books or comics") },
                        leadingIcon = {
                            Icon(Icons.Default.FileOpen, contentDescription = null)
                        },
                        onClick = {
                            addMenuExpanded = false
                            epubPickerLauncher.launch(DocumentFormat.PICKER_MIME_TYPES)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Import comic folder") },
                        leadingIcon = {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                        },
                        onClick = {
                            addMenuExpanded = false
                            comicFolderPicker.launch(null)
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (libraryFolderUri == null) "Choose library folder"
                                else "Scan library folder"
                            )
                        },
                        leadingIcon = {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                        },
                        onClick = {
                            addMenuExpanded = false
                            if (libraryFolderUri == null) {
                                libraryFolderPicker.launch(null)
                            } else {
                                viewModel.scanLibraryFolder()
                            }
                        }
                    )
                    // Only when there is something to bring back. A book you
                    // are looking at is the wrong place to learn that undoing
                    // a deletion lives on the Settings screen.
                    if (removedCount > 0) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (removedCount == 1) "Re-import 1 removed book"
                                    else "Re-import $removedCount removed books"
                                )
                            },
                            leadingIcon = {
                                Icon(Icons.Default.Restore, contentDescription = null)
                            },
                            onClick = {
                                addMenuExpanded = false
                                viewModel.rescanIncludingRemoved()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Search Anna's Archive") },
                        leadingIcon = {
                            Icon(Icons.Default.TravelExplore, contentDescription = null)
                        },
                        onClick = {
                            addMenuExpanded = false
                            onAnnasArchiveClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Browse book catalogs") },
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Filled.LibraryBooks, contentDescription = null)
                        },
                        onClick = {
                            addMenuExpanded = false
                            onCatalogsClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Save a web page") },
                        leadingIcon = {
                            Icon(Icons.Default.Link, contentDescription = null)
                        },
                        onClick = {
                            addMenuExpanded = false
                            showUrlDialog = true
                        }
                    )
                }
            }
        }
    ) { paddingValues ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { viewModel.refresh() },
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // ── Outer column: NO horizontal padding, so OfflineBanner can
            //    span full-width edge-to-edge. Holds two children: the
            //    banner, and the inner padded content column. ──
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                // ★ Offline banner — slides in/out with network state,
                //   always sits at the very top of the Library content.
                OfflineBanner(monitor = networkMonitor)

                // ── Inner column: the original padded content block,
                //    unchanged from before. Using .weight(1f) so the
                //    LazyColumn inside can still fill remaining vertical
                //    space when the banner is visible OR hidden. ──
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp)
                ) {
                    Spacer(modifier = Modifier.height(16.dp))

                    if (selecting) {
                        com.abhinavxt.novelforge.ui.components.LibrarySelectionBar(
                            count = selection.size,
                            onClear = { viewModel.clearSelection() },
                            onSelectAll = { viewModel.selectAll() },
                            onInvert = { viewModel.invertSelection() },
                            onCategories = { bulkCategories = true },
                            onStatus = { bulkStatus = true },
                            onMarkRead = { bulkConfirm = BulkConfirm.MARK_READ },
                            onMarkUnread = { bulkConfirm = BulkConfirm.MARK_UNREAD },
                            onDownload = { viewModel.downloadSelectedUnread() },
                            onRemove = { bulkConfirm = BulkConfirm.REMOVE },
                            onOptions = if (selection.size == 1) {
                                { optionsNovel = novels.firstOrNull { it.id == selection.first() } }
                            } else null,
                            onShareAsList = {
                                exportScope.launch { shareReadingList(context, viewModel.readingListForSelection()) }
                            }
                        )
                    } else Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "My Library",
                            style = MaterialTheme.typography.headlineMedium
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Full-text search over downloaded chapter
                            // content — distinct from the title filter
                            // field below.
                            IconButton(onClick = onTextSearchClick) {
                                Icon(
                                    imageVector = Icons.Default.ManageSearch,
                                    contentDescription = "Search in books"
                                )
                            }
                            IconButton(onClick = onComicHistoryClick) {
                                Icon(
                                    imageVector = Icons.Default.History,
                                    contentDescription = "Comic history"
                                )
                            }
                            IconButton(onClick = onHighlightsClick) {
                                Icon(
                                    imageVector = Icons.Default.FormatQuote,
                                    contentDescription = "All highlights"
                                )
                            }
                            IconButton(onClick = onVocabularyClick) {
                                Icon(
                                    imageVector = Icons.Default.Translate,
                                    contentDescription = "Vocabulary"
                                )
                            }
                            Box {
                                IconButton(onClick = { libraryMenu = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "More")
                                }
                                DropdownMenu(expanded = libraryMenu, onDismissRequest = { libraryMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text(if (revealed) "Hide again" else "Show hidden") },
                                        leadingIcon = {
                                            Icon(
                                                if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                contentDescription = null
                                            )
                                        },
                                        onClick = {
                                            libraryMenu = false
                                            if (revealed) HiddenLibrary.conceal() else revealHidden()
                                        }
                                    )
                                    selectedCategoryId?.let { categoryId ->
                                        DropdownMenuItem(
                                            text = { Text("Share category as list") },
                                            onClick = {
                                                libraryMenu = false
                                                exportScope.launch { shareReadingList(context, viewModel.readingListForCategory(categoryId)) }
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Import reading list") },
                                        onClick = { libraryMenu = false; onImportReadingListClick() }
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    themePreferences.setLibraryViewMode(
                                        when (viewMode) {
                                            LibraryViewMode.LIST -> LibraryViewMode.GRID
                                            LibraryViewMode.GRID -> LibraryViewMode.SHELF
                                            LibraryViewMode.SHELF -> LibraryViewMode.LIST
                                        }
                                    )
                                }
                            ) {
                                Icon(
                                    // Show the mode you'd SWITCH TO, not the current one
                                    imageVector = when (viewMode) {
                                        LibraryViewMode.LIST -> Icons.Default.GridView
                                        LibraryViewMode.GRID -> Icons.AutoMirrored.Filled.LibraryBooks
                                        LibraryViewMode.SHELF -> Icons.AutoMirrored.Filled.ViewList
                                    },
                                    contentDescription = when (viewMode) {
                                        LibraryViewMode.LIST -> "Switch to grid view"
                                        LibraryViewMode.GRID -> "Switch to shelf view"
                                        LibraryViewMode.SHELF -> "Switch to list view"
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // ── In-library search ────────────────────────
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { viewModel.onSearchQueryChange(it) },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Search your library...") },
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
                                        contentDescription = "Clear search"
                                    )
                                }
                            }
                        },
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // ── Category chips (Phase 6) ─────────────────
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (groupBy != LibraryGroupBy.CATEGORIES) {
                            FilterChip(
                                selected = selectedGroupKey == null,
                                onClick = { viewModel.setGroupFilter(null) },
                                label = { Text("All") }
                            )
                            groups.forEach { group ->
                                FilterChip(
                                    selected = selectedGroupKey == group.key,
                                    onClick = {
                                        viewModel.setGroupFilter(
                                            if (selectedGroupKey == group.key) null else group.key
                                        )
                                    },
                                    label = { Text("${group.label} (${group.novelIds.size})") }
                                )
                            }
                        } else if (categories.isNotEmpty()) {
                            FilterChip(
                                selected = selectedCategoryId == null,
                                onClick = { viewModel.setCategoryFilter(null) },
                                label = { Text("All") }
                            )
                            categories.forEach { category ->
                                FilterChip(
                                    selected = selectedCategoryId == category.id,
                                    onClick = {
                                        // Tap the selected chip again to
                                        // deselect back to All
                                        viewModel.setCategoryFilter(
                                            if (selectedCategoryId == category.id) null
                                            else category.id
                                        )
                                    },
                                    label = { Text(category.name) }
                                )
                            }
                        }
                        if (groupBy == LibraryGroupBy.CATEGORIES) AssistChip(
                            onClick = { showManageCategories = true },
                            label = { Text(if (categories.isEmpty()) "Add categories" else "Edit") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(FilterChipDefaults.IconSize)
                                )
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Type chips: books / comics
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LibraryTypeFilter.entries.forEach { type ->
                            FilterChip(
                                selected = typeFilter == type,
                                onClick = { viewModel.setTypeFilter(type) },
                                label = { Text(type.displayName) }
                            )
                        }
                        if (tagCounts.isNotEmpty() || tagFilter != null) {
                            FilterChip(
                                selected = tagFilter != null,
                                onClick = { showTagDialog = true },
                                label = {
                                    Text(tagCounts.firstOrNull { it.key == tagFilter }?.name?.let { "Tag: $it" } ?: if (tagFilter != null) "Tag" else "Tags")
                                }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Filter Chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LibraryFilter.entries.forEach { filter ->
                            val icon = when (filter) {
                                LibraryFilter.ALL -> Icons.Default.Book
                                LibraryFilter.DOWNLOADED -> Icons.Default.Download
                                else -> Icons.Default.MenuBook
                            }
                            FilterChip(
                                selected = currentFilter == filter,
                                onClick = { viewModel.setFilter(filter) },
                                label = { Text(filter.displayName) },
                                leadingIcon = if (currentFilter == filter) {
                                    {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = null,
                                            modifier = Modifier.size(FilterChipDefaults.IconSize)
                                        )
                                    }
                                } else null
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Sort row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Sort:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LibrarySort.values().forEach { sort ->
                            FilterChip(
                                selected = currentSort == sort,
                                onClick = { viewModel.setSort(sort) },
                                label = {
                                    Text(
                                        sort.displayName,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                modifier = Modifier.height(28.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Group by:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LibraryGroupBy.entries.forEach { mode ->
                            FilterChip(
                                selected = groupBy == mode,
                                onClick = { viewModel.setGroupBy(mode) },
                                label = {
                                    Text(mode.label, style = MaterialTheme.typography.labelSmall)
                                },
                                modifier = Modifier.height(28.dp)
                            )
                        }
                    }

                    // Cover size and style: only meaningful for the grid, so hidden in list mode
                    if (viewMode == LibraryViewMode.GRID) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Style:",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            LibraryGridStyle.entries.forEach { style ->
                                FilterChip(
                                    selected = gridStyle == style,
                                    onClick = { themePreferences.setLibraryGridStyle(style) },
                                    label = {
                                        Text(style.label, style = MaterialTheme.typography.labelSmall)
                                    },
                                    modifier = Modifier.height(28.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Covers:",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            LibraryCoverSize.entries.forEach { size ->
                                FilterChip(
                                    selected = coverSize == size,
                                    onClick = { themePreferences.setLibraryCoverSize(size) },
                                    label = {
                                        Text(
                                            size.label,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    modifier = Modifier.height(28.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Badges:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FilterChip(
                            selected = showUnread,
                            onClick = { themePreferences.setLibraryShowUnread(!showUnread) },
                            label = { Text("Show unread count", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.height(28.dp)
                        )
                        FilterChip(
                            selected = showDownloaded,
                            onClick = { themePreferences.setLibraryShowDownloaded(!showDownloaded) },
                            label = { Text("Show downloaded count", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.height(28.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    if (novels.isEmpty()) {
                        // Empty state — varies by search/filter
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            if (searchQuery.isNotBlank()) {
                                EmptyFilterState(
                                    icon = Icons.Default.Search,
                                    title = "No matches",
                                    subtitle = "Nothing in your library matches \"${searchQuery.trim()}\""
                                )
                            } else when (currentFilter) {
                                LibraryFilter.ALL -> {
                                    EmptyLibraryState(
                                        onImportClick = {
                                            epubPickerLauncher.launch(
                                                DocumentFormat.PICKER_MIME_TYPES
                                            )
                                        }
                                    )
                                }
                                LibraryFilter.DOWNLOADED -> {
                                    EmptyFilterState(
                                        icon = Icons.Default.Download,
                                        title = "No downloaded novels",
                                        subtitle = "Download chapters from a novel to read offline"
                                    )
                                }
                                LibraryFilter.READING -> {
                                    EmptyFilterState(
                                        icon = Icons.Default.MenuBook,
                                        title = "No novels in progress",
                                        subtitle = "Start reading a novel to see it here"
                                    )
                                }
                                LibraryFilter.LIKED -> {
                                    EmptyFilterState(
                                        icon = Icons.Default.MenuBook,
                                        title = "Nothing liked yet",
                                        subtitle = "Tap the heart on a book's page to see it here"
                                    )
                                }
                                else -> {
                                    EmptyFilterState(
                                        icon = Icons.Default.MenuBook,
                                        title = "Nothing marked ${currentFilter.displayName.lowercase()}",
                                        subtitle = "Long-press a novel, then choose Set status"
                                    )
                                }
                            }
                        }
                    } else if (viewMode == LibraryViewMode.SHELF) {
                        com.abhinavxt.novelforge.ui.components.LibraryShelf(
                            novels = novels,
                            selectedIds = selection,
                            onClick = { novel ->
                                if (selecting) viewModel.toggleSelected(novel.id) else {
                                    viewModel.clearUpdateBadge(novel.id)
                                    onNovelClick(novel.id)
                                }
                            },
                            onLongPress = { viewModel.toggleSelected(it.id) },
                            modifier = Modifier.weight(1f)
                        )
                    } else if (viewMode == LibraryViewMode.GRID) {
                        // ── Grid view ────────────────────────────
                        // Covers-first browsing. No inline delete button;
                        // long-press a cover to remove (confirm dialog in
                        // LibraryGridItem).
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = coverSize.minCellWidthDp.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            contentPadding = PaddingValues(vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            gridItems(
                                items = novels,
                                key = { it.id }
                            ) { novel ->
                                LibraryGridItem(
                                    novel = novel,
                                    progress = bookProgress[novel.id],
                                    compactTitle = coverSize == LibraryCoverSize.SMALL,
                                    gridStyle = gridStyle,
                                    hasUpdate = novel.id in novelsWithUpdates,
                                    isArchived = novel.id in archivedIds,
                                    unreadCount = if (showUnread) unreadFor(bookCounts[novel.id], readingStatuses[novel.id]) else 0,
                                    downloadedCount = if (showDownloaded) bookCounts[novel.id]?.downloaded ?: 0 else 0,
                                    selected = novel.id in selection,
                                    onClick = {
                                        if (selecting) viewModel.toggleSelected(novel.id) else {
                                            viewModel.clearUpdateBadge(novel.id)
                                            onNovelClick(novel.id)
                                        }
                                    },
                                    onLongPress = { viewModel.toggleSelected(novel.id) }
                                )
                            }

                            // Bottom spacing for FAB — spans the full row
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Spacer(modifier = Modifier.height(72.dp))
                            }
                        }
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(
                                items = novels,
                                key = { it.id }
                            ) { novel ->
                                LibraryNovelItem(
                                    novel = novel,
                                    progress = bookProgress[novel.id],
                                    hasUpdate = novel.id in novelsWithUpdates,
                                    isArchived = novel.id in archivedIds,
                                    unreadCount = if (showUnread) unreadFor(bookCounts[novel.id], readingStatuses[novel.id]) else 0,
                                    downloadedCount = if (showDownloaded) bookCounts[novel.id]?.downloaded ?: 0 else 0,
                                    selected = novel.id in selection,
                                    onClick = {
                                        if (selecting) viewModel.toggleSelected(novel.id) else {
                                            viewModel.clearUpdateBadge(novel.id)
                                            onNovelClick(novel.id)
                                        }
                                    },
                                    onLongPress = { viewModel.toggleSelected(novel.id) },
                                    onRemove = { removeNovel = novel }
                                )
                            }

                            // Bottom spacing for FAB
                            item {
                                Spacer(modifier = Modifier.height(72.dp))
                            }
                        }
                    }
                }
            }

            // Loading overlay when importing — sits on top of everything
            // in the PullToRefreshBox, including the banner.
            val busyState = importState
            if (busyState is ImportState.Importing ||
                busyState is ImportState.Scanning ||
                busyState is ImportState.ImportingBatch
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            // A batch has a known length, so it gets a
                            // determinate bar. A single import does not.
                            if (busyState is ImportState.ImportingBatch) {
                                CircularProgressIndicator(
                                    progress = {
                                        busyState.completed.toFloat() /
                                                busyState.total.coerceAtLeast(1)
                                    }
                                )
                            } else {
                                CircularProgressIndicator()
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = when (busyState) {
                                    is ImportState.Scanning ->
                                        "Scanning library folder..."
                                    is ImportState.ImportingBatch ->
                                        "Importing ${busyState.completed + 1} " +
                                                "of ${busyState.total}..."
                                    else -> "Importing..."
                                },
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyLibraryState(
    onImportClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Default.Book,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.outline
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Your library is empty",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.outline
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Browse novels online or import EPUB files",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.outline
        )
        Spacer(modifier = Modifier.height(24.dp))
        OutlinedButton(onClick = onImportClick) {
            Icon(
                imageVector = Icons.Default.FileOpen,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("Import a book")
        }
    }
}

@Composable
private fun EmptyFilterState(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.outline
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.outline
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.outline
        )
    }
}

// ── Grid cell: cover + title, update badge ──────────────────────
// Long-press opens the screen-level options dialog (edit categories /
// remove) — the dialog itself is hoisted so list and grid share it.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryGridItem(
    novel: Novel,
    progress: BookProgress?,
    compactTitle: Boolean = false,
    gridStyle: LibraryGridStyle = LibraryGridStyle.COMFORTABLE,
    hasUpdate: Boolean,
    isArchived: Boolean = false,
    unreadCount: Int = 0,
    downloadedCount: Int = 0,
    selected: Boolean = false,
    onClick: () -> Unit,
    onLongPress: () -> Unit
) {
    Column(
        modifier = Modifier
            .selectionHighlight(selected)
            .semantics(mergeDescendants = true) {
                contentDescription = buildList {
                    add(novel.title)
                    if (unreadCount > 0) add("$unreadCount unread")
                    if (downloadedCount > 0) add("$downloadedCount downloaded")
                    if (hasUpdate) add("new chapters")
                    if (isArchived) add("archived")
                    if (progress?.finished == true) add("finished")
                }.joinToString(", ")
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress
            ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // The cover fills the cell so the chosen size actually changes how
        // big it is; 5:7 matches the old 100 x 140 cover.
        BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val coverWidth = maxWidth
            NovelCover(
                coverUrl = novel.coverUrl,
                modifier = Modifier.novelCoverShared(novel.id),
                width = coverWidth,
                height = coverWidth * 1.4f
            )
            if (gridStyle == LibraryGridStyle.COMPACT) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        // Sit above the progress bar so both stay visible
                        .padding(bottom = if (progress != null && !progress.finished) 4.dp else 0.dp)
                        .background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                listOf(
                                    androidx.compose.ui.graphics.Color.Transparent,
                                    androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.8f)
                                )
                            )
                        )
                        .padding(start = 6.dp, end = 6.dp, top = 24.dp, bottom = 8.dp)
                ) {
                    Text(
                        text = novel.title,
                        style = MaterialTheme.typography.labelSmall,
                        color = androidx.compose.ui.graphics.Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (progress != null && !progress.finished) {
                CoverProgressBar(
                    fraction = progress.fraction,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
            if (progress?.finished == true) {
                FinishedBadge(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                )
            }
            if (novel.isComic || unreadCount > 0 || downloadedCount > 0) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (novel.isComic) ComicBadge()
                    CountPills(unreadCount, downloadedCount)
                }
            }
            if (hasUpdate) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .align(Alignment.TopEnd)
                        .background(
                            color = MaterialTheme.colorScheme.error,
                            shape = androidx.compose.foundation.shape.CircleShape
                        )
                )
            }
            if (isArchived) {
                // Lifted clear of the progress bar along the bottom edge
                ArchivedBadge(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 4.dp, end = 4.dp, bottom = if (progress != null) 8.dp else 4.dp)
                )
            }
        }
        if (gridStyle == LibraryGridStyle.COMFORTABLE) Spacer(modifier = Modifier.height(6.dp))
        if (gridStyle == LibraryGridStyle.COMFORTABLE) Text(
            text = novel.title,
            // Smaller covers get smaller type so two lines still fit the width
            style = if (compactTitle) MaterialTheme.typography.labelSmall
            else MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryNovelItem(
    novel: Novel,
    progress: BookProgress? = null,
    hasUpdate: Boolean = false,
    isArchived: Boolean = false,
    unreadCount: Int = 0,
    downloadedCount: Int = 0,
    selected: Boolean = false,
    onClick: () -> Unit,
    onLongPress: () -> Unit = {},
    onRemove: () -> Unit
) {
    // Handle both URL and local file path for cover
    val imageModel = remember(novel.coverUrl) {
        // Local copy: the model lives in :source-api, so no smart cast.
        val coverUrl = novel.coverUrl
        when {
            coverUrl == null -> null
            coverUrl.startsWith("/") -> File(coverUrl)  // Local file
            else -> coverUrl                            // URL
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .selectionHighlight(selected)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Cover image or placeholder with update badge
            Box(modifier = Modifier.novelCoverShared(novel.id)) {
                if (imageModel != null) {
                    AsyncImage(
                        model = imageModel,
                        contentDescription = "Cover of ${novel.title}",
                        modifier = Modifier.size(48.dp, 64.dp),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Surface(
                        modifier = Modifier.size(48.dp, 64.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Book,
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                if (unreadCount > 0 || downloadedCount > 0) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        CountPills(unreadCount, downloadedCount)
                    }
                }

                // Update badge
                if (hasUpdate) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .align(Alignment.TopEnd)
                            .background(
                                color = MaterialTheme.colorScheme.error,
                                shape = androidx.compose.foundation.shape.CircleShape
                            )
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Novel info
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = novel.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = novel.author,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                // Show source with "Local" badge for imported EPUBs
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (novel.source == "local") {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.extraSmall
                        ) {
                            Text(
                                text = "Local",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        if (isArchived) {
                            Spacer(modifier = Modifier.width(6.dp))
                            ArchivedBadge()
                        }
                    } else {
                        Text(
                            text = novel.source,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    if (novel.isComic) {
                        Spacer(modifier = Modifier.width(6.dp))
                        ComicBadge()
                    }
                }

                if (progress != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (progress.finished) {
                            FinishedBadge(size = 14.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Finished",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline
                            )
                        } else {
                            BookProgressBar(
                                fraction = progress.fraction,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(MaterialTheme.shapes.extraSmall)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${progress.currentChapter} / ${progress.totalChapters}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // Remove button
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Remove from library",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

/** Small Mihon-style pills for the unread and downloaded counts; a zero count draws nothing. */
@Composable
private fun CountPills(unread: Int, downloaded: Int) {
    if (unread > 0) {
        CountPill(unread, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary)
    }
    if (downloaded > 0) {
        CountPill(downloaded, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.onTertiary)
    }
}

@Composable
private fun CountPill(count: Int, container: androidx.compose.ui.graphics.Color, content: androidx.compose.ui.graphics.Color) {
    Surface(color = container, shape = MaterialTheme.shapes.extraSmall) {
        Text(
            text = if (count > 999) "999+" else count.toString(),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
            color = content,
            maxLines = 1
        )
    }
}

/**
 * Marks a book whose text is set aside. Not a warning: the book opens as
 * usual, a moment slower while its text comes back from the file.
 */
@Composable
private fun ArchivedBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.extraSmall
    ) {
        Text(
            text = "Archived",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            color = MaterialTheme.colorScheme.onTertiaryContainer
        )
    }
}

// ─────────────────────────────────────────────────────────────────
// Phase 6: category dialogs
// ─────────────────────────────────────────────────────────────────

/**
 * Long-press options for a novel: edit categories or remove.
 */
private enum class BulkConfirm { MARK_READ, MARK_UNREAD, REMOVE }

/** Tint plus a TalkBack "selected" state, so selection is not conveyed by colour alone. */
@Composable
private fun Modifier.selectionHighlight(selected: Boolean): Modifier =
    this
        .semantics { this.selected = selected }
        .then(
            if (selected) Modifier.background(
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.shapes.small
            ) else Modifier
        )

/** Tri-state category picker for the selection: a box left at "some" keeps each title's own links. */
@Composable
private fun BulkCategoryDialog(
    categories: List<CategoryEntity>,
    initial: Map<Long, com.abhinavxt.novelforge.ui.viewmodel.TriState>,
    onSave: (Map<Long, com.abhinavxt.novelforge.ui.viewmodel.TriState>) -> Unit,
    onManageCategories: () -> Unit,
    onDismiss: () -> Unit
) {
    var state by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set categories") },
        text = {
            Column {
                if (categories.isEmpty()) {
                    Text(
                        text = "No categories yet. Create one first.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                } else {
                    categories.forEach { category ->
                        val tri = state[category.id] ?: com.abhinavxt.novelforge.ui.viewmodel.TriState.NONE
                        val next = {
                            state = state + (category.id to com.abhinavxt.novelforge.ui.viewmodel.cycleTriState(tri))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { next() },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            androidx.compose.material3.TriStateCheckbox(
                                state = when (tri) {
                                    com.abhinavxt.novelforge.ui.viewmodel.TriState.ALL -> androidx.compose.ui.state.ToggleableState.On
                                    com.abhinavxt.novelforge.ui.viewmodel.TriState.SOME -> androidx.compose.ui.state.ToggleableState.Indeterminate
                                    else -> androidx.compose.ui.state.ToggleableState.Off
                                },
                                onClick = { next() }
                            )
                            Text(text = category.name, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                TextButton(onClick = onManageCategories) { Text("Manage categories…") }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(state) }, enabled = categories.isNotEmpty()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun NovelOptionsDialog(
    novel: Novel,
    isArchived: Boolean,
    onArchive: () -> Unit,
    onRestore: () -> Unit,
    onEditCategories: () -> Unit,
    onSetStatus: () -> Unit,
    // null for books no installed source can serve (imports, saved pages).
    onMigrate: (() -> Unit)?,
    onExportAnnotations: () -> Unit,
    onExportEpub: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = novel.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column {
                TextButton(
                    onClick = onEditCategories,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Edit categories") }
                TextButton(
                    onClick = onSetStatus,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Set status") }
                if (onMigrate != null) {
                    TextButton(
                        onClick = onMigrate,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Move to another source") }
                }
                // Comics have no text to highlight, export or archive.
                if (!novel.isComic) {
                    TextButton(
                        onClick = onExportAnnotations,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Export highlights & notes") }
                    TextButton(
                        onClick = onExportEpub,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Export as EPUB") }
                }
                // Only imported books: an online book frees space by
                // deleting its downloads, which it can fetch again.
                if (novel.source == "local" && !novel.isComic) {
                    if (isArchived) {
                        TextButton(
                            onClick = onRestore,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Restore from file") }
                    } else {
                        TextButton(
                            onClick = onArchive,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Archive (free up space)") }
                    }
                }
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Remove from library",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** Picks the novel's reading status; "None" clears it. */
@Composable
private fun ReadingStatusDialog(
    current: ReadingStatus?,
    onPick: (ReadingStatus?) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Status") },
        text = {
            Column {
                (listOf<ReadingStatus?>(null) + ReadingStatus.entries).forEach { status ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(status) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = status == current, onClick = { onPick(status) })
                        Text(status?.displayName ?: "None")
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * Checkbox picker assigning a novel to categories. Selection is local
 * until Save so cancel discards cleanly.
 */
@Composable
private fun CategoryAssignDialog(
    novel: Novel,
    categories: List<CategoryEntity>,
    initialSelected: Set<Long>,
    onSave: (Set<Long>) -> Unit,
    onManageCategories: () -> Unit,
    onDismiss: () -> Unit
) {
    var selected by remember(novel.id) { mutableStateOf(initialSelected) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set categories") },
        text = {
            Column {
                if (categories.isEmpty()) {
                    Text(
                        text = "No categories yet. Create one first.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                } else {
                    categories.forEach { category ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selected = if (category.id in selected) {
                                        selected - category.id
                                    } else {
                                        selected + category.id
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = category.id in selected,
                                onCheckedChange = { checked ->
                                    selected = if (checked) selected + category.id
                                    else selected - category.id
                                }
                            )
                            Text(
                                text = category.name,
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }
                }
                TextButton(onClick = onManageCategories) {
                    Text("Manage categories…")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(selected) },
                enabled = categories.isNotEmpty()
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/**
 * Create and delete categories. Deleting a category removes its
 * assignments but never touches the novels themselves.
 */
@Composable
private fun ManageCategoriesDialog(
    categories: List<CategoryEntity>,
    onCreate: (String) -> Unit,
    onDelete: (Long) -> Unit,
    onUpdate: (Long) -> Unit,
    onSetHidden: (Long, Boolean) -> Unit,
    revealed: Boolean,
    onDismiss: () -> Unit
) {
    var newName by remember { mutableStateOf("") }
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Categories") },
        text = {
            Column {
                categories.forEach { category ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = category.name,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        IconButton(onClick = { onUpdate(category.id) }) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Update this category"
                            )
                        }
                        IconButton(onClick = { onSetHidden(category.id, !category.hidden) }) {
                            Icon(
                                imageVector = if (category.hidden) Icons.Default.VisibilityOff
                                else Icons.Default.Visibility,
                                contentDescription = if (category.hidden) "Unhide ${category.name}"
                                else "Hide this category: ${category.name}"
                            )
                        }
                        IconButton(onClick = { onDelete(category.id) }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Delete ${category.name}",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
                if (showNoCategoriesText(categories)) {
                    Text(
                        text = "No categories yet",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                    // Shown whenever concealed, whether or not hidden categories exist.
                    if (!revealed) {
                        Text(
                            text = "Hidden categories are listed here while the hidden library is shown.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
                if (categories.any { it.hidden } && !AppLock.hasScreenLock(context)) {
                    Text(
                        text = "Hidden, not locked: set a screen lock to lock it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("New category") },
                        singleLine = true
                    )
                    TextButton(
                        onClick = {
                            onCreate(newName)
                            newName = ""
                        },
                        enabled = newName.isNotBlank()
                    ) { Text("Add") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}

/**
 * URL entry for "save a web page". Pre-fills from the clipboard when it
 * holds something that looks like a link — the overwhelmingly common
 * case is that the user just copied the address from a browser, and
 * typing a URL on a phone keyboard is miserable.
 *
 * Validation here is deliberately loose: it only guards against an empty
 * or obviously non-URL entry. NovelUrlResolver.normalize and the fetcher
 * do the real work, and they report failures with much better messages
 * than a dialog can.
 */
@Composable
private fun SaveWebPageDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var url by remember {
        val pasted = clipboard.getText()?.text?.trim().orEmpty()
        mutableStateOf(if (looksLikeUrl(pasted)) pasted else "")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save a web page") },
        text = {
            Column {
                Text(
                    text = "Paste a link and NovelForge will pull out the " +
                            "readable text and add it to your library.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Page address") },
                    placeholder = { Text("https://…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(url.trim()) },
                enabled = looksLikeUrl(url.trim())
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** Cheap sanity check: has a dot, no spaces, not empty. */
private fun looksLikeUrl(text: String): Boolean =
    text.isNotBlank() && !text.contains(' ') && text.contains('.')
/** Marks a comic among books, in the grid and the list. */
@Composable
private fun ComicBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.extraSmall
    ) {
        Text(
            text = "Comic",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            color = MaterialTheme.colorScheme.onTertiaryContainer
        )
    }
}

/** Writes [list] to a JSON file in the cache and opens the share sheet with the file and a plain-text body. */
private fun shareReadingList(context: android.content.Context, list: com.abhinavxt.novelforge.data.ReadingList) {
    if (list.items.isEmpty()) {
        Toast.makeText(context, "Nothing to share.", Toast.LENGTH_SHORT).show()
        return
    }
    runCatching {
        val dir = File(context.cacheDir, "reading_lists").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val safe = list.name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().take(60).ifEmpty { "reading list" }.replace(' ', '_')
        val file = File(dir, "$safe.json").apply { writeText(com.abhinavxt.novelforge.data.ReadingLists.toJson(list)) }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, list.name)
            putExtra(Intent.EXTRA_TEXT, com.abhinavxt.novelforge.data.ReadingLists.toText(list))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share reading list").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { Toast.makeText(context, "Could not share the list.", Toast.LENGTH_SHORT).show() }
}
