package com.abhinavxt.novelforge.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Card
import androidx.compose.foundation.layout.PaddingValues
import com.abhinavxt.novelforge.data.codex.NameExtractor
import com.abhinavxt.novelforge.data.database.CodexNameEntity
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import com.abhinavxt.novelforge.data.NightLightMode
import kotlin.math.roundToInt
import com.abhinavxt.novelforge.data.ProgressLineMode
import com.abhinavxt.novelforge.data.AmbientSound
import com.abhinavxt.novelforge.data.AmbientType
import com.abhinavxt.novelforge.data.ReaderComfortPrefs
import com.abhinavxt.novelforge.data.statusFooterText
import com.abhinavxt.novelforge.data.rulerPositionAfterDrag
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.abhinavxt.novelforge.data.bookProgressFraction
import com.abhinavxt.novelforge.data.bookChapterIndex
import androidx.compose.foundation.layout.systemGestures
import com.abhinavxt.novelforge.data.progressFraction
import com.abhinavxt.novelforge.data.tickPositions
import com.abhinavxt.novelforge.ui.components.readerEdgeGestures
import com.abhinavxt.novelforge.util.NightLightSchedule
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abhinavxt.novelforge.data.DictionaryState
import com.abhinavxt.novelforge.data.TTSManager
import com.abhinavxt.novelforge.data.TTSState
import com.abhinavxt.novelforge.data.model.ReaderSettings
import com.abhinavxt.novelforge.data.model.ReaderTheme
import com.abhinavxt.novelforge.data.model.ReaderFont
import com.abhinavxt.novelforge.data.model.ReadingMode
import com.abhinavxt.novelforge.data.model.TapAction
import com.abhinavxt.novelforge.data.database.HighlightEntity
import com.abhinavxt.novelforge.ui.components.QuickSettingsSheet
import com.abhinavxt.novelforge.ui.components.PagedReaderContent
import com.abhinavxt.novelforge.data.recs.shouldShowWhatNext
import com.abhinavxt.novelforge.ui.components.BookImage
import com.abhinavxt.novelforge.ui.components.ContentsSheet
import com.abhinavxt.novelforge.ui.viewmodel.ReaderContents
import com.abhinavxt.novelforge.ui.viewmodel.ReaderContentsEntry
import com.abhinavxt.novelforge.ui.components.FootnoteDialog
import com.abhinavxt.novelforge.ui.components.ParagraphFormat
import com.abhinavxt.novelforge.ui.components.QUOTE_INDENT_DP
import com.abhinavxt.novelforge.ui.components.ReaderFormatting
import com.abhinavxt.novelforge.ui.components.IMAGE_SPACING
import com.abhinavxt.novelforge.ui.components.BionicReading
import com.abhinavxt.novelforge.ui.components.DropCap
import com.abhinavxt.novelforge.ui.components.RangeBackgrounds
import com.abhinavxt.novelforge.ui.components.rangeBackgrounds
import com.abhinavxt.novelforge.ui.components.addBookFormatting
import com.abhinavxt.novelforge.ui.components.TextReplacementDialog
import com.abhinavxt.novelforge.ui.components.TextReplacementsSheet
import com.abhinavxt.novelforge.data.TextReplacementManager
import com.abhinavxt.novelforge.data.TextReplacements
import com.abhinavxt.novelforge.data.database.TextReplacementEntity
import com.abhinavxt.novelforge.ui.components.forBlock
import com.abhinavxt.novelforge.ui.components.sentenceRange
import com.abhinavxt.novelforge.data.epub.BlockStyle
import com.abhinavxt.novelforge.data.epub.Footnote
import com.abhinavxt.novelforge.ui.viewmodel.ReaderChapterData
import com.abhinavxt.novelforge.ui.viewmodel.StitchedChapter
import com.abhinavxt.novelforge.ui.viewmodel.StitchTailState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.ceil
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.VolumeKeyEvent
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.abhinavxt.novelforge.util.AutoScrollController
import com.abhinavxt.novelforge.util.MatchHighlight

