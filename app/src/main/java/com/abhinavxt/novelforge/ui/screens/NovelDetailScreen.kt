package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.ui.components.SkeletonNovelDetail
import androidx.compose.material.icons.filled.Translate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.data.DownloadManager
import com.abhinavxt.novelforge.data.DownloadStatus
import com.abhinavxt.novelforge.ui.components.ModelDownloadDialog
import com.abhinavxt.novelforge.ui.components.OfflineBanner
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.ui.viewmodel.NovelDetailUiState
import com.abhinavxt.novelforge.ui.viewmodel.NovelDetailViewModel
import com.abhinavxt.novelforge.ui.theme.LocalEinkMode
import com.abhinavxt.novelforge.util.CoverAccent
import com.abhinavxt.novelforge.util.CoverPalette
import com.abhinavxt.novelforge.util.NetworkMonitor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovelDetailScreen(
    novelId: String,
    novelUrl: String,
    repository: NovelRepository,
    downloadManager: DownloadManager,
    ttsManager: com.abhinavxt.novelforge.data.TTSManager,
    readingStatsTracker: com.abhinavxt.novelforge.data.ReadingStatsTracker? = null,
    networkMonitor: NetworkMonitor,
    onBackClick: () -> Unit,
    onChapterClick: (chapterId: String, chapterUrl: String) -> Unit,
    onCodexClick: () -> Unit = {},
    onMakeAudiobook: () -> Unit = {},
    onMakeAudiobookRange: (from: Int, to: Int) -> Unit = { _, _ -> },
    onOpenAudiobook: (() -> Unit)? = null,
    onOpenWebView: (url: String, title: String) -> Unit = { _, _ -> },
    onOpenNovel: (novelId: String, novelUrl: String) -> Unit = { _, _ -> },
    onOpenTag: (tag: String, contentType: String) -> Unit = { _, _ -> },
    onFindElsewhere: () -> Unit = {},
    onOpenChapterAt: (chapterId: String, chapterUrl: String, page: Int) -> Unit = { id, url, _ -> onChapterClick(id, url) },
    viewModel: NovelDetailViewModel = viewModel(
        factory = NovelDetailViewModel.provideFactory(
            novelId, novelUrl, repository, ttsManager,
            androidx.compose.ui.platform.LocalContext.current.applicationContext,
            readingStatsTracker
        )
    )
) {
    val uiState by viewModel.uiState.collectAsState()
    val isArchived by viewModel.isArchived.collectAsState()
    val reimporting by viewModel.reimporting.collectAsState()
    val screenContext = androidx.compose.ui.platform.LocalContext.current
    // Re-import of a comic whose pages are missing: pick the original file.
    val reimportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.reimportComic(uri) }
    // Comics imported from a folder are rebuilt from the same folder.
    val reimportFolderLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) viewModel.reimportComic(uri, isFolder = true) }
    var showReimportChoice by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val reimportScope = androidx.compose.runtime.rememberCoroutineScope()
    if (showReimportChoice) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showReimportChoice = false },
            title = { androidx.compose.material3.Text("Re-import comic") },
            text = { androidx.compose.material3.Text("Was this comic imported from a file or from a folder?") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    showReimportChoice = false
                    reimportLauncher.launch(arrayOf("*/*"))
                }) { androidx.compose.material3.Text("File") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = {
                    showReimportChoice = false
                    reimportFolderLauncher.launch(null)
                }) { androidx.compose.material3.Text("Folder") }
            }
        )
    }
    var reimportError by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    reimportError?.let { msg ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { reimportError = null },
            title = { androidx.compose.material3.Text("Could not re-import") },
            text = { androidx.compose.material3.Text(msg) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { reimportError = null }) {
                    androidx.compose.material3.Text("OK")
                }
            }
        )
    }
    LaunchedEffect(viewModel) {
        viewModel.reimportErrors.collect { reimportError = it }
    }
    LaunchedEffect(viewModel) {
        viewModel.reimportMessages.collect {
            android.widget.Toast.makeText(screenContext, it, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    // Custom cover (Change / Reset in the menu, or Set as cover in the manga reader). Observed live because
    // the view model's novel comes from the source, which knows nothing of the user's own cover.
    val customCover by remember(novelId) { repository.observeCustomCover(novelId) }.collectAsState(initial = null)
    val hasCustomCover = !customCover.isNullOrBlank()
    val coverScope = rememberCoroutineScope()
    val coverLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) coverScope.launch {
            fun toast(msg: String) = android.widget.Toast.makeText(screenContext, msg, android.widget.Toast.LENGTH_SHORT).show()
            val ext = CoverImage.extensionFor(screenContext.contentResolver.getType(uri))
            if (ext == null) {
                toast("Pick a JPEG, PNG, WebP or GIF image")
                return@launch
            }
            try {
                val path = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val size = screenContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                    if (CoverImage.tooLarge(size)) return@withContext "too_large"
                    screenContext.contentResolver.openInputStream(uri)?.use {
                        repository.setCustomCover(novelId, it, ext, com.abhinavxt.novelforge.data.CustomCovers.dir(screenContext))
                    }
                }
                when (path) {
                    "too_large" -> toast("That image is too large (max 15 MB)")
                    null -> toast("Could not set that cover")
                    else -> Unit
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Could not set that cover")
            }
        }
    }

    // Adding from a source when a similar title is already in the library: ask first.
    val libraryNovels by remember { repository.getLibraryNovels() }.collectAsState(initial = emptyList())
    // A merged book has no single source to move from.
    // Null until the first answer, so merge items don't flash for a book that is already merged.
    val mergedIds by repository.observeMergedEntryIds().collectAsState(initial = null)
    var duplicatesToConfirm by remember { mutableStateOf<List<com.abhinavxt.novelforge.data.model.Novel>?>(null) }
    var moveOnto by remember { mutableStateOf<Pair<com.abhinavxt.novelforge.data.model.Novel, com.abhinavxt.novelforge.data.model.Novel>?>(null) }
    duplicatesToConfirm?.let { dups ->
        val candidate = (uiState as? NovelDetailUiState.Success)?.novel
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { duplicatesToConfirm = null },
            title = { Text("Already in your library") },
            text = {
                Column {
                    dups.forEach { d ->
                        var chapter by remember(d.id) { mutableStateOf<Int?>(null) }
                        LaunchedEffect(d.id) { chapter = repository.getReadingProgress(d.id)?.currentChapterNumber }
                        Text(
                            listOfNotNull(d.title, d.source.ifBlank { null }, chapter?.let { "Chapter $it" }).joinToString(" · "),
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }
                }
            },
            confirmButton = {
                androidx.compose.foundation.layout.FlowRow {
                    androidx.compose.material3.TextButton(onClick = {
                        duplicatesToConfirm = null
                        viewModel.toggleLibrary()
                    }) { Text("Add anyway") }
                    val first = dups.first()
                    androidx.compose.material3.TextButton(onClick = {
                        duplicatesToConfirm = null
                        onOpenNovel(first.id, com.abhinavxt.novelforge.data.source.SourceManager.constructNovelUrl(first.id))
                    }) { Text("Open it") }
                    // Moving needs a source to move from: a local import cannot be moved.
                    val movable = dups.firstOrNull { !it.id.startsWith("local_") && mergedIds?.contains(it.id) == false }
                    if (movable != null && candidate != null) {
                        androidx.compose.material3.TextButton(onClick = {
                            duplicatesToConfirm = null
                            moveOnto = movable to candidate
                        }) { Text("Move it here") }
                    }
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { duplicatesToConfirm = null }) { Text("Cancel") }
            }
        )
    }
    moveOnto?.let { (existing, target) ->
        MigrateSourceDialog(
            novel = existing,
            repository = repository,
            initialTarget = target,
            onDismiss = { moveOnto = null }
        )
    }

    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as? com.abhinavxt.novelforge.NovelReaderApplication
    var showTranslation by remember { mutableStateOf(false) }
    if (showTranslation && app != null) {
        val config by app.translationSettings.config.collectAsState()
        com.abhinavxt.novelforge.ui.components.TranslationSheet(
            novelId = novelId,
            manager = app.translations,
            config = config,
            onChanged = { viewModel.refreshChapterTitles() },
            onDismiss = { showTranslation = false }
        )
    }
    // "The story so far", for a library book once an AI engine is set up.
    var showStory by remember { mutableStateOf(false) }
    val translateOn by remember(novelId) { app?.translations?.observeTranslateOn(novelId) ?: kotlinx.coroutines.flow.flowOf(false) }.collectAsState(false)
    val aiConfig by (app?.translationSettings?.config ?: remember { kotlinx.coroutines.flow.MutableStateFlow(com.abhinavxt.novelforge.data.translation.TranslationConfig()) }).collectAsState()
    // Raw book: the chip offers translation; with no engine ready it opens the setup instead.
    var showSetup by remember { mutableStateOf(false) }
    if (showSetup && app != null) {
        @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
        androidx.compose.material3.ModalBottomSheet(onDismissRequest = { showSetup = false }) {
            androidx.compose.foundation.layout.Column(
                androidx.compose.ui.Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)
            ) {
                com.abhinavxt.novelforge.ui.components.TranslationSettingsSection(app.translationSettings)
            }
        }
    }
    val storyAvailable = app != null && com.abhinavxt.novelforge.data.ai.ReaderAssistant.isAvailable(aiConfig)
    if (showStory && storyAvailable && app != null) {
        com.abhinavxt.novelforge.ui.components.RecapSheet(
            recap = null,
            title = (uiState as? NovelDetailUiState.Success)?.novel?.title.orEmpty(),
            novelId = novelId,
            assistant = app.readerAssistant,
            position = { repository.getReadingProgress(novelId)?.let { it.currentChapterNumber to it.paragraphIndex } },
            onDismiss = { showStory = false }
        )
    }
    var showAsk by remember { mutableStateOf(false) }
    if (showAsk && storyAvailable && app != null) {
        com.abhinavxt.novelforge.ui.components.AskBookSheet(
            title = (uiState as? NovelDetailUiState.Success)?.novel?.title.orEmpty(),
            novelId = novelId,
            assistant = app.readerAssistant,
            position = { repository.getAskLimit(novelId) },
            onDismiss = { showAsk = false }
        )
    }
    val estimatedTimeToFinish by viewModel.estimatedTimeToFinish.collectAsState()
    val downloadState by remember(novelId) { downloadManager.novelDownloadState(novelId) }
        .collectAsState(initial = null)
    val activeDownloads by downloadManager.activeDownloads.collectAsState()

    // A spinner for the chapter being fetched right now
    val allDownloadingChapters = remember(activeDownloads) {
        activeDownloads
            .filter { it.value.status == DownloadStatus.DOWNLOADING }
            .keys
    }
    val bookmarks by viewModel.bookmarks.collectAsState()
    val bookmarkCount by viewModel.bookmarkCount.collectAsState()
    val highlights by viewModel.highlights.collectAsState()
    val highlightCount by viewModel.highlightCount.collectAsState()
    val newChapterCount by viewModel.newChapterCount.collectAsState()
    val exportActivity by viewModel.exportActivity.collectAsState()
    val exportingChapters by viewModel.exportingChapters.collectAsState()
    val audioExportedChapters by viewModel.audioExportedChapters.collectAsState()
    val availableVoices by ttsManager.availableVoices.collectAsState()
    val currentVoice by ttsManager.currentVoice.collectAsState()
    val currentReadingChapterId by viewModel.currentReadingChapterId.collectAsState()
    val hasProgress by viewModel.hasProgress.collectAsState()
    val currentChapterNumber by viewModel.currentChapterNumber.collectAsState()
    val chaptersDescending by viewModel.chaptersDescending.collectAsState()
    val chapterSortMode by viewModel.chapterSortMode.collectAsState()
    val groupPrefs by viewModel.groupPrefs.collectAsState()
    val chapterTitleMode by viewModel.chapterTitleMode.collectAsState()
    val groupByVolume by viewModel.groupByVolume.collectAsState()
    val currentPageIndex by viewModel.currentPageIndex.collectAsState()
    // Progress changes in the reader; pick it up when returning to this page.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var openedSite by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.loadReadingProgress()
                // Back from Open site after a browser check: retry the failed load once.
                if (openedSite) {
                    openedSite = false
                    com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.forgetFailures()
                    viewModel.retryLoad()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    // After a raw book is added with translation on: say so, with a way to change it.
    val translateHint by viewModel.translateHint.collectAsState()
    LaunchedEffect(translateHint) {
        val hint = translateHint ?: return@LaunchedEffect
        viewModel.consumeTranslateHint()
        // Own scope: consuming changes the effect's key, which would cancel a snackbar shown from here.
        scope.launch {
            val result = snackbarHostState.showSnackbar(hint, actionLabel = "Change")
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) showTranslation = true
        }
    }

    // ── Merged sources (several sources behind one book) ──
    val sourcesVm: com.abhinavxt.novelforge.ui.viewmodel.MergeSourcesViewModel = viewModel(
        key = "merge-sources-$novelId",
        factory = com.abhinavxt.novelforge.ui.viewmodel.MergeSourcesViewModel.Factory(repository, novelId)
    )
    val isMerged = mergedIds?.contains(novelId) == true
    val mergeMembers by sourcesVm.members.collectAsState()
    val chapterSources by sourcesVm.chapterSources.collectAsState()
    var showMergeSearch by remember { mutableStateOf(false) }
    var showSources by remember { mutableStateOf(false) }
    val mergeMessage by sourcesVm.message.collectAsState()
    LaunchedEffect(mergeMessage, showSources) {
        // While the Sources sheet is open it shows the message itself (a snackbar would sit behind it).
        if (!showSources) mergeMessage?.let {
            snackbarHostState.showSnackbar(it)
            sourcesVm.consumeMessage()
        }
    }
    // The chapter rows follow every merge change (merge, order, pin, split, remove, refresh).
    var mergeSeen by remember { mutableStateOf(false) }
    LaunchedEffect(mergeMembers, chapterSources) {
        if (mergeSeen) viewModel.reloadSavedChapters() else mergeSeen = true
    }
    val mergedLabel = if (isMerged) mergeMembers.joinToString(" + ") { sourcesVm.label(it) } else null

    (uiState as? NovelDetailUiState.Success)?.takeIf { showMergeSearch }?.let { s ->
        MigrateSourceDialog(
            novel = s.novel,
            repository = repository,
            mergeMode = true,
            onDismiss = { showMergeSearch = false }
        )
    }
    if (showSources) {
        MergeSourcesSheet(
            vm = sourcesVm,
            onAddSource = { showSources = false; showMergeSearch = true },
            onDismiss = { showSources = false }
        )
    }
    ReadFromSheet(sourcesVm)
    var showModelDownloadDialog by remember { mutableStateOf(false) }

    // Export as CBZ (comics): eligible chapter count, range choice, then the folder picker.
    val cbzContext = androidx.compose.ui.platform.LocalContext.current
    var cbzEligible by remember { mutableStateOf(0) }
    var showCbzChoice by remember { mutableStateOf(false) }
    var showCbzRange by remember { mutableStateOf(false) }
    var cbzRange by remember { mutableStateOf(Int.MIN_VALUE to Int.MAX_VALUE) }
    val cbzFolderLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                cbzContext.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                viewModel.exportCbz(uri, cbzRange.first, cbzRange.second)
                scope.launch { snackbarHostState.showSnackbar("Exporting to CBZ. Progress is in the notification.") }
            } catch (e: SecurityException) {
                scope.launch { snackbarHostState.showSnackbar("Could not get access to that folder") }
            }
        }
    }
    val chapterSignature = (uiState as? NovelDetailUiState.Success)?.novel?.chapters?.count { it.isDownloaded }
    LaunchedEffect(chapterSignature) {
        cbzEligible = viewModel.cbzEligibleCount()
    }

    // One-time notice when the chosen voice could not be loaded. Acknowledged only once the snackbar has run its
    // course: leaving the screen cancels this effect first, and the saved notice is shown next time instead.
    val voiceNotice by ttsManager.voiceNotice.collectAsState()
    LaunchedEffect(voiceNotice) {
        voiceNotice?.let {
            snackbarHostState.showSnackbar(it, withDismissAction = true, duration = androidx.compose.material3.SnackbarDuration.Long)
            ttsManager.acknowledgeVoiceNotice()
        }
    }

    // Messages from the audio export queue: what was queued, what finished, what is stuck.
    val exportContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.exportMessages.collect { msg ->
            val res = exportContext.resources
            if (msg is com.abhinavxt.novelforge.ui.viewmodel.ExportMessage.AlreadyBuilt) {
                val r = snackbarHostState.showSnackbar(
                    res.getString(com.abhinavxt.novelforge.R.string.audio_export_already_built),
                    actionLabel = res.getString(com.abhinavxt.novelforge.R.string.audio_export_anyway),
                    duration = androidx.compose.material3.SnackbarDuration.Long,
                )
                if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) viewModel.exportAllChaptersAudio(force = true)
                return@collect
            }
            if (msg is com.abhinavxt.novelforge.ui.viewmodel.ExportMessage.ChapterStarted) {
                val r = snackbarHostState.showSnackbar(
                    res.getString(com.abhinavxt.novelforge.R.string.audio_export_chapter_started, msg.number),
                    actionLabel = res.getString(com.abhinavxt.novelforge.R.string.audio_export_cancel),
                    duration = androidx.compose.material3.SnackbarDuration.Long,
                )
                if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) viewModel.cancelAudioExport()
                return@collect
            }
            val text = when (msg) {
                is com.abhinavxt.novelforge.ui.viewmodel.ExportMessage.Res -> res.getString(msg.id, *msg.args.toTypedArray())
                is com.abhinavxt.novelforge.ui.viewmodel.ExportMessage.Plural -> res.getQuantityString(msg.id, msg.count, msg.count)
                is com.abhinavxt.novelforge.ui.viewmodel.ExportMessage.Waiting -> res.getString(waitReasonText(msg.reason))
                com.abhinavxt.novelforge.ui.viewmodel.ExportMessage.AlreadyBuilt,
                is com.abhinavxt.novelforge.ui.viewmodel.ExportMessage.ChapterStarted -> return@collect
            }
            snackbarHostState.showSnackbar(text)
        }
    }

    var deleteReadIds by remember { mutableStateOf<List<String>?>(null) }
    deleteReadIds?.let { ids ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleteReadIds = null },
            title = { Text("Delete read chapters?") },
            text = {
                Text(
                    "${ids.size} read chapter${if (ids.size == 1) "" else "s"} will be removed from this phone. " +
                        "Your reading progress stays, and you can download them again."
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    viewModel.deleteReadChapters(ids)
                    deleteReadIds = null
                }) { Text("Delete") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { deleteReadIds = null }) { Text("Cancel") }
            }
        )
    }

    // A deleted download counts as gone at once but its row stays in place (dimmed, inline Undo) until the delete commits; Undo within the window brings it back.
    // A change in the count restarts this, which dismisses the old snackbar before the next shows.
    val pendingDeletes by viewModel.pendingDownloadDeletes.collectAsState()
    // It follows the deletes still waiting, so it goes as soon as one starts: Undo is never offered for a delete that cannot be undone.
    val undoable by viewModel.undoableDownloadDeletes.collectAsState()
    LaunchedEffect(undoable) {
        if (undoable == 0) return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = if (undoable == 1) "Download deleted" else "$undoable downloads deleted",
            actionLabel = "Undo",
            duration = androidx.compose.material3.SnackbarDuration.Indefinite
        )
        if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) viewModel.undoDeleteChapterDownloads()
    }

    CoverTheme(coverUrl = (uiState as? NovelDetailUiState.Success)?.novel?.coverUrl) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            // Top bar stays clean — back button + title only. The offline
            // banner does NOT belong inside this row; it renders as a
            // full-width bar directly below the top bar instead.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))
                    .padding(start = 4.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBackClick) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Go back"
                    )
                }

                when (val state = uiState) {
                    is NovelDetailUiState.Success -> Text(
                        text = state.novel.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    else -> Text(
                        text = "Loading...",
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                // Translate, story recap and codex read chapter text; a comic has none.
                val isComic = (uiState as? NovelDetailUiState.Success)?.novel?.contentType == "MANGA"

                // Translation — only for a library book, whose row holds the switch
                if (!isComic && (uiState as? NovelDetailUiState.Success)?.isInLibrary == true) {
                    IconButton(onClick = { showTranslation = true }) {
                        Icon(
                            imageVector = Icons.Default.Translate,
                            contentDescription = "Translation"
                        )
                    }
                }

                if (!isComic && storyAvailable && (uiState as? NovelDetailUiState.Success)?.isInLibrary == true) {
                    IconButton(onClick = { showStory = true }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Notes,
                            contentDescription = "The story so far"
                        )
                    }
                    IconButton(onClick = { showAsk = true }) {
                        Icon(
                            imageVector = Icons.Default.QuestionAnswer,
                            contentDescription = "Ask the book"
                        )
                    }
                }

                // Character Codex — who's who, spoiler-safe
                if (!isComic) {
                    IconButton(onClick = onCodexClick) {
                        Icon(
                            imageVector = Icons.Default.Groups,
                            contentDescription = "Character codex"
                        )
                    }
                }

                // Imported books keep their only copy of the text or pages, so they get no clean-up menu;
                // an imported comic still gets the CBZ export.
                val isLocalBook = (uiState as? NovelDetailUiState.Success)?.isLocalNovel == true
                val showCbzExport = isComic && cbzEligible > 0
                val detailState = uiState as? NovelDetailUiState.Success
                val isServerBook = com.abhinavxt.novelforge.data.source.SourceManager.getSourceFromNovelId(novelId) is
                    com.abhinavxt.novelforge.data.server.ServerSource
                val webViewUrl = if (detailState != null && !isLocalBook && !isServerBook) {
                    com.abhinavxt.novelforge.data.source.SourceManager.constructNovelUrl(novelId)
                        .takeIf { com.abhinavxt.novelforge.data.source.net.WebCookies.isHttps(it) }
                } else null
                val canChangeCover = detailState?.isInLibrary == true
                if (detailState != null && (!isLocalBook || showCbzExport || canChangeCover || !isComic)) {
                    var menuOpen by remember { mutableStateOf(false) }
                    var findingElsewhere by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "More options"
                            )
                        }
                        androidx.compose.material3.DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            if (!isLocalBook) listOf<Pair<String, Int?>>("Download next 5" to 5, "Download next 10" to 10, "Download all unread" to null)
                                .forEach { (label, count) ->
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = {
                                            menuOpen = false
                                            viewModel.downloadNextUnread(count)
                                        }
                                    )
                                }
                            if (!isComic) androidx.compose.material3.DropdownMenuItem(
                                text = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.make_audiobook_action)) },
                                leadingIcon = { Icon(Icons.Default.Headphones, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    onMakeAudiobook()
                                }
                            )
                            if (!isLocalBook) androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Find elsewhere") },
                                onClick = {
                                    menuOpen = false
                                    if (findingElsewhere) return@DropdownMenuItem
                                    val title = detailState!!.novel.title
                                    scope.launch {
                                        findingElsewhere = true
                                        val catalogsOn = com.abhinavxt.novelforge.data.catalog.CatalogPrefs(screenContext).enabled
                                        val notice = if (catalogsOn) launch {
                                            snackbarHostState.showSnackbar("Looking for other titles...")
                                        } else null
                                        // Other titles come from the public catalogs only when the user turned them on in Settings.
                                        // Wait a few seconds at most; on a slow network search with the plain title.
                                        val alts = try {
                                            kotlinx.coroutines.withTimeoutOrNull(4_000L) {
                                                com.abhinavxt.novelforge.ui.viewmodel.AltTitleLookup(
                                                    enabled = { catalogsOn },
                                                    lookup = { t, c -> com.abhinavxt.novelforge.data.catalog.Catalogs.altTitles(screenContext).lookup(t, c) },
                                                ).titles(title, isComic)
                                            } ?: emptyList()
                                        } finally {
                                            findingElsewhere = false
                                            notice?.cancel()
                                        }
                                        com.abhinavxt.novelforge.ui.viewmodel.SearchRequests.pending.value =
                                            com.abhinavxt.novelforge.ui.viewmodel.SearchRequest(
                                                title, alts,
                                                if (isComic) com.abhinavxt.novelforge.data.source.SearchTypeFilter.COMICS
                                                else com.abhinavxt.novelforge.data.source.SearchTypeFilter.NOVELS,
                                            )
                                        onFindElsewhere()
                                    }
                                }
                            )
                            if (!isLocalBook) androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Delete read chapters") },
                                onClick = {
                                    menuOpen = false
                                    scope.launch {
                                        val ids = viewModel.deletableReadChapterIds()
                                        if (ids.isEmpty()) snackbarHostState.showSnackbar("No read chapters to delete")
                                        else deleteReadIds = ids
                                    }
                                }
                            )
                            // Novels from a source only: not imported, archived, server (Komga/Kavita) books or comics.
                            val canMerge = mergedIds != null && detailState?.isInLibrary == true && !isLocalBook && !isServerBook && !isComic && !isArchived
                            if (canMerge && !isMerged) androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Merge with another source...") },
                                onClick = {
                                    menuOpen = false
                                    showMergeSearch = true
                                }
                            )
                            if (canMerge && isMerged) androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Sources...") },
                                onClick = {
                                    menuOpen = false
                                    showSources = true
                                }
                            )
                            if (canChangeCover) androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Change cover") },
                                onClick = {
                                    menuOpen = false
                                    coverLauncher.launch(arrayOf("image/*"))
                                }
                            )
                            if (canChangeCover && hasCustomCover) androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Reset cover") },
                                onClick = {
                                    menuOpen = false
                                    coverScope.launch {
                                        repository.clearCustomCover(novelId)
                                    }
                                }
                            )
                            if (webViewUrl != null) androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Open in WebView") },
                                onClick = {
                                    menuOpen = false
                                    onOpenWebView(webViewUrl, detailState!!.novel.title)
                                }
                            )
                            if (showCbzExport) androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Export as CBZ") },
                                onClick = {
                                    menuOpen = false
                                    showCbzChoice = true
                                }
                            )
                        }
                    }
                }
            }
        }
    ) { paddingValues ->
        if (showCbzChoice) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showCbzChoice = false },
                title = { Text("Export as CBZ") },
                text = { Text("$cbzEligible chapter${if (cbzEligible != 1) "s" else ""} can be exported. Each becomes one .cbz file in a folder named after the series.") },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        showCbzChoice = false
                        cbzRange = Int.MIN_VALUE to Int.MAX_VALUE
                        cbzFolderLauncher.launch(null)
                    }) { Text("All chapters") }
                },
                dismissButton = {
                    androidx.compose.foundation.layout.Row {
                        androidx.compose.material3.TextButton(onClick = { showCbzChoice = false }) { Text("Cancel") }
                        androidx.compose.material3.TextButton(onClick = {
                            showCbzChoice = false
                            showCbzRange = true
                        }) { Text("Range...") }
                    }
                }
            )
        }
        if (showCbzRange) {
            DownloadRangeDialog(
                totalChapters = ((uiState as? NovelDetailUiState.Success)?.novel?.chapters?.size ?: 1).coerceAtLeast(1),
                title = "Export as CBZ",
                confirmLabel = "Choose folder",
                description = "Export a range of chapters. Chapters that are not downloaded are skipped.",
                chapterTitleAt = { (uiState as? NovelDetailUiState.Success)?.novel?.chapters?.getOrNull(it - 1)?.title },
                onConfirm = { from, to ->
                    showCbzRange = false
                    cbzRange = from to to
                    cbzFolderLauncher.launch(null)
                },
                onDismiss = { showCbzRange = false }
            )
        }
        // ── Outer Column ──
        // Wraps the banner + state switch so we apply paddingValues here
        // exactly once. The three branches below (Loading / Error / Success)
        // must NOT re-apply paddingValues or we'd double-pad.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // ★ Offline banner — full-width, sits right under the top bar,
            //   slides in/out as connectivity changes.
            OfflineBanner(monitor = networkMonitor)

            when (val state = uiState) {
                is NovelDetailUiState.Loading -> {
                    SkeletonNovelDetail()
                }

                is NovelDetailUiState.Error -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),  // NOTE: no .padding(paddingValues)
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "Error",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = state.message,
                                color = MaterialTheme.colorScheme.outline
                            )
                            if (com.abhinavxt.novelforge.ui.viewmodel.isBrowserCheckMessage(state.message)) {
                                val siteUrl = remember(novelId) {
                                    com.abhinavxt.novelforge.data.source.SourceManager.constructNovelUrl(novelId)
                                        .takeIf { com.abhinavxt.novelforge.data.source.net.WebCookies.isHttps(it) }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                                    if (siteUrl != null) androidx.compose.material3.Button(onClick = {
                                        openedSite = true
                                        onOpenWebView(siteUrl, "")
                                    }) { Text("Open site") }
                                    com.abhinavxt.novelforge.ui.viewmodel.browserFetchOffer(
                                        remember(novelId) { com.abhinavxt.novelforge.data.source.SourceManager.getSourceFromNovelId(novelId) },
                                    )?.let { js ->
                                        androidx.compose.material3.Button(onClick = { js.enableBrowserFetch(); viewModel.retryLoad() }) {
                                            Text("Load through browser")
                                        }
                                    }
                                    androidx.compose.material3.OutlinedButton(onClick = { viewModel.retryLoad() }) { Text("Retry") }
                                }
                            }
                        }
                    }
                }

                is NovelDetailUiState.Success -> {
                    NovelDetailContent(
                        viewModel = viewModel,
                        novel = remember(state.novel, pendingDeletes, customCover) {
                            val shown = customCover?.takeIf { it.isNotBlank() }?.let { state.novel.copy(coverUrl = it) } ?: state.novel
                            if (pendingDeletes.isEmpty()) shown else shown.copy(
                                chapters = shown.chapters.map { if (it.id in pendingDeletes) it.copy(isDownloaded = false) else it }
                            )
                        },
                        isInLibrary = state.isInLibrary,
                        chapterSources = chapterSources,
                        onReadFrom = if (isMerged) { chapter -> sourcesVm.openReadFrom(chapter.id); Unit } else null,
                        mergedSourcesLabel = mergedLabel,
                        onOpenSources = { showSources = true },
                        onOpenNovel = onOpenNovel,
                        onOpenTag = onOpenTag,
                        rawChip = if (app == null || state.isLocalNovel || state.novel.contentType == "MANGA" ||
                            !com.abhinavxt.novelforge.data.source.isRaw(viewModel.sourceLang, aiConfig.targetLanguage)) null
                        else {
                            val name = java.util.Locale.forLanguageTag(viewModel.sourceLang.replace('_', '-'))
                                .getDisplayLanguage(java.util.Locale.ENGLISH).ifEmpty { viewModel.sourceLang }
                            when {
                                !com.abhinavxt.novelforge.data.translation.AiCompletions.canTranslate(aiConfig) ->
                                    "Set up translation" to { showSetup = true }
                                state.isInLibrary -> (if (translateOn) "Raw · $name · Translating" else "Raw · $name") to { showTranslation = true }
                                else -> "Raw · $name · Add & translate" to { viewModel.toggleLibrary() }
                            }
                        },
                        onSetReadingPosition = { chapter ->
                            viewModel.startReadingFrom(chapter)
                        },
                        onMarkReadUpTo = { chapter -> viewModel.markReadUpTo(chapter) },
                        onMarkUnreadFrom = { chapter -> viewModel.markUnreadFrom(chapter) },
                        isLocalNovel = state.isLocalNovel,
                        isArchived = isArchived,
                        reimporting = reimporting,
                        onReimport = {
                            reimportScope.launch {
                                when (viewModel.reimportKind()) {
                                    com.abhinavxt.novelforge.data.manga.MangaImporter.Companion.ReimportKind.FILE ->
                                        reimportLauncher.launch(arrayOf("*/*"))
                                    else -> showReimportChoice = true
                                }
                            }
                        },
                        downloadState = downloadState,
                        downloadingChapters = allDownloadingChapters,
                        exportingChapters = exportingChapters,
                        audioExportedChapters = audioExportedChapters,
                        exportActivity = exportActivity,
                        bookmarks = bookmarks,
                        bookmarkCount = bookmarkCount,
                        highlights = highlights,
                        highlightCount = highlightCount,
                        newChapterCount = newChapterCount,
                        onMarkUpdateSeen = { viewModel.markUpdateSeen() },
                        onDeleteHighlight = { id -> viewModel.deleteHighlight(id) },
                        onUpdateHighlightNote = { id, note -> viewModel.updateHighlightNote(id, note) },
                        onToggleLibrary = {
                            val dups = if (state.isInLibrary) emptyList()
                            else com.abhinavxt.novelforge.data.findDuplicates(state.novel, libraryNovels)
                            if (dups.isEmpty()) viewModel.toggleLibrary() else duplicatesToConfirm = dups
                        },
                        onChapterClick = { id, url -> viewModel.chapterOpened(id); scope.launch { viewModel.prepareForRead(); onChapterClick(id, url) } },
                        onDownloadChapter = { chapter -> viewModel.downloadChapter(chapter) },
                        onDeleteChapterDownload = { chapter -> viewModel.deleteChapterDownload(chapter) },
                        pendingDeletes = pendingDeletes,
                        onUndoChapterDelete = { chapter -> viewModel.undoDeleteChapterDownload(chapter.id) },
                        onExportChapterAudio = { chapter -> viewModel.exportChapterAudio(chapter) },
                        onExportAllAudio = { viewModel.exportAllChaptersAudio() },
                        onMakeAudiobook = onMakeAudiobook,
                        onMakeAudiobookRange = onMakeAudiobookRange,
                        onOpenAudiobook = onOpenAudiobook,
                        onExportRangeAudio = { from, to ->
                            viewModel.exportChapterRangeAudio(from, to)
                        },
                        onCancelExport = { viewModel.cancelAudioExport() },
                        availableVoices = availableVoices,
                        currentVoice = currentVoice,
                        onVoiceSelected = { voice -> ttsManager.setVoice(voice) },
                        onDownloadAll = { viewModel.enqueueDownload(state.novel.chapters) },
                        onDownloadNext = { count -> viewModel.downloadNextUnread(count) },
                        onDownloadRange = { from, to ->
                            viewModel.enqueueDownload(
                                // from/to are list positions (what the dialog shows), not chapter numbers
                                state.novel.chapters.filterIndexed { index, c -> index + 1 in from..to && !c.isDownloaded }
                            )
                        },
                        onDeleteBookmark = { bookmarkId -> viewModel.deleteBookmark(bookmarkId) },
                        onUpdateBookmarkNote = { id, note -> viewModel.updateBookmarkNote(id, note) },
                        onBookmarkClick = { bookmark ->
                            // Navigate to the bookmarked chapter using the stored URL
                            viewModel.chapterOpened(bookmark.chapterId)
                            // Whole-chapter bookmarks store -1; the reader treats -1 as "no target" and resumes
                            // the saved position, so open those at the start explicitly.
                            onOpenChapterAt(bookmark.chapterId, bookmark.chapterUrl, maxOf(0, bookmark.paragraphIndex))
                        },
                        onShowModelDownload = { showModelDownloadDialog = true },
                        currentReadingChapterId = currentReadingChapterId,
                        hasProgress = hasProgress,
                        currentChapterNumber = currentChapterNumber,
                        currentPageIndex = currentPageIndex,
                        chaptersDescending = chaptersDescending,
                        chapterSortMode = chapterSortMode,
                        onChapterSortModeChange = viewModel::setChapterSortMode,
                        groupPrefs = groupPrefs,
                        onGroupPrefsChange = viewModel::setGroupPrefs,
                        chapterTitleMode = chapterTitleMode,
                        onChapterTitleModeChange = viewModel::setChapterTitleMode,
                        groupByVolume = groupByVolume,
                        onGroupByVolumeChange = viewModel::setGroupByVolume,
                        onToggleChapterOrder = viewModel::toggleChapterOrder,
                        estimatedTimeToFinish = estimatedTimeToFinish,
                        // NOTE: no `modifier = Modifier.padding(paddingValues)` here
                        // either — the outer Column already handled it.
                    )
                }
            }
        }
    }
    }

    // Model download dialog — shown at top level so it overlays everything
    if (showModelDownloadDialog) {
        ModelDownloadDialog(
            modelManager = ttsManager.modelManager,
            onDismiss = { showModelDownloadDialog = false },
            onModelDownloaded = {
                ttsManager.refreshVoiceList()
            }
        )
    }
}


