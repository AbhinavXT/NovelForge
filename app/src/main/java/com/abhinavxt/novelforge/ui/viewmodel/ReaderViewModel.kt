package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.DictionaryRepository
import com.abhinavxt.novelforge.data.DictionaryState
import com.abhinavxt.novelforge.data.StarDictManager
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ChapterPrefetcher
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.ThemePreferences
import com.abhinavxt.novelforge.data.database.ChapterReactionEntity
import com.abhinavxt.novelforge.data.database.HighlightEntity
import com.abhinavxt.novelforge.data.epub.LocalBookArchive
import com.abhinavxt.novelforge.ui.components.ArchiveProblem
import com.abhinavxt.novelforge.ui.components.ReaderFormatting
import com.abhinavxt.novelforge.ui.components.toProblem
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.ReaderSettings
import com.abhinavxt.novelforge.data.model.ReaderTheme
import com.abhinavxt.novelforge.data.model.ReaderFont
import com.abhinavxt.novelforge.data.model.BookLook
import com.abhinavxt.novelforge.data.Vocabulary
import com.abhinavxt.novelforge.data.database.CodexNameEntity
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

// Navigation info for a chapter
data class ChapterNav(
    val id: String,
    val title: String,
    val url: String,
    val number: Int
)

/**
 * A chapter appended after the anchor chapter in scroll mode
 * (infinite-scroll "stitching"). The reader renders these below the
 * anchor with a divider between chapters. Window capped at
 * [ReaderViewModel.MAX_STITCHED] to bound memory.
 */
data class StitchedChapter(
    val nav: ChapterNav,
    val paragraphs: List<String>,
    val content: String,
    /** The book's own formatting, for imported EPUBs that kept it. */
    val formatting: ReaderFormatting? = null
)

/**
 * What the reader should render after the last chapter in the window.
 * LOADING_MORE  → slim spinner row; more chapters will stitch in.
 * WINDOW_FULL   → classic end-of-chapter navigation (Next resets the window).
 * FAILED        → stitch load failed (e.g. offline) — classic navigation.
 * END_OF_BOOK   → classic navigation with Next disabled.
 */
enum class StitchTailState { LOADING_MORE, WINDOW_FULL, FAILED, END_OF_BOOK }

/**
 * Info about the chapter the user's viewport is currently inside —
 * with stitching this can differ from the anchor chapter in uiState.
 * Drives the top bar and the prev/next buttons.
 */
data class ActiveChapterInfo(
    val chapterId: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val canGoPrevious: Boolean,
    val canGoNext: Boolean
)

// Complete chapter data for the reader
data class ReaderChapterData(
    val novelId: String,
    val novelTitle: String,
    // Local file path or remote URL — used as media-notification album art.
    val novelCoverUrl: String? = null,
    val chapterId: String,
    val chapterTitle: String,
    val chapterNumber: Int,
    val content: String,
    val paragraphs: List<String>,  // Content split into paragraphs
    val totalChapters: Int,
    val prevChapter: ChapterNav?,
    val nextChapter: ChapterNav?,
    val isFirstChapter: Boolean,
    val isLastChapter: Boolean,
    val savedParagraphIndex: Int = 0,  // Which paragraph user was reading
    /** The book's own formatting, for imported EPUBs that kept it. */
    val formatting: ReaderFormatting? = null
)

sealed interface ReaderUiState {
    object Loading : ReaderUiState
    data class Success(
        val chapter: ReaderChapterData,
        val settings: ReaderSettings
    ) : ReaderUiState
    data class Error(val message: String) : ReaderUiState

    /** An archived book's text is being read back from its file. */
    object Restoring : ReaderUiState

    /** The chapter is being translated before it's shown. */
    object Translating : ReaderUiState

    /** An archived book could not come back without the user's help. */
    data class NeedsBookFile(val problem: ArchiveProblem) : ReaderUiState
}