// ─────────────────────────────────────────────────────────────────
// Split out of the original ReaderScreen.kt (Phase 3 refactor).
// Same package, pure move — no behavior change. Declarations used
// across files were promoted private → internal.
// ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderContent(
    chapter: ReaderChapterData,
    settings: ReaderSettings,
    ttsManager: TTSManager,
    ttsState: TTSState,
    currentSentence: Int,
    currentTTSParagraph: Int,
    ttsSettings: com.abhinavxt.novelforge.data.TTSSettings,
    showTTSControls: Boolean,
    onToggleTTSControls: () -> Unit,
    onBackClick: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onNextChapterWithRetry: () -> Unit,
    onIncreaseFontSize: () -> Unit,
    onDecreaseFontSize: () -> Unit,
    onCycleTheme: () -> Unit,
    onCycleFont: () -> Unit,
    onSetTheme: (ReaderTheme) -> Unit,
    onSetFont: (ReaderFont) -> Unit,
    onUpdateSettings: (ReaderSettings) -> Unit,
    canGoPrevious: Boolean,
    canGoNext: Boolean,
    novelId: String,
    onSaveParagraphIndex: (Int) -> Unit,
    // Bookmark parameters
    isInLibrary: Boolean,
    bookmarkSaved: Boolean,
    onAddBookmark: (paragraphIndex: Int, paragraphText: String) -> Unit,
    onBookmarkSavedShown: () -> Unit,
    onShowModelDownload: () -> Unit,
    // Dictionary
    dictionaryState: DictionaryState,
    onLookupWord: (String) -> Unit,
    onDismissDictionary: () -> Unit,
    estimatedMinutesLeft: Int? = null,
    userWPM: Int? = null,
    // Infinite scroll (stitching)
    stitchedChapters: List<StitchedChapter> = emptyList(),
    stitchTail: StitchTailState = StitchTailState.END_OF_BOOK,
    // "What next" after the last chapter of a finished book
    whatNextOver: Boolean = false,
    lastChapterActive: Boolean = false,
    lastChapterStitched: Boolean = false,
    whatNext: com.abhinavxt.novelforge.ui.viewmodel.MoreLikeUi = com.abhinavxt.novelforge.ui.viewmodel.MoreLikeUi(),
    onLoadWhatNext: () -> Unit = {},
    onOpenNovel: (String) -> Unit = {},
    currentNovelId: String = "",
    onRequestStitchNext: () -> Unit = {},
    onActiveChapterChanged: (String) -> Unit = {},
    // Highlight parameters
    chapterHighlights: List<HighlightEntity> = emptyList(),
    highlightSaved: Boolean = false,
    // Offsets are into the stored paragraph text, already mapped back from
    // what's shown when text replacements changed it.
    onAddHighlight: (paragraphIndex: Int, startOffset: Int, endOffset: Int, selectedText: String) -> Unit = { _, _, _, _ -> },
    onHighlightSavedShown: () -> Unit = {},
    // Pronunciation: save word → spoken replacement from the selection toolbar
    onSavePronunciation: (word: String, replacement: String) -> Unit = { _, _ -> },
    // Contents sheet: the book's own table of contents, else its chapters.
    // Entries in a chapter on screen are scrolled to here; others are
    // handed to onOpenContentsEntry to load.
    contents: ReaderContents = ReaderContents.EMPTY,
    onOpenContentsEntry: (ReaderContentsEntry) -> Unit = {},
    // Text replacement rules for this book (its own first, then every
    // book's). Shown text and TTS go through them; stored text doesn't.
    replacementRules: List<TextReplacementEntity> = emptyList(),
    onSaveReplacement: (id: Long?, novelId: String?, find: String, replace: String) -> Unit = { _, _, _, _ -> },
    onDeleteReplacement: (Long) -> Unit = {},
    // null hides the Translation row (book not in the library).
    onOpenTranslation: (() -> Unit)? = null,
    // Per-book look: null hides the switch (book not in the library).
    bookLookOn: Boolean? = null,
    onBookLookChange: (Boolean) -> Unit = {},
    // The codex entry for the word being defined, if the reader has reached one.
    codexHit: CodexNameEntity? = null,
    onOpenCodex: ((name: String) -> Unit)? = null,
    // Whether the defined word is in the vocabulary list, and the save/forget action.
    wordSaved: Boolean = false,
    onToggleSaveWord: () -> Unit = {},
    // null hides the end-of-chapter reaction row (incognito).
    reactionFor: ((chapterId: String) -> kotlinx.coroutines.flow.Flow<com.abhinavxt.novelforge.data.database.ChapterReactionEntity?>)? = null,
    onReact: (chapterId: String, emoji: String?, note: String?) -> Unit = { _, _, _ -> }
) {
    val colors = getThemeColors(settings)

    // ── Immersive mode ──────────────────────────────────────────
    // Tap center of screen to toggle. Hides top bar, bottom bar, and system bars.
    var isImmersive by remember { mutableStateOf(false) }

    // Control system bars (status bar + navigation bar)
    val view = LocalView.current
    DisposableEffect(isImmersive) {
        val window = (view.context as? android.app.Activity)?.window
            ?: return@DisposableEffect onDispose {}
        val controller = WindowInsetsControllerCompat(window, view)
        if (isImmersive) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            // Always restore system bars when leaving the reader
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Appearance bottom sheet state
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showContents by remember { mutableStateOf(false) }
    // Paged mode's current paragraph, for marking the contents entry.
    var pagedParagraph by remember(chapter.chapterId) { mutableIntStateOf(chapter.savedParagraphIndex) }

    // ── In-book find ────────────────────────────────────────────
    // Transient UI state, deliberately NOT in the ViewModel: closing
    // the reader should discard it, and matches derive entirely from
    // composition inputs (segments + query). Scroll mode searches the
    // whole stitched window; paged mode only renders the anchor
    // chapter, so it only searches that.
    var findActive by remember(chapter.chapterId) { mutableStateOf(false) }
    var findQuery by remember(chapter.chapterId) { mutableStateOf("") }
    var activeFindIndex by remember { mutableIntStateOf(0) }
    // Paged-mode jump requests: (monotonic id, paragraphIndex). The id
    // makes re-jumping to the same paragraph re-trigger the effect.
    var pagedFindRequest by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val findScope = rememberCoroutineScope()

    val listState = rememberLazyListState()
    // E-ink mode jumps instead of animating: an animated scroll smears on e-ink.
    val eink by rememberUpdatedState(com.abhinavxt.novelforge.ui.theme.LocalEinkMode.current)
    suspend fun jumpBy(px: Float) { if (eink) listState.scrollBy(px) else listState.animateScrollBy(px) }
    suspend fun jumpTo(index: Int) { if (eink) listState.scrollToItem(index) else listState.animateScrollToItem(index) }

    // Activity handle for the left-edge brightness gesture (null-safe:
    // no-ops in previews or non-activity hosts)
    val readerActivity = LocalContext.current as? android.app.Activity

    // Edge gestures, warm light and progress options (app-wide, SharedPreferences).
    val comfortPrefs = LocalContext.current.applicationContext.let { ctx -> remember { ReaderComfortPrefs(ctx) } }
    var comfort by remember { mutableStateOf(comfortPrefs.load()) }
    var edgeFeedback by remember { mutableStateOf<String?>(null) }
    var nowMinutes by remember { mutableIntStateOf(minutesOfDay()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMinutes = minutesOfDay()
            delay(60_000)
        }
    }

    // ── Stitched-window segment model ───────────────────────────
    // The LazyColumn renders the anchor chapter plus any stitched
    // chapters as one continuous list. Each segment records where its
    // paragraphs START in the global item index space; a divider item
    // sits BEFORE every stitched segment (hence the +1). Indices only
    // ever grow as chapters append, so scroll position never shifts.
    // Text replacements: segments hold the paragraphs as SHOWN, with the
    // book's formatting moved onto them and a map back to the stored text
    // for highlights and the TTS sentence. Paragraph counts never change.
    val replacements = remember(replacementRules) { TextReplacementManager.compile(replacementRules) }
    val segments = remember(chapter, stitchedChapters, replacements) {
        fun shown(paragraphs: List<String>): List<TextReplacements.Mapped>? =
            if (replacements.isEmpty) null
            else paragraphs.map { TextReplacements.apply(replacements, it) }.takeIf { maps -> maps.any { it.isChanged } }
        buildList {
            val anchorShown = shown(chapter.paragraphs)
            add(
                ReaderSegment(
                    chapterId = chapter.chapterId,
                    title = chapter.chapterTitle,
                    number = chapter.chapterNumber,
                    paragraphs = anchorShown?.map { it.text } ?: chapter.paragraphs,
                    content = chapter.content,
                    startIndex = 0,
                    formatting = anchorShown?.let { chapter.formatting?.mapped(it) } ?: chapter.formatting,
                    shown = anchorShown
                )
            )
            var offset = chapter.paragraphs.size
            stitchedChapters.forEach { stitched ->
                val stitchedShown = shown(stitched.paragraphs)
                add(
                    ReaderSegment(
                        chapterId = stitched.nav.id,
                        title = stitched.nav.title,
                        number = stitched.nav.number,
                        paragraphs = stitchedShown?.map { it.text } ?: stitched.paragraphs,
                        content = stitched.content,
                        startIndex = offset + 1,  // +1 = divider item
                        formatting = stitchedShown?.let { stitched.formatting?.mapped(it) } ?: stitched.formatting,
                        shown = stitchedShown
                    )
                )
                offset += 1 + stitched.paragraphs.size
            }
        }
    }
    val contentItemCount = remember(segments) {
        segments.last().let { it.startIndex + it.paragraphs.size }
    }

    // ── Find matches over the loaded text ───────────────────────
    // Recomputes when the query changes OR when stitching appends a
    // chapter (new text should become findable). Empty query → empty
    // list, so closing the bar (which clears the query) also clears
    // all match styling.
    val findMatches = remember(segments, findQuery, settings.readingMode) {
        val searchSegments = if (settings.readingMode == ReadingMode.PAGED) {
            segments.take(1)
        } else {
            segments
        }
        computeFindMatches(searchSegments, findQuery)
    }
    val safeFindIndex = activeFindIndex.coerceIn(0, (findMatches.size - 1).coerceAtLeast(0))
    val activeFindMatch = if (findActive) findMatches.getOrNull(safeFindIndex) else null

    val jumpToFindMatch: (Int) -> Unit = { idx ->
        findMatches.getOrNull(idx)?.let { m ->
            if (settings.readingMode == ReadingMode.PAGED) {
                pagedFindRequest = ((pagedFindRequest?.first ?: 0) + 1) to m.paragraphIndex
            } else {
                findScope.launch { jumpTo(m.globalIndex) }
            }
        }
    }

    // Auto-jump to the first match as the user types. Keyed on the
    // QUERY, not the match list — a stitch append also changes
    // findMatches and must not yank the scroll position.
    LaunchedEffect(findQuery) {
        if (findActive && findQuery.length >= MatchHighlight.MIN_QUERY_LENGTH) {
            activeFindIndex = 0
            if (findMatches.isNotEmpty()) jumpToFindMatch(0)
        }
    }

    // Global LazyColumn index → (segment, paragraph-within-segment).
    // A divider index resolves to the FOLLOWING segment at paragraph 0.
    val resolvePosition: (Int) -> Pair<ReaderSegment, Int> = remember(segments) {
        { global ->
            var result = segments.first() to 0
            for (seg in segments) {
                if (global < seg.startIndex) {
                    result = seg to 0
                    break
                }
                if (global < seg.startIndex + seg.paragraphs.size) {
                    result = seg to (global - seg.startIndex)
                    break
                }
                result = seg to (seg.paragraphs.size - 1).coerceAtLeast(0)
            }
            result
        }
    }

    // UI-side mirror of the ViewModel's active chapter. Local state so
    // per-frame reads don't round-trip through a flow; resets when the
    // anchor changes (hard navigation).
    var activeSegmentId by remember(chapter.chapterId) { mutableStateOf(chapter.chapterId) }
    val activeSegment = segments.firstOrNull { it.chapterId == activeSegmentId } ?: segments.first()

    var swipeOffset by remember { mutableFloatStateOf(0f) }

    // Selection clearing: increment this key to force SelectionContainer recomposition
    var selectionKey by remember { mutableIntStateOf(0) }

    // Whether a text-selection toolbar is currently showing. A tap
    // anywhere on the reader while this is true clears the selection
    // instead of triggering the tap-zone action (see the tap handler).
    var isTextSelectionActive by remember { mutableStateOf(false) }

    // "Pronounce" from the selection toolbar — holds the selected word
    // while the add-pronunciation dialog is open. Null = dialog closed.
    var pronunciationWord by remember { mutableStateOf<String?>(null) }

    // "Replace" from the selection toolbar, and the rules sheet.
    var replaceWord by remember { mutableStateOf<String?>(null) }
    var showReplacements by remember { mutableStateOf(false) }

    // A footnote opened by tapping its reference. Null = closed.
    var openNote by remember { mutableStateOf<Footnote?>(null) }
    val showNote: (Footnote) -> Unit = { note -> openNote = note }

    // Wrap onLookupWord to also clear selection
    val lookupWordAndClearSelection: (String) -> Unit = { word ->
        onLookupWord(word)
        selectionKey++
    }

    // Snackbar for bookmark confirmation
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()

    // Show snackbar when a bookmark is saved
    LaunchedEffect(bookmarkSaved) {
        if (bookmarkSaved) {
            snackbarHostState.showSnackbar("Bookmark saved!")
            onBookmarkSavedShown()
        }
    }

    // Show snackbar when a highlight is saved
    LaunchedEffect(highlightSaved) {
        if (highlightSaved) {
            snackbarHostState.showSnackbar("Highlight saved!")
            onHighlightSavedShown()
        }
    }

    LaunchedEffect(chapter.chapterId) {
        // Always scroll to the saved position — for new chapters this is 0
        // (top of page), for resumed chapters it's where the user left off.
        // The old code had `if (savedParagraphIndex > 0)` which caused
        // new chapters to start in the middle because the LazyColumn
        // retained its previous scroll position.
        delay(100)
        listState.scrollToItem(chapter.savedParagraphIndex)
    }

    // Auto-scroll to current TTS paragraph. TTS reads the ACTIVE
    // chapter, so its paragraph index maps to global index via the
    // active segment's start offset.
    LaunchedEffect(currentTTSParagraph, ttsState) {
        if (ttsState == TTSState.PLAYING && currentTTSParagraph >= 0) {
            val target = activeSegment.startIndex + currentTTSParagraph
            val firstVisible = listState.firstVisibleItemIndex
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: firstVisible

            if (target < firstVisible || target > lastVisible) {
                jumpTo(target)
            }
        }
    }

    // ── Position pipeline: active chapter + progress save ────────
    // Divider crossings switch the active chapter IMMEDIATELY (so
    // bookmarks/TTS/stats follow); the paragraph-index save is
    // debounced. collectLatest restarts on every scroll change,
    // reproducing the old LaunchedEffect+delay(500) debounce.
    LaunchedEffect(segments) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .collectLatest { global ->
                val (seg, within) = resolvePosition(global)
                if (seg.chapterId != activeSegmentId) {
                    activeSegmentId = seg.chapterId
                    onActiveChapterChanged(seg.chapterId)
                }
                delay(500)
                onSaveParagraphIndex(within)
            }
    }

    // ── Stitch trigger: load the next chapter before the user arrives ──
    LaunchedEffect(segments, stitchTail, settings.readingMode) {
        if (settings.readingMode != ReadingMode.SCROLL) return@LaunchedEffect
        if (stitchTail != StitchTailState.LOADING_MORE) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { lastVisible ->
                if (lastVisible >= contentItemCount - 8) {
                    onRequestStitchNext()
                }
            }
    }

    val currentResolve by rememberUpdatedState(resolvePosition)
    DisposableEffect(Unit) {
        onDispose {
            val (_, within) = currentResolve(listState.firstVisibleItemIndex)
            onSaveParagraphIndex(within)
        }
    }

    // ── Dynamic "time left in chapter" ──────────────────────────
    // Personal WPM (fallback 230) × words from the current position to
    // the end of the ACTIVE chapter. Prefix sums keep it O(segments)
    // per recomposition.
    val wordPrefixSums = remember(segments) {
        segments.associate { seg ->
            seg.chapterId to IntArray(seg.paragraphs.size + 1).also { sums ->
                seg.paragraphs.forEachIndexed { i, para ->
                    sums[i + 1] = sums[i] + para.split(whitespaceRegex).count { it.isNotBlank() }
                }
            }
        }
    }
    val dynamicMinutesLeft: Int? = run {
        val sums = wordPrefixSums[activeSegment.chapterId] ?: return@run estimatedMinutesLeft
        val (seg, within) = resolvePosition(listState.firstVisibleItemIndex)
        if (seg.chapterId != activeSegment.chapterId) return@run estimatedMinutesLeft
        val remaining = sums.last() - sums[(within).coerceIn(0, sums.size - 1)]
        if (remaining <= 0) return@run null
        val wpm = (userWPM ?: 0).takeIf { it > 0 } ?: 230
        ceil(remaining / wpm.toFloat()).toInt().coerceAtLeast(1)
    }

    // ── Progress line, status footer and in-chapter slider ──────
    val pagedMode = settings.readingMode == ReadingMode.PAGED
    val progressParagraphs = if (pagedMode) segments.first().paragraphs.size else activeSegment.paragraphs.size
    val progressWithin = if (pagedMode) pagedParagraph else resolvePosition(listState.firstVisibleItemIndex).second
    val chapterFraction = progressFraction(progressWithin, progressParagraphs - 1)
    val chapterIndexZero = bookChapterIndex(contents.chapterOrder, activeSegment.chapterId, activeSegment.number)
    val gestureDensity = androidx.compose.ui.platform.LocalDensity.current
    val gestureInsets = androidx.compose.foundation.layout.WindowInsets.systemGestures
    val gestureInsetLeft = gestureInsets.getLeft(gestureDensity, androidx.compose.ui.unit.LayoutDirection.Ltr)
    val gestureInsetRight = gestureInsets.getRight(gestureDensity, androidx.compose.ui.unit.LayoutDirection.Ltr)
    val lineFraction = if (comfort.progressLine == ProgressLineMode.BOOK) {
        bookProgressFraction(chapterIndexZero, chapter.totalChapters, chapterFraction)
    } else chapterFraction
    val lineTicks = when (comfort.progressLine) {
        ProgressLineMode.CHAPTER -> tickPositions(
            contents.entries.filter { it.chapterId == activeSegment.chapterId }.map { it.paragraph },
            progressParagraphs, 200
        )
        ProgressLineMode.BOOK -> tickPositions((1 until chapter.totalChapters).toList(), chapter.totalChapters, 60)
        ProgressLineMode.OFF -> emptyList()
    }

    // ── Auto-scroll controller (teleprompter-style continuous drift) ──
    // Standalone of TTS — auto-scroll is for hands-free *reading*. TTS
    // already does its own current-paragraph-tracking scroll (see the
    // LaunchedEffect at top of this composable). The two are mutually
    // exclusive at the UI level (see TTS-mutex LaunchedEffect below).
    val autoScrollScope = rememberCoroutineScope()
    val autoScrollController = remember(listState) {
        AutoScrollController(autoScrollScope, listState)
    }
    val autoScrollState by autoScrollController.state.collectAsState()
    val isAutoScrollActive = autoScrollState != AutoScrollController.State.IDLE

    // Sync speed from settings → controller. Settings is the source of
    // truth; the controller reads from it. When the user adjusts the
    // slider in QuickSettings, this LaunchedEffect picks up the change
    // and the running scroll loop respects the new speed on its next
    // frame (no restart needed — the loop reads speedPxPerSec.value
    // every frame).
    LaunchedEffect(settings.autoScrollSpeed) {
        autoScrollController.setSpeed(settings.autoScrollSpeed.toFloat())
    }

    // TTS mutex: starting TTS while auto-scroll is active stops auto-
    // scroll. Without this, both try to drive the screen and you get
    // visual jitter as TTS auto-scrolls to the current paragraph
    // while our loop is also drifting downward.
    LaunchedEffect(ttsState) {
        if (ttsState == TTSState.PLAYING && isAutoScrollActive) {
            autoScrollController.stop()
        }
    }

    // Lifecycle: pause auto-scroll when the screen goes into the
    // background (user pressed home, screen turned off, etc).
    // We pause rather than stop so resuming the app resumes the
    // scroll where it left off.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, autoScrollController) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE &&
                autoScrollState == AutoScrollController.State.ACTIVE
            ) {
                autoScrollController.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Ambient sound: plays while this screen is started, or while read-aloud runs.
    // No audio focus is taken, so TTS is never ducked.
    val ambient = remember { AmbientSound() }
    var started by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycleOwner) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) started = true
            if (e == Lifecycle.Event.ON_STOP) started = false
        }
        lifecycleOwner.lifecycle.addObserver(o)
        onDispose { lifecycleOwner.lifecycle.removeObserver(o) }
    }
    val ttsActive = ttsState == TTSState.PLAYING
    val ambientTarget = if (comfort.ambient != AmbientType.OFF && (started || ttsActive)) comfort.ambient else null
    LaunchedEffect(ambientTarget) {
        if (ambientTarget != null) ambient.start(ambientTarget, comfort.ambientVolume) else ambient.stop()
    }
    LaunchedEffect(comfort.ambientVolume) { ambient.setVolume(comfort.ambientVolume) }
    DisposableEffect(ambient) { onDispose { ambient.stop() } }

    // Stop auto-scroll on screen exit. Without this, the coroutine
    // scope persists for one frame after navigation and the loop
    // can fire one final scrollBy on a recycled LazyListState.
    DisposableEffect(autoScrollController) {
        onDispose { autoScrollController.stop() }
    }

    // Chapter-end behavior. When the controller hits the bottom of the
    // current chapter, it fires this callback. We advance (if possible)
    // and tell the controller — which then gives the user a 2-second
    // pause at the top of the new chapter before resuming the scroll
    // loop. If we can't advance (last chapter), we just stop.
    val onAutoScrollChapterEnd: () -> Unit = {
        if (canGoNext) {
            onNextChapter()
            autoScrollController.onChapterAdvanced()
        } else {
            autoScrollController.stop()
        }
    }

    // ── Contents sheet ──
    if (showContents) {
        val paged = settings.readingMode == ReadingMode.PAGED
        val (here, paragraph) = if (paged) {
            chapter.chapterId to pagedParagraph
        } else {
            resolvePosition(listState.firstVisibleItemIndex).let { (seg, within) -> seg.chapterId to within }
        }
        ContentsSheet(
            contents = contents,
            currentIndex = contents.currentIndex(here, paragraph),
            onSelect = { entry ->
                showContents = false
                if (paged) {
                    // Paged mode only holds the anchor chapter.
                    if (entry.chapterId == chapter.chapterId) {
                        pagedFindRequest = ((pagedFindRequest?.first ?: 0) + 1) to entry.paragraph
                    } else {
                        onOpenContentsEntry(entry)
                    }
                } else {
                    val seg = segments.firstOrNull { it.chapterId == entry.chapterId }
                    if (seg != null && seg.paragraphs.isNotEmpty()) {
                        findScope.launch {
                            listState.scrollToItem(
                                seg.startIndex + entry.paragraph.coerceIn(0, seg.paragraphs.size - 1)
                            )
                        }
                    } else {
                        onOpenContentsEntry(entry)
                    }
                }
            },
            onDismiss = { showContents = false }
        )
    }

    // ── Quick settings bottom sheet: reading mode, themes, fonts, etc. ──
    if (showAppearanceSheet) {
        QuickSettingsSheet(
            settings = settings,
            onSettingsChanged = { newSettings -> onUpdateSettings(newSettings) },
            bookLookOn = bookLookOn,
            onBookLookChange = onBookLookChange,
            comfort = comfort,
            onComfortChange = { comfort = it; comfortPrefs.save(it) },
            onNavigateToPronunciation = null, // Wire up if nav controller is available
            onOpenTextReplacements = {
                showAppearanceSheet = false
                showReplacements = true
            },
            onOpenTranslation = onOpenTranslation?.let { open ->
                {
                    showAppearanceSheet = false
                    open()
                }
            },
            onDismiss = { showAppearanceSheet = false }
        )
    }

    if (showReplacements) {
        TextReplacementsSheet(
            novelId = novelId,
            rules = replacementRules,
            onSave = onSaveReplacement,
            onDelete = onDeleteReplacement,
            onDismiss = { showReplacements = false }
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            AnimatedVisibility(
                visible = !isImmersive,
                enter = slideInVertically(initialOffsetY = { -it }),
                exit = slideOutVertically(targetOffsetY = { -it })
            ) {
                if (findActive) {
                    ReaderFindBar(
                        query = findQuery,
                        onQueryChange = { findQuery = it },
                        matchCount = findMatches.size,
                        activeIndex = safeFindIndex,
                        onPrev = {
                            if (findMatches.isNotEmpty()) {
                                val n = (safeFindIndex - 1 + findMatches.size) % findMatches.size
                                activeFindIndex = n
                                jumpToFindMatch(n)
                            }
                        },
                        onNext = {
                            if (findMatches.isNotEmpty()) {
                                val n = (safeFindIndex + 1) % findMatches.size
                                activeFindIndex = n
                                jumpToFindMatch(n)
                            }
                        },
                        onClose = {
                            findActive = false
                            findQuery = ""
                            activeFindIndex = 0
                        },
                        backgroundColor = colors.background,
                        contentColor = colors.text
                    )
                } else {
                    ReaderTopBar(
                        // Active chapter — with stitching the user may be
                        // several chapters past the anchor.
                        chapterTitle = activeSegment.title,
                        novelTitle = chapter.novelTitle,
                        chapterNumber = activeSegment.number,
                        totalChapters = chapter.totalChapters,
                        ttsState = ttsState,
                        estimatedMinutesLeft = dynamicMinutesLeft,
                        onBackClick = onBackClick,
                        onTTSClick = onToggleTTSControls,
                        onFindClick = {
                            findActive = true
                            isImmersive = false
                        },
                        onContentsClick = if (contents.entries.isNotEmpty()) {
                            { showContents = true }
                        } else null,
                        isAutoScrollActive = isAutoScrollActive,
                        onAutoScrollClick = {
                            when (autoScrollState) {
                                AutoScrollController.State.IDLE,
                                AutoScrollController.State.CHAPTER_END ->
                                    autoScrollController.start(onAutoScrollChapterEnd)
                                AutoScrollController.State.ACTIVE,
                                AutoScrollController.State.PAUSED ->
                                    autoScrollController.stop()
                            }
                        },
                        backgroundColor = colors.background,
                        contentColor = colors.text
                    )
                }
            }
        },
        bottomBar = {
            AnimatedVisibility(
                visible = !isImmersive,
                enter = slideInVertically(initialOffsetY = { it }),
                exit = slideOutVertically(targetOffsetY = { it })
            ) {
                ReaderBottomBar(
                    settings = settings,
                    canGoPrevious = canGoPrevious,
                    canGoNext = canGoNext,
                    onPreviousClick = onPreviousChapter,
                    onNextClick = onNextChapter,
                    onIncreaseFontSize = onIncreaseFontSize,
                    onDecreaseFontSize = onDecreaseFontSize,
                    onOpenAppearance = { showAppearanceSheet = true },
                    onToggleFullscreen = { isImmersive = true },
                    backgroundColor = colors.background,
                    contentColor = colors.text
                )
            }
        },
        containerColor = colors.background
    ) { paddingValues ->
        // ── Keep screen on while reading (if enabled) ───────────
        val screenView = LocalView.current
        DisposableEffect(settings.keepScreenOn) {
            if (settings.keepScreenOn) { screenView.keepScreenOn = true }
            onDispose { screenView.keepScreenOn = false }
        }

        // ── Volume key navigation (scroll mode) ────────────────
        // Collects volume key events from the Application flow.
        // In scroll mode, scrolls by ~80% of visible height per press.
        // In paged mode, PagedReaderContent handles it internally.
        if (settings.volumeKeyNavigation && settings.readingMode == ReadingMode.SCROLL) {
            val app = (screenView.context.applicationContext as? NovelReaderApplication)
            if (app != null) {
                LaunchedEffect(Unit) {
                    app.volumeKeyEvents.collect { event ->
                        val visibleHeight = listState.layoutInfo.viewportEndOffset -
                                listState.layoutInfo.viewportStartOffset
                        val scrollAmount = (visibleHeight * 0.8f)
                        when (event) {
                            VolumeKeyEvent.DOWN -> jumpBy(scrollAmount)
                            VolumeKeyEvent.UP -> jumpBy(-scrollAmount)
                        }
                    }
                }
            }
        }

        // ── Common wrapper Box ──────────────────────────────────
        // Both reading modes sit inside this Box so the TTS controls
        // and immersive mode overlay can float on top of either mode.
        // Bottom strip reserved for the status footer so it never overlaps text.
        val footerBand = if (comfort.statusFooter && isImmersive) 24.dp else 0.dp
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // ── Reading mode: scroll vs paged ───────────────────
            if (settings.readingMode == ReadingMode.PAGED) {
                // Paged mode — horizontal pages with swipe + tap-to-turn
                PagedReaderContent(
                    paragraphs = segments.first().paragraphs,
                    formatting = segments.first().formatting,
                    chapterTitle = segments.first().title,
                    onFootnoteClick = showNote,
                    settings = settings,
                    colors = colors,
                    savedParagraphIndex = chapter.savedParagraphIndex,
                    searchQuery = if (findActive) findQuery else "",
                    activeSearchParagraph = activeFindMatch?.paragraphIndex ?: -1,
                    activeSearchRange = activeFindMatch?.range,
                    searchJumpRequest = pagedFindRequest,
                    ttsManager = ttsManager,
                    ttsParagraph = if (ttsState == TTSState.PLAYING || ttsState == TTSState.PAUSED) currentTTSParagraph else -1,
                    onParagraphIndexChanged = { index ->
                        pagedParagraph = index
                        onSaveParagraphIndex(index)
                    },
                    onToggleImmersive = { isImmersive = !isImmersive },
                    onPreviousChapter = onPreviousChapter,
                    onNextChapter = onNextChapter,
                    canGoPrevious = canGoPrevious,
                    canGoNext = canGoNext,
                    endPage = if (shouldShowWhatNext(lastChapterActive, whatNextOver)) {
                        {
                            com.abhinavxt.novelforge.ui.components.WhatNextCard(
                                state = whatNext, onLoad = onLoadWhatNext, onOpenNovel = onOpenNovel,
                                onMore = { onOpenNovel(currentNovelId) },
                                textColor = colors.text, secondaryColor = colors.secondaryText
                            )
                        }
                    } else null,
                    modifier = Modifier
                        .padding(bottom = footerBand)
                        .fillMaxSize()
                        .then(
                            if (colors.isPaper) paperBackgroundModifier()
                            else Modifier.background(colors.background)
                        )
                        .readerEdgeGestures(
                            leftBrightness = comfort.leftEdgeBrightness,
                            rightFontSize = comfort.rightEdgeFontSize,
                            enabled = !findActive && !isTextSelectionActive,
                            activity = readerActivity,
                            fontSize = settings.fontSize,
                            onFontSizeCommit = { onUpdateSettings(settings.copy(fontSize = it)) },
                            onFeedback = { edgeFeedback = it },
                            gestureInsetLeft = gestureInsetLeft,
                            gestureInsetRight = gestureInsetRight
                        )
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .padding(bottom = footerBand)
                        .fillMaxSize()
                        .then(
                            if (colors.isPaper) paperBackgroundModifier()
                            else Modifier.background(colors.background)
                        )
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    if (swipeOffset < -100 && canGoNext) {
                                        onNextChapter()
                                    } else if (swipeOffset > 100 && canGoPrevious) {
                                        onPreviousChapter()
                                    }
                                    swipeOffset = 0f
                                },
                                onHorizontalDrag = { _, dragAmount ->
                                    swipeOffset += dragAmount
                                }
                            )
                        }
                        // ── Auto-scroll: tap-to-pause/resume ────────────
                        // Only active while auto-scroll is running. When idle,
                        // this pointerInput is a no-op and taps fall through
                        // to text selection / native behavior. The `key` is
                        // `isAutoScrollActive` so the gesture handler re-installs
                        // when the state flips (otherwise the captured value
                        // would go stale).
                        //
                        // NOTE: detectTapGestures consumes single taps. If you
                        // want a tap on a *paragraph* to still behave as a tap
                        // (e.g. for selection), the SelectionContainer inside
                        // BookmarkableParagraph handles long-press → selection,
                        // which fires on a different gesture path and isn't
                        // affected by this tap detector.
                        // Keyed on the tap-zone layout too, so changing it in
                        // Quick Settings re-installs the handler immediately.
                        .pointerInput(isAutoScrollActive, settings.tapZoneLayout) {
                            if (isAutoScrollActive) {
                                detectTapGestures(
                                    onTap = { autoScrollController.togglePause() }
                                )
                            } else {
                                // ── Tap zones (scroll mode) ─────────────
                                // Geometry comes from the user's
                                // TapZoneLayout — one resolver shared with
                                // paged mode. Buttons inside list items
                                // consume their own taps before this
                                // detector sees them, so this only fires on
                                // plain text / empty space. Long-press
                                // selection is a separate gesture path and
                                // is unaffected.
                                detectTapGestures(
                                    onTap = { offset ->
                                        // A tap anywhere while text is selected
                                        // clears the selection instead of acting
                                        // as a page-turn / menu tap. Fixes the
                                        // “selection only clears when tapping the
                                        // selected word itself” issue — each
                                        // paragraph has its own SelectionContainer,
                                        // so taps outside it never reached the
                                        // container holding the selection.
                                        if (isTextSelectionActive) {
                                            selectionKey++
                                            isTextSelectionActive = false
                                            return@detectTapGestures
                                        }
                                        val viewport = listState.layoutInfo.viewportEndOffset -
                                                listState.layoutInfo.viewportStartOffset
                                        val jump = viewport * 0.8f
                                        val action = settings.tapZoneLayout.resolve(
                                            xFrac = offset.x / size.width,
                                            yFrac = offset.y / size.height
                                        )
                                        when (action) {
                                            TapAction.BACK ->
                                                autoScrollScope.launch {
                                                    jumpBy(-jump)
                                                }
                                            TapAction.FORWARD ->
                                                autoScrollScope.launch {
                                                    jumpBy(jump)
                                                }
                                            TapAction.MENU -> isImmersive = !isImmersive
                                        }
                                    }
                                )
                            }
                        }
                        .readerEdgeGestures(
                            leftBrightness = comfort.leftEdgeBrightness,
                            rightFontSize = comfort.rightEdgeFontSize,
                            enabled = !findActive && !isTextSelectionActive,
                            activity = readerActivity,
                            fontSize = settings.fontSize,
                            onFontSizeCommit = { onUpdateSettings(settings.copy(fontSize = it)) },
                            onFeedback = { edgeFeedback = it },
                            gestureInsetLeft = gestureInsetLeft,
                            gestureInsetRight = gestureInsetRight
                        )
                        .padding(horizontal = settings.horizontalMargin.dp + com.abhinavxt.novelforge.ui.readerSideInsetDp(com.abhinavxt.novelforge.ui.currentWidthDp().toFloat()).dp, vertical = 8.dp)
                ) {
                    segments.forEachIndexed { segIdx, seg ->
                        // Each chapter, stitched ones too, opens with its own initial.
                        val dropCapAt = if (settings.dropCap) {
                            DropCap.paragraphIndex(seg.paragraphs, seg.title) { seg.formatting?.get(it)?.block }
                        } else null
                        // Divider before every stitched chapter
                        if (segIdx > 0) {
                            item(key = "divider_${seg.chapterId}") {
                                // Inside the divider item (not a new one) so the
                                // item index -> paragraph mapping stays unchanged.
                                if (reactionFor != null) {
                                    ChapterReactionRow(segments[segIdx - 1].chapterId, reactionFor, onReact, colors)
                                }
                                StitchChapterDivider(
                                    title = seg.title,
                                    number = seg.number,
                                    colors = colors
                                )
                            }
                        }

                        itemsIndexed(
                            items = seg.paragraphs,
                            key = { index, _ -> "${seg.chapterId}_$index" }
                        ) { index, paragraph ->
                            val isActiveSeg = seg.chapterId == activeSegmentId
                            val isCurrentParagraph = (ttsState == TTSState.PLAYING || ttsState == TTSState.PAUSED) &&
                                    isActiveSeg && index == currentTTSParagraph

                            // In-book find: the active match's range only
                            // applies to the paragraph that contains it.
                            val activeSearchRange = activeFindMatch?.let { m ->
                                if (seg.startIndex + index == m.globalIndex) m.range else null
                            }

                            BookmarkableParagraph(
                                paragraph = paragraph,
                                index = index,
                                format = seg.formatting?.get(index),
                                dropCap = index == dropCapAt,
                                bionic = settings.bionicReading,
                                shown = seg.shown?.getOrNull(index),
                                onNoteClick = showNote,
                                selectionKey = selectionKey,
                                isInLibrary = isInLibrary,
                                isCurrentTTSParagraph = isCurrentParagraph,
                                ttsManager = ttsManager,
                                colors = colors,
                                settings = settings,
                                searchQuery = if (findActive) findQuery else "",
                                activeSearchRange = activeSearchRange,
                                // Highlight overlays are loaded for the ACTIVE
                                // chapter; peeking segments render plain until
                                // the viewport crosses their divider.
                                highlights = if (isActiveSeg) {
                                    chapterHighlights.filter { it.paragraphIndex == index }
                                } else {
                                    emptyList()
                                },
                                onAddBookmark = { idx, text ->
                                    // Acting on a peeking segment makes it
                                    // active first, so the bookmark attaches
                                    // to the right chapter (the ViewModel's
                                    // switch is synchronous).
                                    if (seg.chapterId != activeSegmentId) {
                                        activeSegmentId = seg.chapterId
                                        onActiveChapterChanged(seg.chapterId)
                                    }
                                    onAddBookmark(idx, text)
                                    selectionKey++
                                },
                                onLookupWord = lookupWordAndClearSelection,
                                onAddPronunciation = { selectedText ->
                                    pronunciationWord = selectedText
                                    selectionKey++
                                },
                                onSelectionVisibilityChanged = { visible ->
                                    isTextSelectionActive = visible
                                },
                                onHighlight = { selectedText ->
                                    if (seg.chapterId != activeSegmentId) {
                                        activeSegmentId = seg.chapterId
                                        onActiveChapterChanged(seg.chapterId)
                                    }
                                    // Found in the text as shown, stored
                                    // against the text as kept.
                                    val shownStart = paragraph.indexOf(selectedText).coerceAtLeast(0)
                                    val shownEnd = (shownStart + selectedText.length).coerceAtMost(paragraph.length)
                                    val map = seg.shown?.getOrNull(index)
                                    onAddHighlight(
                                        index,
                                        map?.toOriginal(shownStart, isEnd = false) ?: shownStart,
                                        map?.toOriginal(shownEnd, isEnd = true) ?: shownEnd,
                                        selectedText
                                    )
                                    selectionKey++
                                },
                                onReplace = { selectedText ->
                                    replaceWord = selectedText
                                    selectionKey++
                                }
                            )
                        }
                    }

                    // ── Tail: what follows the last chapter in the window ──
                    when (stitchTail) {
                        StitchTailState.LOADING_MORE -> {
                            item(key = "stitch_loading") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 32.dp),
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp),
                                        color = colors.secondaryText,
                                        strokeWidth = 2.dp
                                    )
                                }
                            }
                        }
                        else -> {
                            // WINDOW_FULL / FAILED / END_OF_BOOK — classic
                            // end-of-chapter navigation, describing the LAST
                            // chapter in the window. With nothing stitched
                            // this is identical to the pre-Phase-5 behavior.
                            item {
                                Spacer(modifier = Modifier.height(16.dp))
                                HorizontalDivider(color = colors.secondaryText.copy(alpha = 0.3f))
                                Spacer(modifier = Modifier.height(24.dp))
                            }

                            item {
                                val lastSeg = segments.last()
                                if (reactionFor != null) {
                                    ChapterReactionRow(lastSeg.chapterId, reactionFor, onReact, colors)
                                    Spacer(modifier = Modifier.height(16.dp))
                                }
                                ChapterEndNavigation(
                                    chapter = chapter.copy(
                                        chapterId = lastSeg.chapterId,
                                        chapterTitle = lastSeg.title,
                                        chapterNumber = lastSeg.number,
                                        isLastChapter = stitchTail == StitchTailState.END_OF_BOOK,
                                        nextChapter = if (stitchTail == StitchTailState.END_OF_BOOK) {
                                            null
                                        } else {
                                            chapter.nextChapter
                                        }
                                    ),
                                    colors = colors,
                                    canGoPrevious = canGoPrevious,
                                    canGoNext = stitchTail != StitchTailState.END_OF_BOOK,
                                    onPreviousChapter = onPreviousChapter,
                                    onNextChapter = onNextChapter
                                )
                                if (shouldShowWhatNext(stitchTail == StitchTailState.END_OF_BOOK && lastChapterStitched, whatNextOver)) {
                                    Spacer(modifier = Modifier.height(16.dp))
                                    com.abhinavxt.novelforge.ui.components.WhatNextCard(
                                        state = whatNext, onLoad = onLoadWhatNext, onOpenNovel = onOpenNovel,
                                        onMore = { onOpenNovel(currentNovelId) },
                                        textColor = colors.text, secondaryColor = colors.secondaryText
                                    )
                                }
                                Spacer(modifier = Modifier.height(120.dp))
                            }
                        }
                    }
                }
            } // end reading mode if/else

            // ── Warm light: amber multiply over the text area only ──
            val warmOn = !eink && when (comfort.nightLight) {
                NightLightMode.OFF -> false
                NightLightMode.ON -> true
                NightLightMode.SCHEDULED -> NightLightSchedule.isActive(
                    nowMinutes, comfort.nightLightStartMinutes, comfort.nightLightEndMinutes
                )
            }
            if (warmOn) {
                val warm = NightLightSchedule.warmColor(comfort.nightLightStrength)
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    drawRect(warm, blendMode = androidx.compose.ui.graphics.BlendMode.Multiply)
                }
            }

            // Opaque band under the footer and progress line, in the reader background colour.
            if (footerBand > 0.dp) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(footerBand).background(colors.background))
            }

            // ── Progress line (2dp, bottom of the text area) ────────
            if (comfort.progressLine != ProgressLineMode.OFF) {
                val lineColor = MaterialTheme.colorScheme.primary
                androidx.compose.foundation.Canvas(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp)
                        .semantics { contentDescription = "Reading progress"; progressBarRangeInfo = ProgressBarRangeInfo(lineFraction, 0f..1f) }
                ) {
                    drawRect(lineColor.copy(alpha = 0.12f))
                    drawRect(lineColor.copy(alpha = 0.55f), size = androidx.compose.ui.geometry.Size(size.width * lineFraction, size.height))
                    lineTicks.forEach { t ->
                        drawRect(lineColor.copy(alpha = 0.8f), topLeft = androidx.compose.ui.geometry.Offset(size.width * t, 0f),
                            size = androidx.compose.ui.geometry.Size(1.dp.toPx(), size.height))
                    }
                }
            }

            // ── Status footer: only while the bars are hidden ───────
            if (comfort.statusFooter && isImmersive) {
                StatusFooter(
                    percent = (chapterFraction * 100).roundToInt(),
                    minutesLeft = dynamicMinutesLeft,
                    showTimeBattery = comfort.footerTimeBattery,
                    color = colors.secondaryText,
                    background = Color.Transparent,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)
                )
            }

            // ── Reading ruler: draw-only band (touches pass through); only the right-edge handle moves it ──
            if (comfort.readingRuler) {
                val rulerDensity = androidx.compose.ui.platform.LocalDensity.current
                val bandPx = with(rulerDensity) { (settings.fontSize * settings.lineSpacing * 2f).sp.toPx() }
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                    val areaPx = with(rulerDensity) { maxHeight.toPx() }
                    var position by remember { mutableStateOf(comfort.rulerPosition) }
                    val topPx = (position * areaPx).coerceAtMost((areaPx - bandPx).coerceAtLeast(0f))
                    fun saveRuler() { comfort = comfort.copy(rulerPosition = position); comfortPrefs.save(comfort) }
                    fun moveBand(dir: Int): Boolean {
                        position = rulerPositionAfterDrag(position, dir * bandPx, areaPx, bandPx); saveRuler(); return true
                    }
                    val bandDp = with(rulerDensity) { bandPx.toDp() }
                    Box(
                        Modifier
                            .offset { androidx.compose.ui.unit.IntOffset(0, topPx.roundToInt()) }
                            .fillMaxWidth()
                            .height(bandDp)
                            .background(colors.text.copy(alpha = 0.10f))
                            .clearAndSetSemantics { }
                    )
                    Box(
                        Modifier
                            .offset { androidx.compose.ui.unit.IntOffset(0, topPx.roundToInt()) }
                            .align(Alignment.TopEnd)
                            .width(48.dp)
                            .height(maxOf(bandDp, 48.dp))
                            .pointerInput(areaPx, bandPx) {
                                detectVerticalDragGestures(
                                    onDragEnd = { saveRuler() },
                                    onDragCancel = { saveRuler() }
                                ) { change, dy ->
                                    change.consume()
                                    position = rulerPositionAfterDrag(position, dy, areaPx, bandPx)
                                }
                            }
                            .semantics {
                                contentDescription = "Reading ruler"
                                customActions = listOf(
                                    CustomAccessibilityAction("Move up") { moveBand(-1) },
                                    CustomAccessibilityAction("Move down") { moveBand(1) }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier
                                .width(6.dp)
                                .height(28.dp)
                                .background(colors.text.copy(alpha = 0.45f), RoundedCornerShape(3.dp))
                        )
                    }
                }
            }

            // ── Edge gesture feedback pill (no animation: e-ink safe) ──
            edgeFeedback?.let { label ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Black.copy(alpha = 0.7f),
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Text(label, color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                }
            }

            // ── Immersive mode: "tap to exit" pill at top ───────
            // Visible in BOTH scroll and paged modes. A hint, not a fixture:
            // it sat over the first line for as long as full screen was on.
            var showImmersiveHint by remember { mutableStateOf(false) }
            LaunchedEffect(isImmersive) {
                showImmersiveHint = isImmersive
                if (isImmersive) {
                    delay(3_000)
                    showImmersiveHint = false
                }
            }
            if (isImmersive && showImmersiveHint) {
                Surface(
                    onClick = { isImmersive = false },
                    color = colors.text.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 2.dp)
                ) {
                    Text(
                        text = "tap to show bars",
                        color = colors.text.copy(alpha = 0.5f),
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }
            }

            // ── TTS controls — visible in BOTH modes ────────────
            AnimatedVisibility(
                visible = showTTSControls,
                enter = slideInVertically(initialOffsetY = { it }),
                exit = slideOutVertically(targetOffsetY = { it }),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                TTSControlsPanel(
                    ttsManager = ttsManager,
                    ttsState = ttsState,
                    currentSentence = currentSentence,
                    ttsSettings = ttsSettings,
                    chapterContent = activeSegment.content,
                    novelTitle = chapter.novelTitle,
                    chapterTitle = activeSegment.title,
                    novelCoverUrl = chapter.novelCoverUrl,
                    novelId = novelId,
                    chapterId = activeSegment.chapterId,
                    chapterNumber = activeSegment.number,
                    canGoNext = canGoNext,
                    startFromParagraph = if (settings.readingMode == ReadingMode.SCROLL) {
                        (listState.firstVisibleItemIndex - activeSegment.startIndex)
                            .coerceIn(0, (activeSegment.paragraphs.size - 1).coerceAtLeast(0))
                    } else 0,
                    onNextChapter = onNextChapter,
                    onNextChapterWithRetry = onNextChapterWithRetry,
                    onShowModelDownload = onShowModelDownload,
                    onClose = {
                        ttsManager.stop()
                        onToggleTTSControls()
                    }
                )
            }
        } // end common wrapper Box

    }

    // Dictionary bottom sheet — shown when user taps "Define" on selected text
    DictionaryBottomSheet(
        dictionaryState = dictionaryState,
        codexHit = codexHit,
        onOpenCodex = onOpenCodex?.let { open -> { name: String -> onDismissDictionary(); open(name) } },
        wordSaved = wordSaved,
        onToggleSaveWord = onToggleSaveWord,
        onDismiss = onDismissDictionary
    )

    // Add-pronunciation dialog — shown when user taps "Pronounce" on selected text
    pronunciationWord?.let { selectedWord ->
        AddPronunciationDialog(
            initialWord = selectedWord,
            onSave = { word, replacement ->
                onSavePronunciation(word, replacement)
                pronunciationWord = null
                snackbarScope.launch {
                    snackbarHostState.showSnackbar("Added to pronunciation dictionary")
                }
            },
            onDismiss = { pronunciationWord = null }
        )
    }

    // Add-replacement dialog — shown when user taps "Replace" on selected text
    replaceWord?.let { selected ->
        val existing = TextReplacementManager.ruleShowing(replacementRules, selected)
        TextReplacementDialog(
            title = if (existing != null) "Edit replacement" else "Replace",
            initialFind = existing?.find ?: selected,
            initialReplace = existing?.replace.orEmpty(),
            initialThisBookOnly = existing == null || existing.novelId != null,
            onSave = { find, replace, thisBookOnly ->
                onSaveReplacement(existing?.id, if (thisBookOnly) novelId else null, find, replace)
                replaceWord = null
            },
            onDismiss = { replaceWord = null }
        )
    }

    // Footnote popup — opened by tapping a note reference in either mode
    openNote?.let { note ->
        FootnoteDialog(
            note = note,
            textColor = colors.text,
            containerColor = colors.background,
            fontSize = settings.fontSize,
            onDismiss = { openNote = null }
        )
    }
}

