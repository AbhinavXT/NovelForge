package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.epub.DocumentFormat
import com.abhinavxt.novelforge.ui.components.ArchiveProblemContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.PronunciationManager
import com.abhinavxt.novelforge.data.TTSManager
import com.abhinavxt.novelforge.data.ThemePreferences
import com.abhinavxt.novelforge.ui.viewmodel.ReaderUiState
import com.abhinavxt.novelforge.ui.viewmodel.ReaderViewModel
import com.abhinavxt.novelforge.ui.viewmodel.isBrowserCheckMessage
import com.abhinavxt.novelforge.ui.components.ModelDownloadDialog
import com.abhinavxt.novelforge.data.ChapterPrefetcher
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    novelId: String,
    chapterId: String,
    chapterUrl: String,
    novelUrl: String,
    repository: NovelRepository,
    ttsManager: TTSManager,
    pronunciationManager: PronunciationManager? = null,
    themePreferences: ThemePreferences? = null,
    statsTracker: com.abhinavxt.novelforge.data.ReadingStatsTracker? = null,
    chapterPrefetcher: ChapterPrefetcher? = null,
    // Full-text search deep-jump; -1 = normal progress restore.
    targetParagraph: Int = -1,
    onBackClick: () -> Unit,
    onOpenCodex: ((name: String) -> Unit)? = null,
    onOpenWebView: ((url: String, title: String) -> Unit)? = null,
    onOpenNovel: ((novelId: String) -> Unit)? = null,
    viewModel: ReaderViewModel = viewModel(
        factory = ReaderViewModel.provideFactory(
            novelId, chapterId, chapterUrl, novelUrl = novelUrl, repository,
            themePreferences, statsTracker, chapterPrefetcher, targetParagraph,
            bookArchive = (LocalContext.current.applicationContext as? NovelReaderApplication)
                ?.bookArchive,
            offlineDictionaries = (LocalContext.current.applicationContext as? NovelReaderApplication)
                ?.offlineDictionaries,
            translations = (LocalContext.current.applicationContext as? NovelReaderApplication)?.translations,
            downloadManager = (LocalContext.current.applicationContext as? NovelReaderApplication)?.downloadManager,
            appContext = LocalContext.current.applicationContext
        )
    )
) {
    val uiState by viewModel.uiState.collectAsState()

    // Locating an archived book's file. OpenDocument rather than GetContent:
    // only it offers a grant that can outlive the process, which is what
    // keeps the book archivable afterwards.
    val locateFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.restoreFromFile(uri) }
    val scope = rememberCoroutineScope()

    // Text replacement rules: this book's own, then those for every book.
    val textReplacements = (LocalContext.current.applicationContext as? NovelReaderApplication)
        ?.textReplacements
    val allReplacementRules by (textReplacements?.rules ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList()) })
        .collectAsState()
    val replacementRules = remember(allReplacementRules, novelId) {
        textReplacements?.rulesFor(novelId, allReplacementRules).orEmpty()
    }

    // Back from Open site after a browser check: retry the failed chapter once.
    var openedSite by rememberSaveable { mutableStateOf(false) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && openedSite) {
                openedSite = false
                com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.forgetFailures()
                viewModel.reloadChapter()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Translation: why a chapter came up untranslated, and the book's translation sheet.
    val app = LocalContext.current.applicationContext as? NovelReaderApplication
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.translationErrors.collect { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
    }
    var showTranslation by remember { mutableStateOf(false) }
    if (showTranslation && app != null) {
        val config by app.translationSettings.config.collectAsState()
        com.abhinavxt.novelforge.ui.components.TranslationSheet(
            novelId = novelId,
            manager = app.translations,
            config = config,
            onChanged = { viewModel.reloadChapter() },
            onDismiss = { showTranslation = false }
        )
    }

    // TTS state
    val ttsState by ttsManager.state.collectAsState()
    val currentSentence by ttsManager.currentSentenceIndex.collectAsState()
    val currentTTSParagraph by ttsManager.currentParagraphIndex.collectAsState()
    val ttsSettings by ttsManager.settings.collectAsState()
    val shouldAutoContinue by ttsManager.shouldAutoContinue.collectAsState()
    var showTTSControls by remember { mutableStateOf(false) }
    var showModelDownloadDialog by remember { mutableStateOf(false) }

    val incognitoNow by (themePreferences?.incognito ?: kotlinx.coroutines.flow.MutableStateFlow(false)).collectAsState()
    // Bookmark state
    val isInLibrary by viewModel.isInLibrary.collectAsState()
    // Bookmark event — collect one-shot from Channel
    var bookmarkSavedFlag by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        viewModel.bookmarkSavedEvent.collect {
            bookmarkSavedFlag = true
        }
    }

    // Dictionary state
    val dictionaryState by viewModel.dictionaryState.collectAsState()
    val codexHit by viewModel.codexHit.collectAsState()
    val wordSaved by viewModel.wordSaved.collectAsState()
    val bookLookOn by viewModel.bookLookOn.collectAsState()

    // Reading time estimate
    val estimatedMinutesLeft by viewModel.estimatedMinutesLeft.collectAsState()
    val userWPM by viewModel.userWPM.collectAsState()

    // Infinite scroll (stitching)
    val stitchedChapters by viewModel.stitchedChapters.collectAsState()
    val contents by viewModel.contents.collectAsState()
    val stitchTail by viewModel.stitchTail.collectAsState()
    val activeChapterInfo by viewModel.activeChapterInfo.collectAsState()
    val whatNextOver by viewModel.whatNextOver.collectAsState()
    val lastChapterActive by viewModel.lastChapterActive.collectAsState()
    val lastChapterStitched by viewModel.lastChapterStitched.collectAsState()
    val whatNext by viewModel.whatNext.collectAsState()

    // Highlight state — highlights for the current chapter
    val chapterHighlights by viewModel.chapterHighlights.collectAsState()
    var highlightSavedFlag by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        viewModel.highlightSavedEvent.collect {
            highlightSavedFlag = true
        }
    }

    // NOTE: there is deliberately NO DisposableEffect stopping TTS here.
    //
    // There used to be one, and it was the cause of "playback stops and the
    // novel closes when the screen is off". onDispose cannot distinguish
    //   (a) the user navigated away            -- stop is correct
    //   (b) Android destroyed the Activity      -- stop is very wrong
    // and (b) is exactly what happens under memory pressure with the screen
    // off. The composition was disposed, TTS was stopped, the foreground
    // service was torn down, and on unlock the Activity came back recreated
    // with no reader on it.
    //
    // Stopping is now user-initiated only: the back handler below, the stop
    // button in the TTS panel, and the notification's stop action. Continuing
    // to play while the screen is off is the entire point of running a
    // media-playback foreground service.

    // ── Following playback ──────────────────────────────────────
    // TTSManager advances chapters itself now, so that it keeps working
    // when this screen doesn't exist. When the screen DOES exist it has
    // to follow, or you'd be looking at one chapter and hearing the
    // next. Guarded on the chapter actually differing, so navigating by
    // hand mid-playback doesn't get yanked back.
    val nowPlaying by ttsManager.nowPlaying.collectAsState()
    LaunchedEffect(nowPlaying) {
        val playing = nowPlaying ?: return@LaunchedEffect
        if (playing.novelId != novelId) return@LaunchedEffect
        if (playing.chapterUrl.isBlank()) return@LaunchedEffect
        val active = viewModel.activeChapterInfo.value?.chapterId
        if (playing.chapterId != active) {
            viewModel.goToChapter(playing.chapterId, playing.chapterUrl)
        }
    }

    // The one case TTSManager can't resolve alone: the next chapter
    // exists but isn't downloaded. It raises the auto-continue flag and
    // stops; if this screen happens to be alive, it can fetch and
    // resume. Otherwise playback simply ends, which is honest.
    LaunchedEffect(uiState) {
        val state = uiState
        if (state is ReaderUiState.Success && shouldAutoContinue) {
            // Small delay to ensure UI is ready
            kotlinx.coroutines.delay(500)
            val active = viewModel.activeChapterInfo.value
            ttsManager.autoContinueIfNeeded(
                text = state.chapter.content,
                novelTitle = state.chapter.novelTitle,
                chapterTitle = state.chapter.chapterTitle,
                coverUrl = state.chapter.novelCoverUrl,
                novelId = novelId,
                chapterId = active?.chapterId ?: state.chapter.chapterId,
                // Left blank on purpose. Neither the active-chapter info
                // nor the loaded chapter carries a URL, and the reader is
                // already showing this chapter so it has nothing to follow
                // to — TTSManager fills the URL in from the database on
                // the chapters it advances to itself.
                chapterUrl = "",
                chapterNumber = active?.chapterNumber ?: state.chapter.chapterNumber
            ) {
                // Fetch-and-retry, relative to the chapter being READ,
                // which with stitching can be past the anchor.
                val canNext = viewModel.activeChapterInfo.value?.canGoNext
                    ?: viewModel.canGoNext()
                if (canNext) {
                    viewModel.goToNextOfActiveWithRetry()
                }
            }
        }
    }

    when (val state = uiState) {
        is ReaderUiState.Loading -> {
            LoadingScreen()
        }

        is ReaderUiState.Restoring -> {
            LoadingScreen(label = "Restoring book from its file…")
        }

        is ReaderUiState.Translating -> {
            LoadingScreen(label = "Translating this chapter…")
        }

        is ReaderUiState.NeedsBookFile -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ArchiveProblemContent(
                        problem = state.problem,
                        onLocateFile = {
                            locateFileLauncher.launch(DocumentFormat.PICKER_MIME_TYPES)
                        },
                        onRestoreAnyway = { viewModel.restoreAnyway() }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(onClick = onBackClick) { Text("Back") }
                }
            }
        }

        is ReaderUiState.Error -> {
            ErrorScreen(
                message = state.message,
                onRetry = { viewModel.reloadChapter() },
                onLoadThroughBrowser = if (isBrowserCheckMessage(state.message)) {
                    com.abhinavxt.novelforge.ui.viewmodel.browserFetchOffer(
                        com.abhinavxt.novelforge.data.source.SourceManager.getSourceFromNovelId(novelId),
                    )?.let { js -> { js.enableBrowserFetch(); viewModel.reloadChapter() } }
                } else null,
                onOpenSite = if (onOpenWebView != null && isBrowserCheckMessage(state.message) &&
                    com.abhinavxt.novelforge.data.source.net.WebCookies.isHttps(chapterUrl)
                ) { { openedSite = true; onOpenWebView(chapterUrl, "") } } else null
            )
        }

        is ReaderUiState.Success -> {
            ReaderContent(
                chapter = state.chapter,
                settings = state.settings,
                ttsManager = ttsManager,
                ttsState = ttsState,
                currentSentence = currentSentence,
                currentTTSParagraph = currentTTSParagraph,
                ttsSettings = ttsSettings,
                showTTSControls = showTTSControls,
                onToggleTTSControls = { showTTSControls = !showTTSControls },
                onBackClick = {
                    // Explicit exit -- the ONLY place this preference is
                    // honoured. Deliberately not a DisposableEffect: onDispose
                    // also fires when Android destroys the Activity under
                    // memory pressure with the screen off, which would kill
                    // playback for reasons the user never chose.
                    if (!ttsSettings.continueOnExit) {
                        ttsManager.stop()
                    }
                    onBackClick()
                },
                // Active-relative: with stitching, "next/previous" means
                // relative to the chapter being read, not the anchor.
                // Without stitching these are identical to the originals.
                onPreviousChapter = { viewModel.goToPreviousOfActive() },
                onNextChapter = { viewModel.goToNextOfActive() },
                onNextChapterWithRetry = { viewModel.goToNextOfActiveWithRetry() },
                reactionFor = if (incognitoNow) null else viewModel::reactionFor,
                onReact = viewModel::react,
                onIncreaseFontSize = { viewModel.increaseFontSize() },
                onDecreaseFontSize = { viewModel.decreaseFontSize() },
                onCycleTheme = { viewModel.cycleTheme() },
                onCycleFont = { viewModel.cycleFont() },
                onSetTheme = { theme ->
                    viewModel.updateSettings(state.settings.copy(theme = theme))
                },
                onSetFont = { font ->
                    viewModel.updateSettings(state.settings.copy(font = font, customFont = null))
                },
                onUpdateSettings = { newSettings ->
                    viewModel.updateSettings(newSettings)
                },
                canGoPrevious = activeChapterInfo?.canGoPrevious ?: viewModel.canGoPrevious(),
                canGoNext = activeChapterInfo?.canGoNext ?: viewModel.canGoNext(),
                novelId = novelId,
                onSaveParagraphIndex = { index ->
                    // While TTS is playing it writes this row too, so the
                    // save is forward-only: glancing back at an earlier
                    // line must not rewind what you've already heard.
                    viewModel.saveParagraphIndex(
                        index,
                        forwardOnly = ttsState == com.abhinavxt.novelforge.data.TTSState.PLAYING
                    )
                },
                // Bookmark parameters
                isInLibrary = isInLibrary,
                bookmarkSaved = bookmarkSavedFlag,
                onAddBookmark = { index, text ->
                    viewModel.addBookmarkAtParagraph(index, text)
                },
                onBookmarkSavedShown = { bookmarkSavedFlag = false },
                onShowModelDownload = { showModelDownloadDialog = true },
                // Dictionary parameters
                dictionaryState = dictionaryState,
                onLookupWord = { word -> viewModel.lookupWord(word) },
                onDismissDictionary = { viewModel.dismissDictionary() },
                codexHit = codexHit,
                onOpenCodex = onOpenCodex,
                wordSaved = wordSaved,
                onToggleSaveWord = viewModel::toggleSaveWord,
                bookLookOn = if (isInLibrary) bookLookOn else null,
                onBookLookChange = { viewModel.setBookLookOn(it) },
                estimatedMinutesLeft = estimatedMinutesLeft,
                userWPM = userWPM,
                // Infinite scroll (stitching)
                stitchedChapters = stitchedChapters,
                stitchTail = stitchTail,
                whatNextOver = whatNextOver && onOpenNovel != null,
                lastChapterActive = lastChapterActive,
                lastChapterStitched = lastChapterStitched,
                whatNext = whatNext,
                onLoadWhatNext = viewModel::loadWhatNext,
                onOpenNovel = { id -> onOpenNovel?.invoke(id) },
                currentNovelId = novelId,
                onRequestStitchNext = { viewModel.requestStitchNext() },
                onActiveChapterChanged = { chapterId ->
                    viewModel.onActiveChapterChanged(chapterId)
                },
                // Highlight parameters
                chapterHighlights = chapterHighlights,
                highlightSaved = highlightSavedFlag,
                onAddHighlight = { paragraphIndex, startOffset, endOffset, selectedText ->
                    // Offsets come from the reader, computed against the
                    // exact paragraph the selection happened in (so stitched
                    // chapters work) and mapped back to the stored text.
                    viewModel.addHighlight(paragraphIndex, startOffset, endOffset, selectedText)
                },
                onHighlightSavedShown = { highlightSavedFlag = false },
                // Pronunciation: selection toolbar → dialog → dictionary.
                // addEntry trims + rejects blanks; the dialog already
                // guards blanks, so fire-and-forget is safe here.
                onSavePronunciation = { word, replacement ->
                    scope.launch {
                        pronunciationManager?.addEntry(word, replacement)
                    }
                },
                contents = contents,
                onOpenContentsEntry = { entry -> viewModel.openContentsEntry(entry) },
                replacementRules = replacementRules,
                onSaveReplacement = { id, ruleNovelId, find, replace ->
                    scope.launch {
                        if (id == null) textReplacements?.add(ruleNovelId, find, replace)
                        else textReplacements?.update(id, ruleNovelId, find, replace)
                    }
                },
                onDeleteReplacement = { id -> scope.launch { textReplacements?.delete(id) } },
                onOpenTranslation = { showTranslation = true }.takeIf { app != null && isInLibrary }
            )
        }
    }

    // "Previously in…" once the chapter is up, after a week or more away.
    val recap by viewModel.recap.collectAsState()
    val loaded = uiState as? ReaderUiState.Success
    recap?.let { r ->
        if (loaded != null) {
            com.abhinavxt.novelforge.ui.components.RecapSheet(
                recap = r,
                title = loaded.chapter.novelTitle,
                novelId = novelId,
                assistant = app?.readerAssistant?.takeIf { it.isAvailable },
                position = { r.chapterNumber to null },
                onDismiss = viewModel::dismissRecap
            )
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

@Composable
private fun LoadingScreen(label: String = "Loading chapter...") {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun ErrorScreen(
    message: String,
    onRetry: () -> Unit,
    onLoadThroughBrowser: (() -> Unit)? = null,
    onOpenSite: (() -> Unit)? = null
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.error
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Failed to Load",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.error
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.outline,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(24.dp))

            if (onOpenSite != null) {
                Button(onClick = onOpenSite) { Text("Open site") }
                Spacer(modifier = Modifier.height(8.dp))
            }
            if (onLoadThroughBrowser != null) {
                Button(onClick = onLoadThroughBrowser) { Text("Load through browser") }
                Spacer(modifier = Modifier.height(8.dp))
            }
            Button(onClick = onRetry) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Retry")
            }
        }
    }
}