class ReaderViewModel(
    private val novelId: String,
    initialChapterId: String,
    initialChapterUrl: String,
    private val novelUrl: String,
    private val repository: NovelRepository,
    private val themePreferences: ThemePreferences? = null,
    private val statsTracker: ReadingStatsTracker? = null,
    private val prefetcher: ChapterPrefetcher? = null,
    targetParagraph: Int = -1,
    private val bookArchive: LocalBookArchive? = null,
    private val offlineDictionaries: StarDictManager? = null,
    private val translations: com.abhinavxt.novelforge.data.translation.TranslationManager? = null,
    private val downloadManager: com.abhinavxt.novelforge.data.DownloadManager? = null,
    appContext: android.content.Context? = null
) : ViewModel() {

    private val whatNextModel = WhatNextModel(viewModelScope, appContext?.applicationContext, novelId, repository)

    /** The book is over (see [NovelRepository.isOver]); with the last chapter on screen this decides the "What next" card. */
    val whatNextOver: StateFlow<Boolean> = whatNextModel.isOver

    /** Cached "More like this" for the "What next" card; loads only through [loadWhatNext]. */
    val whatNext: StateFlow<MoreLikeUi> = whatNextModel.state

    fun loadWhatNext() = whatNextModel.load()

    /** Why a chapter is showing untranslated, once per failure. */
    val translationErrors = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)

    /**
     * [content], translated first when the book is set to translate. A failed translation shows the
     * original and says why, rather than leaving the reader stuck.
     */
    private suspend fun readable(chapterId: String, content: String, showProgress: Boolean): String {
        val t = translations ?: return content
        if (!t.isTranslateOn(novelId) || t.isTranslated(chapterId, content)) return content
        if (showProgress) _uiState.value = ReaderUiState.Translating
        return try {
            t.translateChapter(novelId, chapterId, content).also {
                // The title was translated too; the top bar and contents read it from the list.
                repository.getChapterTitle(chapterId)?.let { title ->
                    chapterList = chapterList.map { c -> if (c.id == chapterId) c.copy(title = title) else c }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            translationErrors.tryEmit(
                (e as? com.abhinavxt.novelforge.data.UserFacingException)?.message ?: "Couldn't translate this chapter: ${e.message}"
            )
            content
        }
    }

    // The file the user last picked to restore from, kept so "Restore
    // anyway" applies to that file rather than to the one that went missing.
    private var pickedRestoreUri: Uri? = null

    // One-shot deep-jump target (full-text search → "open at the
    // matching paragraph"). Consumed on the first successful chapter
    // load, then cleared so chapter navigation and re-loads fall back
    // to normal progress restore.
    private var pendingTargetParagraph: Int = targetParagraph

    private val _uiState = MutableStateFlow<ReaderUiState>(ReaderUiState.Loading)
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    // Track current chapter info
    private var currentChapterId: String = initialChapterId
    private var currentChapterUrl: String = initialChapterUrl

    // Cache the chapter list for navigation
    private var chapterList: List<Chapter> = emptyList()
    private var novelTitle: String = ""

    // Cached for the media notification's album art. Held as a field rather
    // than re-queried in loadChapter(), which has no `novel` in scope and
    // runs on every chapter turn — one lookup per novel is enough.
    private var novelCoverUrl: String? = null

    // Track retry count
    private var retryCount = 0
    private val maxRetries = 3

    // Track if we should restore paragraph position
    private var shouldRestorePosition = true

    // ============ BOOKMARK STATE ============

    private val _isInLibrary = MutableStateFlow(false)
    val isInLibrary: StateFlow<Boolean> = _isInLibrary.asStateFlow()

    // ============ READING TIME ESTIMATE ============

    private val _estimatedMinutesLeft = MutableStateFlow<Int?>(null)
    val estimatedMinutesLeft: StateFlow<Int?> = _estimatedMinutesLeft.asStateFlow()

    private val _userWPM = MutableStateFlow<Int?>(null)
    val userWPM: StateFlow<Int?> = _userWPM.asStateFlow()

    // ============ INFINITE SCROLL (STITCHING) STATE ============

    private val _stitchedChapters = MutableStateFlow<List<StitchedChapter>>(emptyList())
    val stitchedChapters: StateFlow<List<StitchedChapter>> = _stitchedChapters.asStateFlow()

    private val _stitchTail = MutableStateFlow(StitchTailState.END_OF_BOOK)
    val stitchTail: StateFlow<StitchTailState> = _stitchTail.asStateFlow()

    private val _lastChapterActive = MutableStateFlow(false)
    /** The chapter being read is positively the book's last (list loaded, chapter found); gates the paged "What next" card. */
    val lastChapterActive: StateFlow<Boolean> = _lastChapterActive.asStateFlow()

    private val _lastChapterStitched = MutableStateFlow(false)
    /** The last chapter in the scroll window is positively the book's last; gates the scrolling "What next" card. */
    val lastChapterStitched: StateFlow<Boolean> = _lastChapterStitched.asStateFlow()

    private val _activeChapterInfo = MutableStateFlow<ActiveChapterInfo?>(null)
    val activeChapterInfo: StateFlow<ActiveChapterInfo?> = _activeChapterInfo.asStateFlow()

    private var anchorChapterId: String = initialChapterId
    private var activeChapterNumber: Int = 0
    private var activeChapterTitle: String = ""
    private var stitchLoading = false
    private var lastStitchFailed = false

    // Highlights Flow collector for the active chapter. Cancelled and
    // relaunched on every chapter change — without this, each chapter
    // switch leaked a collector and stale chapters kept overwriting
    // _chapterHighlights (pre-existing bug, more visible with stitching).
    private var highlightsJob: kotlinx.coroutines.Job? = null

    private val _bookmarkSavedEvent = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.BUFFERED)
    val bookmarkSavedEvent = _bookmarkSavedEvent.receiveAsFlow()

    // ============ DICTIONARY STATE ============

    private val _dictionaryState = MutableStateFlow<DictionaryState>(DictionaryState.Idle)
    val dictionaryState: StateFlow<DictionaryState> = _dictionaryState.asStateFlow()

    // ============ HIGHLIGHT STATE ============

    /**
     * Highlights for the current chapter — observed by the reader to render
     * colored overlays on paragraph text. Updated via Room Flow whenever
     * the user adds/removes/edits a highlight.
     */
    private val _chapterHighlights = MutableStateFlow<List<HighlightEntity>>(emptyList())
    val chapterHighlights: StateFlow<List<HighlightEntity>> = _chapterHighlights.asStateFlow()

    // Feedback signal: emits once when a highlight is saved
    private val _highlightSavedEvent = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.BUFFERED)
    val highlightSavedEvent = _highlightSavedEvent.receiveAsFlow()

    // ============ CODEX LOOKUP ============

    /** The codex entry for the word being defined, when the book has one the reader has reached. */
    private val _codexHit = MutableStateFlow<CodexNameEntity?>(null)
    val codexHit: StateFlow<CodexNameEntity?> = _codexHit.asStateFlow()

    private var codexNames: List<CodexNameEntity>? = null

    private suspend fun findCodexEntry(word: String): CodexNameEntity? {
        val key = word.trim { !it.isLetterOrDigit() }
        if (key.isEmpty()) return null
        val names = codexNames ?: repository.getCodexNamesOnce(novelId).also { codexNames = it }
        // Spoiler gate, as in the codex: nothing first seen past where the reader is.
        val ceiling = maxOf(
            repository.getReadingProgress(novelId)?.currentChapterNumber ?: 0,
            activeChapterNumber,
            (_uiState.value as? ReaderUiState.Success)?.chapter?.chapterNumber ?: 0
        )
        val reached = names.filter { it.firstChapterNumber <= ceiling }
        return reached.firstOrNull { it.name.equals(key, ignoreCase = true) }
            // "Wei" selected, codex knows "Li Wei": the most mentioned full name holding that word.
            ?: reached.filter { n -> n.name.split(' ').any { it.equals(key, ignoreCase = true) } }
                .maxByOrNull { it.occurrences }
    }

    // ============ VOCABULARY ============

    /** Whether the word in the Define sheet is in the vocabulary list. */
    private val _wordSaved = MutableStateFlow(false)
    val wordSaved: StateFlow<Boolean> = _wordSaved.asStateFlow()

    /** Saves the defined word with a sentence from this chapter that uses it; again forgets it. */
    fun toggleSaveWord() {
        val result = (_dictionaryState.value as? DictionaryState.Success)?.result ?: return
        val state = _uiState.value as? ReaderUiState.Success
        val saving = !_wordSaved.value
        _wordSaved.value = saving
        viewModelScope.launch {
            if (!saving) {
                repository.forgetWord(result.word)
                return@launch
            }
            val number = if (activeChapterNumber > 0) activeChapterNumber else state?.chapter?.chapterNumber
            val paragraphs = _stitchedChapters.value.firstOrNull { it.nav.number == number }?.paragraphs
                ?: state?.chapter?.paragraphs.orEmpty()
            repository.saveWord(
                word = result.word,
                definition = Vocabulary.definitionText(result.definitions.map { it.definition }),
                sentence = Vocabulary.sentenceWith(result.word, paragraphs),
                novelId = novelId,
                novelTitle = state?.chapter?.novelTitle,
                chapterNumber = number
            )
        }
    }

    fun lookupWord(word: String) {
        val cleanWord = word.trim()
        if (cleanWord.isBlank()) return

        _dictionaryState.value = DictionaryState.Loading
        _codexHit.value = null
        _wordSaved.value = false
        viewModelScope.launch {
            _codexHit.value = runCatching { findCodexEntry(cleanWord) }.getOrNull()
        }

        val languageCode = themePreferences?.dictionaryLanguage?.value?.code ?: "en"

        viewModelScope.launch {
            val result = offlineDictionaries?.lookup(cleanWord)
                ?: DictionaryRepository.lookup(cleanWord, languageCode)
            // Saving uses the dictionary's headword, so check that, not the raw selection.
            _wordSaved.value = result != null && repository.isWordSaved(result.word)
            _dictionaryState.value = if (result != null) {
                DictionaryState.Success(result)
            } else {
                DictionaryState.NotFound(cleanWord)
            }
        }
    }

    fun dismissDictionary() {
        _dictionaryState.value = DictionaryState.Idle
        _codexHit.value = null
    }

    // ============ RECAP ============

    /** "Previously in…" after a week or more away; null once dismissed or when there's nothing to say. */
    private val _recap = MutableStateFlow<com.abhinavxt.novelforge.data.RecapData?>(null)
    val recap: StateFlow<com.abhinavxt.novelforge.data.RecapData?> = _recap.asStateFlow()

    fun dismissRecap() {
        _recap.value = null
    }

    init {
        // Launched first so it reads the progress as it was, before this visit saves over it.
        // Not for a jump to a particular spot (search, codex, highlight): the reader came for that.
        if (targetParagraph < 0) {
            viewModelScope.launch {
                val progress = repository.getReadingProgress(novelId) ?: return@launch
                _recap.value = runCatching { repository.buildRecap(progress) }.getOrNull()
            }
        }
        loadChapterList()
    }

    private fun loadChapterList() {
        viewModelScope.launch {
            // Restore before anything reads chapters: the list itself can
            // change if the user accepts a file that no longer matches.
            var restored = false
            if (bookArchive != null && bookArchive.isArchived(novelId)) {
                if (!restoreArchived(fileUri = null, acceptChanges = false)) return@launch
                restored = true
            }
            restored = restored || justRestored
            justRestored = false

            try {
                val dbChapters = repository.getChapters(novelId).first()
                if (restored && dbChapters.isNotEmpty() &&
                    dbChapters.none { it.id == currentChapterId }
                ) {
                    // The accepted file is shorter than the book was and the
                    // saved chapter no longer exists; start from the last one.
                    val fallback = dbChapters.last()
                    currentChapterId = fallback.id
                    currentChapterUrl = fallback.url
                }

                if (dbChapters.isNotEmpty()) {
                    chapterList = dbChapters
                    val novel = repository.getNovelById(novelId)
                    novelTitle = novel?.title ?: ""
                    novelCoverUrl = novel?.coverUrl
                } else {
                    fetchChapterListFromNetwork()
                }

                _isInLibrary.value = repository.isInLibrary(novelId)

                loadContents()
                loadChapter()
            } catch (e: Exception) {
                e.printStackTrace()
                loadChapter()
            }
        }
    }

    private var justRestored = false

    // ============ CONTENTS ============

    private val _contents = MutableStateFlow(ReaderContents.EMPTY)
    /** The contents sheet: the book's own table of contents, else its chapters. */
    val contents: StateFlow<ReaderContents> = _contents.asStateFlow()

    private suspend fun loadContents() {
        val toc = try {
            repository.getBookToc(novelId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Could not load the book's contents", e)
            emptyList()
        }
        _contents.value = ReaderContents.build(toc, chapterList)
    }

    /**
     * Opens a contents entry in another chapter at its paragraph. A jump
     * within a chapter already on screen is the reader's to make (it just
     * scrolls), so this is only for chapters that need loading.
     */
    fun openContentsEntry(entry: ReaderContentsEntry) {
        viewModelScope.launch { statsTracker?.endSession() }
        pendingTargetParagraph = entry.paragraph
        goToChapter(entry.chapterId, entry.chapterUrl)
    }

    /**
     * Bring an archived book's text back, showing [ReaderUiState.Restoring]
     * meanwhile. Returns true when the chapters are readable; otherwise the
     * state explains what the user can do and false is returned.
     */
    private suspend fun restoreArchived(fileUri: Uri?, acceptChanges: Boolean): Boolean {
        val archive = bookArchive ?: return false
        _uiState.value = ReaderUiState.Restoring
        val result = if (fileUri != null) {
            archive.restoreFromPickedFile(novelId, fileUri, acceptChanges)
        } else {
            archive.restore(novelId, acceptChanges = acceptChanges)
        }
        return when (result) {
            is LocalBookArchive.RestoreResult.Restored,
            LocalBookArchive.RestoreResult.NothingToRestore -> {
                pickedRestoreUri = null
                prefetcher?.clear()
                true
            }
            else -> {
                pickedRestoreUri = fileUri
                _uiState.value = result.toProblem()
                    ?.let { ReaderUiState.NeedsBookFile(it) }
                    ?: ReaderUiState.Error("Couldn't restore this book.")
                false
            }
        }
    }

    /** The user pointed at the archived book's file. */
    fun restoreFromFile(uri: Uri) {
        viewModelScope.launch {
            if (restoreArchived(uri, acceptChanges = false)) {
                justRestored = true
                loadChapterList()
            }
        }
    }

    /** The user accepted a file whose text differs from what was archived. */
    fun restoreAnyway() {
        viewModelScope.launch {
            if (restoreArchived(pickedRestoreUri, acceptChanges = true)) {
                justRestored = true
                loadChapterList()
            }
        }
    }

    private suspend fun fetchChapterListFromNetwork() {
        try {
            // A merged entry's list is the merged one; one source's list must never stand in for it.
            if (repository.isMergedEntry(novelId)) return
            val novel = repository.fetchNovelDetails(novelId, novelUrl)

            if (novel != null) {
                chapterList = novel.chapters
                novelTitle = novel.title
                novelCoverUrl = novel.coverUrl
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // Delegates to the shared util — full-text search computes jump
    // targets with the same split, so the logic must not fork.
    private fun splitIntoParagraphs(content: String): List<String> {
        return com.abhinavxt.novelforge.util.ParagraphSplitter.split(content)
    }

    /**
     * An imported book's formatting for this chapter, matched to the text
     * being shown. Null for web chapters, books imported before formatting
     * was kept, or anything unreadable: the chapter then shows plain.
     */
    private suspend fun loadFormatting(chapterId: String, paragraphs: List<String>): ReaderFormatting? =
        try {
            val stored = repository.getChapterFormatting(chapterId)
            if (stored == null) null else withContext(Dispatchers.IO) {
                ReaderFormatting.build(stored, paragraphs, repository.bookImagesDir(novelId))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Could not load formatting for $chapterId", e)
            null
        }

    private var autoRetryEnabled = false
    private val maxAutoRetries = 3
    private var autoRetryCount = 0

    private fun loadChapter() {
        viewModelScope.launch {
            _uiState.value = ReaderUiState.Loading

            // Any hard navigation resets the stitch window — the new
            // chapter becomes the anchor and stitching starts fresh.
            _stitchedChapters.value = emptyList()
            stitchLoading = false
            lastStitchFailed = false

            try {
                val cachedContent = prefetcher?.getIfCached(currentChapterId)

                val content = (cachedContent ?: repository.getChapterContent(
                    novelId = novelId,
                    chapterId = currentChapterId,
                    chapterUrl = currentChapterUrl
                ))?.let { readable(currentChapterId, it, showProgress = true) }
                val settings = withBookLook(repository.getReaderSettings())

                if (content != null) {
                    retryCount = 0
                    autoRetryCount = 0

                    val currentIndex = chapterList.indexOfFirst { it.id == currentChapterId }
                    val currentChapter = chapterList.getOrNull(currentIndex)

                    val prevChapter = if (currentIndex > 0) {
                        chapterList.getOrNull(currentIndex - 1)?.toChapterNav()
                    } else null

                    val nextChapter = if (currentIndex >= 0 && currentIndex < chapterList.size - 1) {
                        chapterList.getOrNull(currentIndex + 1)?.toChapterNav()
                    } else null

                    val hasChapterList = chapterList.isNotEmpty()
                    val isFirst = hasChapterList && currentIndex == 0
                    val isLast = hasChapterList && currentIndex == chapterList.size - 1 && currentIndex >= 0

                    val paragraphs = splitIntoParagraphs(content)

                    val jumpTarget = pendingTargetParagraph
                    val savedParagraphIndex = if (jumpTarget >= 0) {
                        // Search-result deep jump wins over progress
                        // restore, exactly once.
                        pendingTargetParagraph = -1
                        jumpTarget.coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))
                    } else if (shouldRestorePosition) {
                        val progress = repository.getReadingProgress(novelId)
                        if (progress?.currentChapterId == currentChapterId) {
                            progress.paragraphIndex.coerceIn(0, paragraphs.size - 1)
                        } else {
                            0
                        }
                    } else {
                        0
                    }

                    val chapterData = ReaderChapterData(
                        novelId = novelId,
                        novelTitle = novelTitle,
                        novelCoverUrl = novelCoverUrl,
                        chapterId = currentChapterId,
                        chapterTitle = currentChapter?.title ?: "Chapter",
                        chapterNumber = currentChapter?.number ?: (currentIndex + 1).coerceAtLeast(1),
                        content = content,
                        paragraphs = paragraphs,
                        totalChapters = chapterList.size,
                        prevChapter = prevChapter,
                        nextChapter = nextChapter,
                        isFirstChapter = isFirst,
                        isLastChapter = isLast,
                        savedParagraphIndex = savedParagraphIndex,
                        formatting = loadFormatting(currentChapterId, paragraphs)
                    )

                    _uiState.value = ReaderUiState.Success(
                        chapter = chapterData,
                        settings = settings
                    )

                    anchorChapterId = currentChapterId
                    activeChapterNumber = chapterData.chapterNumber
                    activeChapterTitle = chapterData.chapterTitle
                    updateActiveInfo()
                    updateStitchTail()

                    statsTracker?.startSession(novelId, currentChapterId, content)

                    viewModelScope.launch {
                        val wordCount = content.split(Regex("\\s+")).count { it.isNotBlank() }
                        val estimatedMins = statsTracker?.estimateMinutes(wordCount)
                        _estimatedMinutesLeft.value = estimatedMins
                        _userWPM.value = statsTracker?.getUserWPM()
                    }

                    saveProgress(currentIndex + 1, savedParagraphIndex)

                    shouldRestorePosition = false
                    autoRetryEnabled = false

                    // Load highlights for this chapter via Room Flow
                    loadHighlightsForChapter(currentChapterId)

                    if (chapterList.isNotEmpty() && currentIndex >= 0) {
                        prefetcher?.prefetchAround(
                            novelId = novelId,
                            currentIndex = currentIndex,
                            chapters = chapterList.map {
                                ChapterPrefetcher.ChapterRef(id = it.id, url = it.url)
                            }
                        )
                    }
                } else {
                    handleLoadError(if (CloudflareInterceptor.wasChallengedRecentlyUrl(currentChapterUrl)) BROWSER_CHECK_MESSAGE else "Failed to load chapter content. The source may be temporarily unavailable.")
                }
            } catch (e: java.net.SocketTimeoutException) {
                handleLoadError("Connection timed out. The source is responding slowly.")
            } catch (e: java.net.UnknownHostException) {
                handleLoadError("No internet connection. Please check your network.")
            } catch (e: java.io.IOException) {
                handleLoadError(if (isBrowserCheckError(e, currentChapterUrl)) BROWSER_CHECK_MESSAGE else "Network error: ${e.message ?: "Connection failed"}")
            } catch (e: Exception) {
                e.printStackTrace()
                handleLoadError(if (isBrowserCheckError(e, currentChapterUrl)) BROWSER_CHECK_MESSAGE else "Error: ${e.message ?: "Something went wrong"}")
            }
        }
    }

    /**
     * Observe highlights for the given chapter from Room.
     * Collects into _chapterHighlights so the UI can render overlays.
     */
    private fun loadHighlightsForChapter(chapterId: String) {
        highlightsJob?.cancel()
        highlightsJob = viewModelScope.launch {
            repository.getHighlightsForChapter(chapterId).collect { highlights ->
                _chapterHighlights.value = highlights
            }
        }
    }

    private fun handleLoadError(message: String) {
        if (autoRetryEnabled && autoRetryCount < maxAutoRetries) {
            autoRetryCount++
            loadChapter()
        } else {
            autoRetryEnabled = false
            autoRetryCount = 0
            _uiState.value = ReaderUiState.Error(if (isBrowserCheckMessage(message)) message else "$message Tap to retry.")
        }
    }

    fun reloadChapter() {
        retryCount++
        loadChapter()
    }

    fun forceReloadChapter() {
        retryCount = 0
        viewModelScope.launch {
            _uiState.value = ReaderUiState.Loading
            try {
                val dbChapters = repository.getChapters(novelId).first()
                if (dbChapters.isNotEmpty()) {
                    chapterList = dbChapters
                }
                loadContents()
            } catch (e: Exception) { /* Ignore */ }
            loadChapter()
        }
    }

    private fun saveProgress(chapterNumber: Int, paragraphIndex: Int = 0) {
        viewModelScope.launch {
            try {
                repository.saveReadingProgress(
                    novelId = novelId,
                    chapterId = currentChapterId,
                    chapterNumber = chapterNumber,
                    paragraphIndex = paragraphIndex
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * @param forwardOnly set while TTS is playing. Both this and the
     *   playback loop write the same row, so a scroll back to re-read a
     *   line would otherwise rewind the position TTS had already passed.
     *   Off by default, because scrolling back with TTS idle is exactly
     *   how someone moves their bookmark backwards on purpose.
     */
    fun saveParagraphIndex(paragraphIndex: Int, forwardOnly: Boolean = false) {
        val currentState = _uiState.value
        if (currentState is ReaderUiState.Success) {
            viewModelScope.launch {
                try {
                    // Active chapter's number — with stitching the user
                    // may be several chapters past the anchor.
                    val chapterNumber = if (activeChapterNumber > 0) activeChapterNumber
                    else currentState.chapter.chapterNumber
                    checkFinished(currentState, chapterNumber, paragraphIndex)
                    if (forwardOnly) {
                        repository.saveReadingProgressForward(
                            novelId = novelId,
                            chapterId = currentChapterId,
                            chapterNumber = chapterNumber,
                            paragraphIndex = paragraphIndex
                        )
                    } else {
                        repository.saveReadingProgress(
                            novelId = novelId,
                            chapterId = currentChapterId,
                            chapterNumber = chapterNumber,
                            paragraphIndex = paragraphIndex
                        )
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private var finishedMarked = false

    /** Reaching the end of the last chapter can move the book to Completed (see NovelRepository.markFinished). */
    private fun checkFinished(state: ReaderUiState.Success, chapterNumber: Int, paragraphIndex: Int) {
        if (finishedMarked || chapterNumber != chapterList.maxOfOrNull { it.number }) return
        val count = if (state.chapter.chapterNumber == chapterNumber) state.chapter.paragraphs.size
        else _stitchedChapters.value.firstOrNull { it.nav.number == chapterNumber }?.paragraphs?.size ?: return
        // shortcut: the saved position is the top paragraph on screen, so "the end" is the last tenth of the chapter.
        if (paragraphIndex >= count * 9 / 10) {
            finishedMarked = true
            viewModelScope.launch { runCatching { repository.markFinished(novelId) } }
        }
    }

    /**
     * Moving from [fromId] to the chapter right after it finishes [fromId], which makes the chapter
     * before it eligible for the delete-after-reading rule. Any other move (a jump from the chapter
     * list or contents, or going back) leaves everything alone.
     */
    private fun onMovedTo(fromId: String, toId: String) {
        val manager = downloadManager ?: return
        val from = chapterList.indexOfFirst { it.id == fromId }
        if (from < 1 || chapterList.getOrNull(from + 1)?.id != toId) return
        manager.onChapterFinished(novelId, chapterList[from - 1].id, readingChapterId = toId)
    }

    fun goToPreviousChapter() {
        val currentState = _uiState.value
        if (currentState is ReaderUiState.Success) {
            currentState.chapter.prevChapter?.let { prev ->
                viewModelScope.launch { statsTracker?.endSession() }
                shouldRestorePosition = false
                autoRetryEnabled = false
                autoRetryCount = 0
                currentChapterId = prev.id
                currentChapterUrl = prev.url
                loadChapter()
            }
        }
    }

    fun goToNextChapter() {
        goToNextChapter(withAutoRetry = false)
    }

    fun goToNextChapterWithRetry() {
        goToNextChapter(withAutoRetry = true)
    }

    private fun goToNextChapter(withAutoRetry: Boolean) {
        val currentState = _uiState.value
        if (currentState is ReaderUiState.Success) {
            currentState.chapter.nextChapter?.let { next ->
                onMovedTo(currentChapterId, next.id)
                viewModelScope.launch { statsTracker?.endSession() }
                shouldRestorePosition = false
                autoRetryEnabled = withAutoRetry
                autoRetryCount = 0
                currentChapterId = next.id
                currentChapterUrl = next.url
                loadChapter()
            }
        }
    }

    fun goToChapter(chapterId: String, chapterUrl: String) {
        shouldRestorePosition = false
        autoRetryEnabled = false
        autoRetryCount = 0
        currentChapterId = chapterId
        currentChapterUrl = chapterUrl
        loadChapter()
    }

    fun canGoPrevious(): Boolean {
        val currentState = _uiState.value
        return currentState is ReaderUiState.Success && currentState.chapter.prevChapter != null
    }

    fun canGoNext(): Boolean {
        val currentState = _uiState.value
        return currentState is ReaderUiState.Success && currentState.chapter.nextChapter != null
    }

    // ============ PER-BOOK LOOK ============

    /** True while this book has its own font, size and theme. */
    private val _bookLookOn = MutableStateFlow(false)
    val bookLookOn: StateFlow<Boolean> = _bookLookOn.asStateFlow()

    private suspend fun withBookLook(app: ReaderSettings): ReaderSettings {
        val look = repository.getBookLook(novelId)
        _bookLookOn.value = look != null
        return (look?.applyTo(app) ?: app).copy(bookLanguage = repository.getBookLanguage(novelId))
    }

    /** On: the book keeps the look on screen now. Off: it goes back to the app's. */
    fun setBookLookOn(on: Boolean) {
        val currentState = _uiState.value as? ReaderUiState.Success ?: return
        _bookLookOn.value = on
        viewModelScope.launch {
            if (on) {
                repository.setBookLook(novelId, BookLook.of(currentState.settings))
            } else {
                repository.setBookLook(novelId, null)
                (_uiState.value as? ReaderUiState.Success)?.let {
                    _uiState.value = it.copy(settings = repository.getReaderSettings().copy(bookLanguage = it.settings.bookLanguage))
                }
            }
        }
    }

    fun updateSettings(newSettings: ReaderSettings) {
        val currentState = _uiState.value
        if (currentState is ReaderUiState.Success) {
            _uiState.value = currentState.copy(settings = newSettings)
            viewModelScope.launch {
                if (newSettings.bookLanguage != currentState.settings.bookLanguage) {
                    repository.setBookLanguage(novelId, newSettings.bookLanguage)
                }
                if (_bookLookOn.value) {
                    repository.setBookLook(novelId, BookLook.of(newSettings))
                    // Behaviour (mode, tap zones, ...) stays app-wide; the app's own look is left as it was.
                    repository.saveReaderSettings(BookLook.of(repository.getReaderSettings()).applyTo(newSettings))
                } else {
                    repository.saveReaderSettings(newSettings)
                }
            }
        }
    }

    fun increaseFontSize() {
        val currentState = _uiState.value
        if (currentState is ReaderUiState.Success && currentState.settings.fontSize < 32) {
            updateSettings(currentState.settings.copy(fontSize = currentState.settings.fontSize + 1))
        }
    }

    fun decreaseFontSize() {
        val currentState = _uiState.value
        if (currentState is ReaderUiState.Success && currentState.settings.fontSize > 12) {
            updateSettings(currentState.settings.copy(fontSize = currentState.settings.fontSize - 1))
        }
    }

    fun cycleTheme() {
        val currentState = _uiState.value
        if (currentState is ReaderUiState.Success) {
            val nextTheme = when (currentState.settings.theme) {
                ReaderTheme.PAPER -> ReaderTheme.SEPIA
                ReaderTheme.SEPIA -> ReaderTheme.SOLARIZED_LIGHT
                ReaderTheme.SOLARIZED_LIGHT -> ReaderTheme.EINK
                ReaderTheme.EINK -> ReaderTheme.DARK
                ReaderTheme.DARK -> ReaderTheme.AMOLED
                ReaderTheme.AMOLED -> ReaderTheme.NORD
                ReaderTheme.NORD -> ReaderTheme.DRACULA
                ReaderTheme.DRACULA -> ReaderTheme.GRUVBOX
                ReaderTheme.GRUVBOX -> ReaderTheme.CATPPUCCIN
                ReaderTheme.CATPPUCCIN -> ReaderTheme.NAVY
                ReaderTheme.NAVY -> ReaderTheme.GREY
                ReaderTheme.CUSTOM -> ReaderTheme.CUSTOM
                ReaderTheme.GREY -> ReaderTheme.PAPER
            }
            updateSettings(currentState.settings.copy(theme = nextTheme))
        }
    }

    fun cycleFont() {
        val currentState = _uiState.value
        if (currentState is ReaderUiState.Success) {
            val nextFont = when (currentState.settings.font) {
                ReaderFont.LITERATA -> ReaderFont.LORA
                ReaderFont.LORA -> ReaderFont.MERRIWEATHER
                ReaderFont.MERRIWEATHER -> ReaderFont.CRIMSON_TEXT
                ReaderFont.CRIMSON_TEXT -> ReaderFont.SOURCE_SANS
                ReaderFont.SOURCE_SANS -> ReaderFont.NOTO_SANS
                ReaderFont.NOTO_SANS -> ReaderFont.OPEN_DYSLEXIC
                ReaderFont.OPEN_DYSLEXIC -> ReaderFont.JETBRAINS_MONO
                ReaderFont.JETBRAINS_MONO -> ReaderFont.LITERATA
            }
            updateSettings(currentState.settings.copy(font = nextFont, customFont = null))
        }
    }

    fun setFont(font: ReaderFont) {
        val currentState = _uiState.value
        if (currentState is ReaderUiState.Success) {
            updateSettings(currentState.settings.copy(font = font, customFont = null))
        }
    }

    // ============ CHAPTER REACTIONS ============

    fun reactionFor(chapterId: String) = repository.observeReaction(chapterId)

    /** emoji null clears the reaction; a blank note is stored as none. */
    fun react(chapterId: String, emoji: String?, note: String?) {
        viewModelScope.launch {
            if (emoji == null) repository.clearReaction(chapterId)
            else repository.saveReaction(ChapterReactionEntity(chapterId, novelId, emoji, note?.trim()?.ifEmpty { null }, System.currentTimeMillis()))
        }
    }

    // ============ BOOKMARK METHODS ============

    fun addBookmarkAtParagraph(paragraphIndex: Int, paragraphText: String) {
        val currentState = _uiState.value
        if (currentState !is ReaderUiState.Success) return

        val chapter = currentState.chapter

        viewModelScope.launch {
            try {
                val snippet = if (paragraphText.length > 150) {
                    paragraphText.take(150).trim() + "…"
                } else {
                    paragraphText.trim()
                }

                repository.addBookmark(
                    novelId = novelId,
                    chapterId = currentChapterId,
                    chapterUrl = currentChapterUrl,
                    chapterNumber = chapter.chapterNumber,
                    chapterTitle = chapter.chapterTitle,
                    paragraphIndex = paragraphIndex,
                    textSnippet = snippet
                )

                Logger.d("Bookmark added at Ch.${chapter.chapterNumber}, paragraph $paragraphIndex")
                _bookmarkSavedEvent.trySend(Unit)
            } catch (e: Exception) {
                Logger.e("Failed to add bookmark", e)
            }
        }
    }

    // ============ HIGHLIGHT METHODS ============

    /**
     * Add a highlight from a text selection in the reader.
     *
     * The highlight is stored with paragraph index and character offsets
     * so we can render the overlay accurately. The selected text is also
     * stored for display in the "All Highlights" list even if the source
     * chapter content changes later.
     */
    fun addHighlight(
        paragraphIndex: Int,
        startOffset: Int,
        endOffset: Int,
        selectedText: String,
        color: String = "YELLOW"
    ) {
        val currentState = _uiState.value
        if (currentState !is ReaderUiState.Success) return

        val chapter = currentState.chapter

        viewModelScope.launch {
            try {
                repository.addHighlight(
                    novelId = novelId,
                    chapterId = currentChapterId,
                    chapterNumber = chapter.chapterNumber,
                    chapterTitle = chapter.chapterTitle,
                    paragraphIndex = paragraphIndex,
                    startOffset = startOffset,
                    endOffset = endOffset,
                    selectedText = selectedText,
                    color = color
                )
                Logger.d("Highlight added: Ch.${chapter.chapterNumber}, para $paragraphIndex [$startOffset:$endOffset]")
                _highlightSavedEvent.trySend(Unit)
            } catch (e: Exception) {
                Logger.e("Failed to add highlight", e)
            }
        }
    }

    fun updateHighlightNote(highlightId: Long, note: String?) {
        viewModelScope.launch {
            try {
                repository.updateHighlightNote(highlightId, note)
            } catch (e: Exception) {
                Logger.e("Failed to update highlight note", e)
            }
        }
    }

    fun updateHighlightColor(highlightId: Long, color: String) {
        viewModelScope.launch {
            try {
                repository.updateHighlightColor(highlightId, color)
            } catch (e: Exception) {
                Logger.e("Failed to update highlight color", e)
            }
        }
    }

    fun deleteHighlight(highlightId: Long) {
        viewModelScope.launch {
            try {
                repository.deleteHighlight(highlightId)
            } catch (e: Exception) {
                Logger.e("Failed to delete highlight", e)
            }
        }
    }

    // ============ INFINITE SCROLL (STITCHING) METHODS ============

    /**
     * UI calls this when the user scrolls near the end of the stitched
     * window. Loads the chapter AFTER the last chapter in the window and
     * appends it. Self-guarding: re-entrant calls, a full window, and
     * end-of-book are all no-ops, so the UI can call this freely.
     */
    fun requestStitchNext() {
        val state = _uiState.value as? ReaderUiState.Success ?: return
        if (stitchLoading || lastStitchFailed) return
        val window = _stitchedChapters.value
        if (window.size >= MAX_STITCHED) return

        val lastId = window.lastOrNull()?.nav?.id ?: anchorChapterId
        val lastIdx = chapterList.indexOfFirst { it.id == lastId }
        if (lastIdx < 0 || lastIdx >= chapterList.size - 1) return
        val next = chapterList[lastIdx + 1]

        stitchLoading = true
        viewModelScope.launch {
            try {
                val content = (prefetcher?.getIfCached(next.id)
                    ?: repository.getChapterContent(
                        novelId = novelId,
                        chapterId = next.id,
                        chapterUrl = next.url
                    ))?.let { readable(next.id, it, showProgress = false) }
                // A hard navigation may have replaced the anchor while we
                // were loading — if so, this result belongs to a dead window.
                val cur = _uiState.value as? ReaderUiState.Success
                if (content != null && cur?.chapter?.chapterId == state.chapter.chapterId) {
                    val paragraphs = splitIntoParagraphs(content)
                    val formatting = loadFormatting(next.id, paragraphs)
                    // Re-check: loading the formatting suspended too.
                    if ((_uiState.value as? ReaderUiState.Success)?.chapter?.chapterId != state.chapter.chapterId) {
                        return@launch
                    }
                    _stitchedChapters.value = _stitchedChapters.value + StitchedChapter(
                        // Translating may have just renamed it.
                        nav = (chapterList.firstOrNull { it.id == next.id } ?: next).toChapterNav(),
                        paragraphs = paragraphs,
                        content = content,
                        formatting = formatting
                    )
                    // Keep the prefetch pipeline warm past the new window end
                    prefetcher?.prefetchAround(
                        novelId = novelId,
                        currentIndex = lastIdx + 1,
                        chapters = chapterList.map {
                            ChapterPrefetcher.ChapterRef(id = it.id, url = it.url)
                        }
                    )
                } else if (content == null) {
                    // Offline / source error — tail falls back to the classic
                    // end-of-chapter navigation instead of spinning forever.
                    lastStitchFailed = true
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Stitch load failed", e)
                lastStitchFailed = true
            } finally {
                stitchLoading = false
                updateStitchTail()
            }
        }
    }

    /**
     * UI calls this when the viewport crosses a chapter divider. Everything
     * keyed to "the chapter being read" follows: bookmarks, highlights,
     * dictionary attribution, TTS content, reading progress, and the stats
     * session. Synchronous state mutation — callbacks fired right after
     * this (e.g. a bookmark) see the new chapter.
     */
    fun onActiveChapterChanged(chapterId: String) {
        if (chapterId == currentChapterId) return
        val state = _uiState.value as? ReaderUiState.Success ?: return

        val window = _stitchedChapters.value
        val (nav, content) = when (chapterId) {
            state.chapter.chapterId -> {
                val url = chapterList.firstOrNull { it.id == chapterId }?.url ?: return
                ChapterNav(
                    id = chapterId,
                    title = state.chapter.chapterTitle,
                    url = url,
                    number = state.chapter.chapterNumber
                ) to state.chapter.content
            }
            else -> {
                val stitched = window.firstOrNull { it.nav.id == chapterId } ?: return
                stitched.nav to stitched.content
            }
        }

        onMovedTo(currentChapterId, nav.id)
        currentChapterId = nav.id
        currentChapterUrl = nav.url
        activeChapterNumber = nav.number
        activeChapterTitle = nav.title
        updateActiveInfo()

        // Close the old chapter's stats session, open the new one
        viewModelScope.launch {
            statsTracker?.endSession()
            statsTracker?.startSession(novelId, nav.id, content)
        }

        // Highlights overlay follows the active chapter
        loadHighlightsForChapter(nav.id)

        // Persist the chapter switch immediately (the UI refines the
        // paragraph index moments later via saveParagraphIndex)
        saveProgress(nav.number, 0)

        // Whole-chapter estimate baseline for the new active chapter
        viewModelScope.launch {
            val wordCount = content.split(Regex("\\s+")).count { it.isNotBlank() }
            _estimatedMinutesLeft.value = statsTracker?.estimateMinutes(wordCount)
        }
    }

    private fun updateActiveInfo() {
        val idx = chapterList.indexOfFirst { it.id == currentChapterId }
        _activeChapterInfo.value = ActiveChapterInfo(
            chapterId = currentChapterId,
            chapterNumber = activeChapterNumber,
            chapterTitle = activeChapterTitle,
            canGoPrevious = idx > 0,
            canGoNext = idx >= 0 && idx < chapterList.size - 1
        )
        _lastChapterActive.value = com.abhinavxt.novelforge.data.recs.isLastChapterIndex(chapterList.size, idx)
    }

    private fun updateStitchTail() {
        val window = _stitchedChapters.value
        val lastId = window.lastOrNull()?.nav?.id ?: anchorChapterId
        val idx = chapterList.indexOfFirst { it.id == lastId }
        val hasNext = idx >= 0 && idx < chapterList.size - 1
        _lastChapterStitched.value = com.abhinavxt.novelforge.data.recs.isLastChapterIndex(chapterList.size, idx)
        _stitchTail.value = when {
            !hasNext -> StitchTailState.END_OF_BOOK
            lastStitchFailed -> StitchTailState.FAILED
            window.size >= MAX_STITCHED -> StitchTailState.WINDOW_FULL
            else -> StitchTailState.LOADING_MORE
        }
    }

    // ============ ACTIVE-RELATIVE NAVIGATION ============
    // With stitching, "next/previous chapter" must be relative to the
    // chapter the user is READING, not the anchor — otherwise pressing
    // Next while three chapters deep in the window would jump backwards.
    // Without stitching, active == anchor and these behave exactly like
    // the original goToNextChapter/goToPreviousChapter.

    fun goToPreviousOfActive() = navigateRelativeToActive(-1, withAutoRetry = false)

    fun goToNextOfActive() = navigateRelativeToActive(+1, withAutoRetry = false)

    fun goToNextOfActiveWithRetry() = navigateRelativeToActive(+1, withAutoRetry = true)

    private fun navigateRelativeToActive(delta: Int, withAutoRetry: Boolean) {
        val idx = chapterList.indexOfFirst { it.id == currentChapterId }
        if (idx < 0) return
        val target = chapterList.getOrNull(idx + delta) ?: return
        if (delta > 0) onMovedTo(currentChapterId, target.id)
        viewModelScope.launch { statsTracker?.endSession() }
        shouldRestorePosition = false
        autoRetryEnabled = withAutoRetry
        autoRetryCount = 0
        currentChapterId = target.id
        currentChapterUrl = target.url
        loadChapter()
    }

    private fun Chapter.toChapterNav(): ChapterNav {
        return ChapterNav(
            id = this.id,
            title = this.title,
            url = this.url,
            number = this.number
        )
    }

    // ============ LIFECYCLE ============

    override fun onCleared() {
        super.onCleared()
        prefetcher?.clear()
        // NOT viewModelScope: ViewModel.clear() cancels it BEFORE calling
        // onCleared(), so a coroutine launched here would be dead on arrival
        // and the session would never reach the DB. endSessionDetached()
        // runs on the tracker's own process-lifetime scope instead.
        statsTracker?.endSessionDetached()
    }

    companion object {
        /**
         * Max chapters appended after the anchor. Bounds memory for very
         * long sessions: a chapter's text is tens of KB and only visible
         * rows are composed, so 50 reads as endless. When the window fills,
         * the classic end-of-chapter navigation appears and pressing Next
         * resets the window with a fresh anchor.
         */
        const val MAX_STITCHED = 50

        fun provideFactory(
            novelId: String,
            chapterId: String,
            chapterUrl: String,
            novelUrl: String,
            repository: NovelRepository,
            themePreferences: ThemePreferences? = null,
            statsTracker: ReadingStatsTracker? = null,
            prefetcher: ChapterPrefetcher? = null,
            targetParagraph: Int = -1,
            bookArchive: LocalBookArchive? = null,
            offlineDictionaries: StarDictManager? = null,
            translations: com.abhinavxt.novelforge.data.translation.TranslationManager? = null,
            downloadManager: com.abhinavxt.novelforge.data.DownloadManager? = null,
            appContext: android.content.Context? = null
        ): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ReaderViewModel(novelId, chapterId, chapterUrl, novelUrl, repository, themePreferences, statsTracker, prefetcher, targetParagraph, bookArchive, offlineDictionaries, translations, downloadManager, appContext) as T
                }
            }
        }
    }
}