/**
 * A paragraph of text that supports native text selection.
 * The selection toolbar shows: Copy, Define, Highlight, and Bookmark (if in library).
 * "Define" looks up the selected word in the dictionary.
 * "Highlight" saves the selected text as a colored highlight.
 * "Bookmark" saves the paragraph as a bookmark.
 */
@Composable
private fun BookmarkableParagraph(
    paragraph: String,
    index: Int,
    format: ParagraphFormat? = null,
    /** This paragraph opens its chapter with a drop cap. */
    dropCap: Boolean = false,
    /** Bionic reading: word starts drawn bold. */
    bionic: Boolean = false,
    /** How [paragraph] (as shown) maps to the stored text; null when unchanged. */
    shown: TextReplacements.Mapped? = null,
    onNoteClick: ((Footnote) -> Unit)? = null,
    selectionKey: Int,
    isInLibrary: Boolean,
    isCurrentTTSParagraph: Boolean,
    ttsManager: TTSManager,
    colors: ThemeColors,
    settings: ReaderSettings,
    searchQuery: String = "",
    activeSearchRange: IntRange? = null,
    highlights: List<HighlightEntity> = emptyList(),
    onAddBookmark: (Int, String) -> Unit,
    onLookupWord: (String) -> Unit,
    onAddPronunciation: (String) -> Unit = {},
    onSelectionVisibilityChanged: (Boolean) -> Unit = {},
    onHighlight: (String) -> Unit = {},
    onReplace: (String) -> Unit = {}
) {
    val view = LocalView.current
    val eink = com.abhinavxt.novelforge.ui.theme.LocalEinkMode.current

    val textToolbar = remember(view, index, isInLibrary) {
        ReaderTextToolbar(
            view = view,
            onDefineRequested = { selectedText -> onLookupWord(selectedText) },
            onPronounceRequested = { selectedText -> onAddPronunciation(selectedText) },
            onBookmarkRequested = if (isInLibrary) {
                { onAddBookmark(index, paragraph) }
            } else null,
            onHighlightRequested = if (isInLibrary) {
                { selectedText -> onHighlight(selectedText) }
            } else null,
            onReplaceRequested = { selectedText -> onReplace(selectedText) },
            onVisibilityChanged = onSelectionVisibilityChanged
        )
    }

    Column(Modifier.fillMaxWidth()) {
        // Pictures sit outside the selectable text: they can't be copied,
        // and a long-press on one shouldn't start a selection.
        format?.imagesBefore?.forEach { image ->
            BookImage(image, Modifier.padding(bottom = IMAGE_SPACING))
        }

        // A paragraph a replacement emptied (a site watermark, say) takes
        // no space; its item stays so paragraph indexes still line up.
        if (paragraph.isNotBlank()) CompositionLocalProvider(LocalTextToolbar provides textToolbar) {
            key(selectionKey) {
                SelectionContainer {
                    // In-book find occurrences for this paragraph.
                    // remember-ed: the scan reruns only when the text
                    // or query changes, not on every recomposition.
                    val searchRanges = remember(paragraph, searchQuery) {
                        MatchHighlight.findOccurrences(paragraph, searchQuery)
                    }
                    val ttsSentence = if (isCurrentTTSParagraph) {
                        ttsManager.currentSentenceInParagraph.collectAsState().value
                    } else -1
                    val ttsWord = if (isCurrentTTSParagraph) ttsManager.currentWordRange.collectAsState().value else null
                    val wordColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)

                    // One AnnotatedString, layered bottom to top: the
                    // book's own formatting, the TTS sentence, highlights,
                    // then search matches, so a find match stays visible
                    // inside a highlight. The text itself is never changed.
                    val noteColor = MaterialTheme.colorScheme.primary
                    val dropCapColor = if (eink) Color.Black else colors.text
                    val bionicRanges = remember(paragraph, bionic) {
                        if (bionic) BionicReading.ranges(paragraph) else emptyList()
                    }
                    val backgrounds = RangeBackgrounds(drawn = dropCap)
                    val annotatedText = buildAnnotatedString {
                        append(paragraph)
                        addBookFormatting(format, noteColor, onNoteClick)
                        if (bionic) with(BionicReading) { add(bionicRanges) }
                        if (dropCap) with(DropCap) { add(paragraph, dropCapColor) }
                        // TTS sentences and highlights point into the
                        // stored text; move them onto what's shown.
                        val stored = shown?.original ?: paragraph
                        fun onScreen(start: Int, end: Int): IntRange? =
                            if (shown == null) (start until end).takeIf { start < end }
                            else shown.rangeToDisplay(start, end)
                        sentenceRange(stored, ttsSentence)?.let { r ->
                            onScreen(r.first, r.last + 1)?.let { d ->
                                with(backgrounds) { add(d.first, d.last + 1, colors.text.copy(alpha = 0.15f)) }
                            }
                        }
                        // The word being spoken, on top of its sentence (style only).
                        ttsWord?.let { w ->
                            val ws = w.first.coerceIn(0, stored.length)
                            val we = (w.last + 1).coerceIn(ws, stored.length)
                            onScreen(ws, we)?.let { d ->
                                with(backgrounds) { add(d.first, d.last + 1, wordColor) }
                            }
                        }
                        highlights.forEach { hl ->
                            val s = hl.startOffset.coerceIn(0, stored.length)
                            val e = hl.endOffset.coerceIn(s, stored.length)
                            onScreen(s, e)?.let { d ->
                                with(backgrounds) { add(d.first, d.last + 1, getHighlightColor(hl.color)) }
                            }
                        }
                        with(MatchHighlight) {
                            addSearchSpans(
                                ranges = searchRanges,
                                activeRange = activeSearchRange,
                                textColor = colors.text,
                                backgroundColor = colors.background,
                                backgrounds = backgrounds
                            )
                        }
                    }
                    val block = format?.block
                    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
                    Text(
                        text = annotatedText,
                        color = colors.text,
                        style = settings.textStyle().forBlock(block),
                        onTextLayout = { textLayout = it },
                        modifier = Modifier.rangeBackgrounds(textLayout, backgrounds.pending).padding(
                            start = if (block == BlockStyle.QUOTE) QUOTE_INDENT_DP.dp else 0.dp,
                            bottom = settings.paragraphSpacing.dp
                        )
                    )
                }
            }
        }

        format?.imagesAfter?.forEach { image ->
            BookImage(image, Modifier.padding(bottom = IMAGE_SPACING))
        }
    }
}