/**
 * Re-themes [content] with an accent taken from the book's cover: primary
 * and its container colours are swapped, everything else (surfaces, text)
 * stays as is so legibility doesn't depend on the cover. Does nothing in
 * E-ink mode, when the setting is off, or for covers without a vivid colour.
 */
@Composable
private fun CoverTheme(coverUrl: String?, content: @Composable () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val eink = LocalEinkMode.current
    val enabled by (context.applicationContext as com.abhinavxt.novelforge.NovelReaderApplication)
        .themePreferences.coverAccent.collectAsState()
    val base = MaterialTheme.colorScheme

    val active = enabled && !eink && !coverUrl.isNullOrEmpty()
    // Seed from the cache so a book opened before doesn't flash the plain theme.
    var accent by remember(coverUrl, active) {
        mutableStateOf(if (active) CoverAccent.cached(coverUrl!!)?.color else null)
    }
    LaunchedEffect(coverUrl, active) {
        if (active && accent == null) accent = CoverAccent.load(context, coverUrl!!).color
    }

    val current = accent
    if (!active || current == null) {
        content()
        return
    }

    val primary = CoverPalette.accentOn(current, base.surface.toArgb())
    val container = CoverPalette.blend(base.surface.toArgb(), primary, 0.28f)
    val spec = tween<Color>(durationMillis = 300)
    MaterialTheme(
        colorScheme = base.copy(
            primary = animateColorAsState(Color(primary), spec, label = "coverPrimary").value,
            onPrimary = animateColorAsState(Color(CoverPalette.onAccent(primary)), spec, label = "coverOnPrimary").value,
            primaryContainer = animateColorAsState(Color(container), spec, label = "coverContainer").value,
            onPrimaryContainer = animateColorAsState(Color(CoverPalette.onAccent(container)), spec, label = "coverOnContainer").value,
            inversePrimary = Color(primary),
            surfaceTint = Color(primary)
        ),
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
        content = content
    )
}