/**
 * Custom TextToolbar that adds "Define", "Highlight", and optionally "Bookmark"
 * actions alongside the standard "Copy" in the floating text selection menu.
 */
private class ReaderTextToolbar(
    private val view: View,
    private val onDefineRequested: (String) -> Unit,
    private val onPronounceRequested: ((String) -> Unit)? = null,
    private val onBookmarkRequested: (() -> Unit)?,
    private val onHighlightRequested: ((String) -> Unit)? = null,
    private val onReplaceRequested: ((String) -> Unit)? = null,
    /** Reports whether the selection toolbar is visible — lets the reader
     *  treat the next tap as “clear selection” instead of a tap-zone action. */
    private val onVisibilityChanged: (Boolean) -> Unit = {}
) : TextToolbar {

    private var actionMode: ActionMode? = null

    override val status: TextToolbarStatus
        get() = if (actionMode != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?
    ) {
        val callback = object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                if (onCopyRequested != null) {
                    menu.add(0, MENU_COPY, 0, "Copy")
                }
                menu.add(0, MENU_DEFINE, 1, "Define")
                if (onPronounceRequested != null) {
                    menu.add(0, MENU_PRONOUNCE, 2, "Pronounce")
                }
                if (onHighlightRequested != null) {
                    menu.add(0, MENU_HIGHLIGHT, 3, "Highlight")
                }
                if (onBookmarkRequested != null) {
                    menu.add(0, MENU_BOOKMARK, 4, "Bookmark")
                }
                if (onReplaceRequested != null) {
                    menu.add(0, MENU_REPLACE, 5, "Replace")
                }
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                when (item.itemId) {
                    MENU_COPY -> {
                        onCopyRequested?.invoke()
                    }
                    MENU_DEFINE -> {
                        // Copy text to clipboard first, then read it for lookup
                        onCopyRequested?.invoke()
                        val clipboard = view.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val selectedText = clipboard.primaryClip
                            ?.getItemAt(0)?.text?.toString()?.trim() ?: ""
                        if (selectedText.isNotBlank()) {
                            onDefineRequested(selectedText)
                        }
                    }
                    MENU_PRONOUNCE -> {
                        // Same clipboard round-trip as Define: copy the
                        // selection, read it back, hand it to the dialog.
                        onCopyRequested?.invoke()
                        val clipboard = view.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val selectedText = clipboard.primaryClip
                            ?.getItemAt(0)?.text?.toString()?.trim() ?: ""
                        if (selectedText.isNotBlank()) {
                            onPronounceRequested?.invoke(selectedText)
                        }
                    }
                    MENU_HIGHLIGHT -> {
                        // Copy text to clipboard, then pass it to the highlight handler
                        onCopyRequested?.invoke()
                        val clipboard = view.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val selectedText = clipboard.primaryClip
                            ?.getItemAt(0)?.text?.toString()?.trim() ?: ""
                        if (selectedText.isNotBlank()) {
                            onHighlightRequested?.invoke(selectedText)
                        }
                    }
                    MENU_BOOKMARK -> {
                        onBookmarkRequested?.invoke()
                    }
                    MENU_REPLACE -> {
                        // Same clipboard round-trip as Define.
                        onCopyRequested?.invoke()
                        val clipboard = view.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val selectedText = clipboard.primaryClip
                            ?.getItemAt(0)?.text?.toString()?.trim() ?: ""
                        if (selectedText.isNotBlank()) {
                            onReplaceRequested?.invoke(selectedText)
                        }
                    }
                }
                mode.finish()
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) {
                actionMode = null
                onVisibilityChanged(false)
            }

            override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) {
                outRect.set(
                    rect.left.toInt(),
                    rect.top.toInt(),
                    rect.right.toInt(),
                    rect.bottom.toInt()
                )
            }
        }

        actionMode?.finish()
        actionMode = view.startActionMode(callback, ActionMode.TYPE_FLOATING)
        onVisibilityChanged(true)
    }

    override fun hide() {
        actionMode?.finish()
        actionMode = null
        onVisibilityChanged(false)
    }

    companion object {
        private const val MENU_COPY = 1
        private const val MENU_DEFINE = 2
        private const val MENU_HIGHLIGHT = 3
        private const val MENU_BOOKMARK = 4
        private const val MENU_PRONOUNCE = 5
        private const val MENU_REPLACE = 6
    }
}

/**
 * Dialog for adding a selected word to the pronunciation dictionary.
 * The word is prefilled from the selection; the user types how it
 * should be spoken. Mirrors PronunciationEntryDialog on the
 * Pronunciation settings screen.
 */
@Composable
private fun AddPronunciationDialog(
    initialWord: String,
    onSave: (word: String, replacement: String) -> Unit,
    onDismiss: () -> Unit
) {
    var word by remember { mutableStateOf(initialWord) }
    var replacement by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Pronunciation") },
        text = {
            Column {
                OutlinedTextField(
                    value = word,
                    onValueChange = { word = it },
                    label = { Text("Word (as written)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = replacement,
                    onValueChange = { replacement = it },
                    label = { Text("Speak as") },
                    placeholder = { Text("e.g. shoo-lan") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(word, replacement) },
                enabled = word.isNotBlank() && replacement.isNotBlank()
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** What the codex knows about the selected name, shown above its definition. Spoiler-safe: only where it first appeared. */
@Composable
private fun CodexCard(entry: CodexNameEntity, onOpenCodex: ((String) -> Unit)?) {
    Card(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "In this book · " + NameExtractor.classify(entry.name, entry.speechHits).label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Text(entry.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                text = "First appears in chapter ${entry.firstChapterNumber}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (onOpenCodex != null) {
                TextButton(onClick = { onOpenCodex(entry.name) }, contentPadding = PaddingValues(0.dp)) { Text("Open in codex") }
            }
        }
    }
}

/**
 * Bottom sheet that displays dictionary definitions for a selected word.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DictionaryBottomSheet(
    dictionaryState: DictionaryState,
    codexHit: CodexNameEntity?,
    onOpenCodex: ((String) -> Unit)?,
    wordSaved: Boolean,
    onToggleSaveWord: () -> Unit,
    onDismiss: () -> Unit
) {
    if (dictionaryState is DictionaryState.Idle) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp)
        ) {
            codexHit?.let { CodexCard(it, onOpenCodex) }
            when (dictionaryState) {
                is DictionaryState.Loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }

                is DictionaryState.NotFound -> {
                    Text(
                        text = dictionaryState.word,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "No definition found for this word.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                is DictionaryState.Error -> {
                    Text(
                        text = "Dictionary Error",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = dictionaryState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                is DictionaryState.Success -> {
                    val result = dictionaryState.result

                    // Word + phonetic
                    Text(
                        text = result.word,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    if (result.phonetic != null) {
                        Text(
                            text = result.phonetic,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    if (result.language != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = result.language,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }

                    TextButton(onClick = onToggleSaveWord, contentPadding = PaddingValues(0.dp)) {
                        Icon(
                            if (wordSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (wordSaved) "Saved to vocabulary" else "Save word")
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Definitions grouped by part of speech
                    var lastPartOfSpeech = ""
                    result.definitions.forEach { def ->
                        if (def.partOfSpeech != lastPartOfSpeech) {
                            if (lastPartOfSpeech.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(12.dp))
                            }
                            Text(
                                text = def.partOfSpeech,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            lastPartOfSpeech = def.partOfSpeech
                        }

                        Row(modifier = Modifier.padding(start = 8.dp, bottom = 6.dp)) {
                            Text(
                                text = "•  ",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Column {
                                Text(
                                    text = def.definition,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                if (def.example != null) {
                                    Text(
                                        text = "\"${def.example}\"",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                is DictionaryState.Idle -> { /* won't reach here */ }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────
// Phase 5: infinite-scroll (stitching) support types
// ─────────────────────────────────────────────────────────────────

private val whitespaceRegex = Regex("\\s+")

/**
 * One chapter's slice of the stitched LazyColumn. startIndex is where
 * this segment's FIRST PARAGRAPH sits in the global item index space
 * (dividers between chapters occupy one index each).
 */
internal data class ReaderSegment(
    val chapterId: String,
    val title: String,
    val number: Int,
    val paragraphs: List<String>,
    val content: String,
    val startIndex: Int,
    val formatting: ReaderFormatting? = null,
    /** Per paragraph, how the shown text maps to the stored text; null when nothing was replaced. */
    val shown: List<TextReplacements.Mapped>? = null
)

/**
 * Divider rendered between stitched chapters — a quiet visual seam
 * marking where one chapter ends and the next begins.
 */
@Composable
private fun StitchChapterDivider(
    title: String,
    number: Int,
    colors: ThemeColors
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        HorizontalDivider(color = colors.secondaryText.copy(alpha = 0.3f))
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = "Chapter $number",
            color = colors.secondaryText,
            fontSize = 12.sp
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = title,
            color = colors.text,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(20.dp))
        HorizontalDivider(color = colors.secondaryText.copy(alpha = 0.3f))
    }
}
private fun minutesOfDay(): Int {
    val c = java.util.Calendar.getInstance()
    return c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
}


/** Own composable so the minute tick and battery reads recompose only the footer, not the whole reader. */
@Composable
private fun StatusFooter(
    percent: Int, minutesLeft: Int?, showTimeBattery: Boolean,
    color: Color, background: Color, modifier: Modifier
) {
    val ctx = LocalContext.current
    var clock by remember { mutableStateOf<String?>(null) }
    var battery by remember { mutableStateOf<Int?>(null) }
    if (showTimeBattery) {
        LaunchedEffect(Unit) {
            while (true) {
                clock = android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date())
                val i = ctx.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
                val level = i?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = i?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1) ?: -1
                battery = if (level >= 0 && scale > 0) level * 100 / scale else null
                delay(60_000L - System.currentTimeMillis() % 60_000L) // next minute boundary
            }
        }
    }
    Text(
        text = statusFooterText(percent, minutesLeft, clock.takeIf { showTimeBattery }, battery.takeIf { showTimeBattery }),
        color = color,
        fontSize = 11.sp,
        modifier = modifier.background(background).padding(horizontal = 6.dp)
    )
}
