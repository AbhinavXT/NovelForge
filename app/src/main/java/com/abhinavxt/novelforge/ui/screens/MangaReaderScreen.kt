package com.abhinavxt.novelforge.ui.screens

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import com.abhinavxt.novelforge.data.manga.volumeKeyForward
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.key
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.abhinavxt.novelforge.data.manga.PagePart
import com.abhinavxt.novelforge.data.manga.PageRegion
import com.abhinavxt.novelforge.data.manga.Spread
import com.abhinavxt.novelforge.data.manga.buildSplitUnits
import com.abhinavxt.novelforge.data.manga.isSecondHalfOffset
import com.abhinavxt.novelforge.data.manga.regionFor
import com.abhinavxt.novelforge.data.manga.unitIndexOf
import com.abhinavxt.novelforge.data.manga.unitOffset
import com.abhinavxt.novelforge.data.manga.MangaSeriesView
import com.abhinavxt.novelforge.data.manga.effectiveView
import com.abhinavxt.novelforge.data.manga.routeViewEdit
import com.abhinavxt.novelforge.data.manga.edgeSwipeTarget
import com.abhinavxt.novelforge.data.manga.mangaBrightness
import com.abhinavxt.novelforge.data.manga.mangaColorMatrix
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.ui.text.style.TextAlign
import com.abhinavxt.novelforge.data.manga.ChapterTransition
import com.abhinavxt.novelforge.data.manga.TransitionSide
import com.abhinavxt.novelforge.data.manga.PageKey
import com.abhinavxt.novelforge.data.manga.StripCard
import com.abhinavxt.novelforge.data.manga.StripCardKind
import com.abhinavxt.novelforge.data.manga.StripSegment
import com.abhinavxt.novelforge.data.manga.flatIndexOf
import com.abhinavxt.novelforge.data.manga.buildStripSlots
import com.abhinavxt.novelforge.data.manga.chapterTransition
import com.abhinavxt.novelforge.data.manga.firstSlotOfPages
import com.abhinavxt.novelforge.data.manga.fitWidthDecodeSize
import com.abhinavxt.novelforge.data.manga.ScrollTapAction
import com.abhinavxt.novelforge.data.manga.scrollTapAction
import com.abhinavxt.novelforge.data.manga.scrollTapDistance
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import com.abhinavxt.novelforge.data.manga.fitWidthOverflows
import com.abhinavxt.novelforge.data.manga.pageForSlot
import com.abhinavxt.novelforge.data.manga.pagerPageCount
import com.abhinavxt.novelforge.data.manga.pagerPageOfSpread
import com.abhinavxt.novelforge.data.manga.pagerSlot
import com.abhinavxt.novelforge.data.manga.shouldReapplyOffset
import com.abhinavxt.novelforge.ui.components.ContentsSheet
import com.abhinavxt.novelforge.ui.viewmodel.ReaderContents
import com.abhinavxt.novelforge.data.manga.buildSpreads
import com.abhinavxt.novelforge.data.manga.effectiveMangaMode
import com.abhinavxt.novelforge.data.manga.spreadIndexOf
import com.abhinavxt.novelforge.ui.components.MangaZoomState
import com.abhinavxt.novelforge.ui.components.PanelFraming
import com.abhinavxt.novelforge.ui.components.panelFraming
import com.abhinavxt.novelforge.data.manga.PanelCache
import com.abhinavxt.novelforge.data.manga.PanelRect
import com.abhinavxt.novelforge.data.manga.nextPanelIndex
import com.abhinavxt.novelforge.data.manga.panelsInRegion
import com.abhinavxt.novelforge.ui.theme.LocalEinkMode
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import com.abhinavxt.novelforge.ui.components.WEBTOON_MIN_ZOOM
import com.abhinavxt.novelforge.ui.components.mangaZoomGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.key
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.composed
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.derivedStateOf
import com.abhinavxt.novelforge.data.manga.deferredTapActs
import com.abhinavxt.novelforge.data.manga.doubleTapActs
import com.abhinavxt.novelforge.data.manga.spreadFits
import com.abhinavxt.novelforge.data.manga.tapActsImmediately
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.collectAsState
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Size
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.VolumeKeyEvent
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.manga.MangaPageRef
import com.abhinavxt.novelforge.data.manga.PageLoad
import com.abhinavxt.novelforge.data.manga.MangaPreferences
import com.abhinavxt.novelforge.data.manga.MangaOrientation
import com.abhinavxt.novelforge.data.manga.MangaScale
import com.abhinavxt.novelforge.data.manga.MangaViewSettings
import com.abhinavxt.novelforge.data.manga.mangaBackgroundColor
import com.abhinavxt.novelforge.data.manga.mangaOrientationFlag
import androidx.compose.ui.graphics.luminance
import com.abhinavxt.novelforge.data.manga.MangaReaderMode
import com.abhinavxt.novelforge.data.manga.MangaTap
import com.abhinavxt.novelforge.data.manga.SliceRange
import com.abhinavxt.novelforge.data.manga.alignPairRegions
import com.abhinavxt.novelforge.data.manga.computeSlices
import com.abhinavxt.novelforge.data.manga.needsPositionCorrection
import com.abhinavxt.novelforge.data.manga.webtoonSavedOffset
import com.abhinavxt.novelforge.data.manga.webtoonStartOffset
import com.abhinavxt.novelforge.data.manga.mangaPageFile
import com.abhinavxt.novelforge.data.manga.mangaTapAction
import com.abhinavxt.novelforge.data.manga.offsetForSlice
import com.abhinavxt.novelforge.data.manga.sliceDisplayHeight
import com.abhinavxt.novelforge.data.manga.webtoonScrollTarget
import com.abhinavxt.novelforge.data.model.ReaderSettings
import com.abhinavxt.novelforge.ui.components.PageSlice
import com.abhinavxt.novelforge.ui.viewmodel.MangaPosition
import com.abhinavxt.novelforge.ui.viewmodel.MangaReaderUiState
import com.abhinavxt.novelforge.ui.viewmodel.MangaReaderViewModel
import androidx.compose.foundation.layout.navigationBarsPadding
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val WEBTOON_PRELOAD = 3
private const val PAGED_PRELOAD = 1

/** Reader for image-only books (manga, manhwa, webtoons). Reads manga_pages rows and files on disk. */
@Composable
fun MangaReaderScreen(
    novelId: String,
    chapterId: String,
    targetPage: Int,
    repository: NovelRepository,
    statsTracker: ReadingStatsTracker?,
    onBackClick: () -> Unit,
    downloadManager: com.abhinavxt.novelforge.data.DownloadManager? = null,
    onOpenNovel: ((novelId: String) -> Unit)? = null
) {
    val context = LocalContext.current
    val preferences = remember { MangaPreferences(context) }
    val viewModel: MangaReaderViewModel = viewModel(
        factory = MangaReaderViewModel.provideFactory(
            novelId, chapterId, targetPage, repository, statsTracker, preferences,
            androidx.compose.runtime.remember(context) { com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader(context) }, downloadManager,
            { com.abhinavxt.novelforge.util.isUnmeteredNetwork(context) },
            (context.applicationContext as? com.abhinavxt.novelforge.NovelReaderApplication)?.networkMonitor?.isOnline,
            com.abhinavxt.novelforge.data.ChapterSortPrefs(context).groupPrefs(novelId),
            context.applicationContext
        )
    )
    val state by viewModel.state.collectAsState()
    val settings by viewModel.settings.collectAsState()

    var global by remember { mutableStateOf(preferences.view) }
    var series by remember(novelId) { mutableStateOf(preferences.seriesView(novelId)) }
    val view = effectiveView(global, series)
    // `running` is saved so a rotation keeps auto-scroll going.
    val newAuto = { running: Boolean ->
        MangaAutoScrollState(preferences.autoScrollLevel, preferences.autoScrollAdvance,
            { preferences.autoScrollLevel = it }, { preferences.autoScrollAdvance = it }, running)
    }
    val auto = androidx.compose.runtime.saveable.rememberSaveable(
        saver = androidx.compose.runtime.saveable.Saver<MangaAutoScrollState, Boolean>(save = { it.running }, restore = { newAuto(it) })
    ) { newAuto(false) }
    var autoEnabled by remember { mutableStateOf(preferences.autoScrollEnabled) }
    var tapHintKey by remember { mutableStateOf(preferences.tapHintKey) }
    LaunchedEffect(settings.tapZoneLayout) {
        if (preferences.adoptLegacyTapOff(settings.tapZoneLayout == com.abhinavxt.novelforge.data.model.TapZoneLayout.DISABLED)) {
            global = preferences.view
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.notices.collect { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
    }
    var orientation by remember(novelId) { mutableStateOf(preferences.orientationFor(novelId)) }
    val eink = com.abhinavxt.novelforge.ui.theme.LocalEinkMode.current
    val bg = mangaBackgroundColor(view.background, eink, MaterialTheme.colorScheme.background)
    val fg = if (bg.luminance() > 0.5f) Color.Black else Color.White
    Box(Modifier.fillMaxSize().background(bg)) {
        when (val s = state) {
            MangaReaderUiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is MangaReaderUiState.Downloading -> Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (s.total > 0) {
                    LinearProgressIndicator(progress = { s.done / s.total.toFloat() }, modifier = Modifier.width(200.dp))
                } else {
                    CircularProgressIndicator()
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    if (s.total > 0) "Downloading page ${minOf(s.done + 1, s.total)} of ${s.total}" else "Opening chapter…",
                    color = fg
                )
            }
            is MangaReaderUiState.Error -> Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(s.message, color = fg)
                if (s.canRetry) TextButton(onClick = viewModel::retry) { Text("Retry") }
                TextButton(onClick = onBackClick) { Text("Go back") }
            }
            is MangaReaderUiState.Ready -> {
                val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                val hostActivity = androidx.activity.compose.LocalActivity.current
                DisposableEffect(lifecycleOwner) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        when (event) {
                            // A rotation stops the activity too; only real backgrounding ends auto-scroll.
                            androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                                auto.dispatch(AutoEvent.Stopped(hostActivity?.isChangingConfigurations == true)); viewModel.flush()
                            }
                            androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> auto.dispatch(AutoEvent.LifecyclePaused)
                            androidx.lifecycle.Lifecycle.Event.ON_RESUME -> auto.dispatch(AutoEvent.LifecycleResumed)
                            else -> {}
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                key(s.chapterId) {
                MangaReaderContent(
                novelId = novelId,
                state = s,
                auto = auto,
                autoEnabled = autoEnabled,
                onAutoEnabled = { autoEnabled = it; preferences.autoScrollEnabled = it; if (!it) auto.stop() },
                settings = settings,
                vs = view,
                tapHintSeen = tapHintKey,
                onTapHintSeen = { tapHintKey = it; preferences.tapHintKey = it },
                orientation = orientation,
                onView = { edited ->
                    val (g, sv) = routeViewEdit(edited, global, series != null)
                    global = g; preferences.view = g
                    if (sv != null) { series = sv; preferences.setSeriesView(novelId, sv) }
                },
                seriesActive = series != null,
                onSeriesActive = { on ->
                    if (on) MangaSeriesView.of(view).let { series = it; preferences.setSeriesView(novelId, it) }
                    else { series = null; preferences.clearSeriesView(novelId) }
                },
                onOrientation = { orientation = it; preferences.setOrientation(novelId, it) },
                onPosition = { ref, idx, off, end, tail ->
                    // A remote strip reports by chapter and page: unloading earlier chapters shifts the flat indices.
                    if (s.segments.isNotEmpty()) viewModel.onPosition(ref.chapterId, ref.pageIndex, off, end, tail)
                    else viewModel.onPosition(idx, off, end)
                },
                resumeAt = viewModel::resumePosition,
                onLoadNext = viewModel::loadNext,
                onRetryTail = viewModel::retryTail,
                onSetMode = viewModel::setMode,
                onSpreadOptions = viewModel::setSpreadOptions,
                onBackClick = onBackClick,
                onPreviousChapter = viewModel::previousChapter,
                onNextChapter = viewModel::nextChapter,
                onOpenChapter = viewModel::openChapterById,
                onRetryPage = viewModel::retryPage,
                onRetryFailed = viewModel::retryFailedPages
            )
                }
            }
        }
        // "What next": on the final page of a book that is over. Closing it hides it until the reader leaves and returns to the end.
        val whatNextVisible by viewModel.whatNextVisible.collectAsState()
        val whatNext by viewModel.whatNext.collectAsState()
        var whatNextClosed by remember { mutableStateOf(false) }
        LaunchedEffect(whatNextVisible) { if (!whatNextVisible) whatNextClosed = false }
        if (whatNextVisible && !whatNextClosed && onOpenNovel != null) {
            // Not a Surface: it would swallow page taps and webtoon scrolls over its area.
            BackHandler { whatNextClosed = true }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.88f)).navigationBarsPadding()
            ) {
                com.abhinavxt.novelforge.ui.components.WhatNextCard(
                    state = whatNext, onLoad = viewModel::loadWhatNext, onOpenNovel = onOpenNovel,
                    onMore = { onOpenNovel(novelId) },
                    textColor = Color.White, secondaryColor = Color.White.copy(alpha = 0.7f)
                )
                TextButton(onClick = { whatNextClosed = true }, Modifier.align(Alignment.End).padding(end = 8.dp)) { Text("Close") }
            }
        }
    }
}

@Composable
private fun MangaReaderContent(
    novelId: String,
    state: MangaReaderUiState.Ready,
    auto: MangaAutoScrollState,
    autoEnabled: Boolean,
    onAutoEnabled: (Boolean) -> Unit,
    settings: ReaderSettings,
    vs: MangaViewSettings,
    tapHintSeen: String?,
    onTapHintSeen: (String) -> Unit,
    orientation: MangaOrientation,
    onView: (MangaViewSettings) -> Unit,
    seriesActive: Boolean,
    onSeriesActive: (Boolean) -> Unit,
    onOrientation: (MangaOrientation) -> Unit,
    onPosition: (page: MangaPageRef, index: Int, offset: Float, atEnd: Boolean, tailVisible: Boolean) -> Unit,
    /** Where a rebuilt reader (rotation) resumes, mapped by chapter and page onto the current strip; null: use the state's start. */
    resumeAt: () -> MangaPosition? = { null },
    onLoadNext: () -> Unit,
    onRetryTail: () -> Unit,
    onSetMode: (MangaReaderMode, Boolean, Boolean) -> Unit,
    onSpreadOptions: (rtl: Boolean?, coverAlone: Boolean?, shift: Boolean?, spreadsFit: Boolean) -> Unit,
    onBackClick: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onOpenChapter: (String) -> Unit,
    onRetryPage: (Int) -> Unit,
    onRetryFailed: () -> Unit
) {
    // Bars show on open and hide on the first page turn (then the centre tap toggles them).
    // A reader opened by auto-scroll running into the next chapter keeps the bars hidden.
    var chromeVisible by remember { mutableStateOf(!auto.running) }
    var autoHidden by remember { mutableStateOf(auto.running) }
    var baseline by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    var seek by remember { mutableStateOf<MangaSeek?>(null) }
    var showHint by remember { mutableStateOf(false) }
    var showContents by remember { mutableStateOf(false) }
    var showModeSheet by remember { mutableStateOf(false) }
    var showThumbs by remember { mutableStateOf(false) }
    var pageMenu by remember { mutableStateOf<MangaPageRef?>(null) }
    val pageActions = rememberMangaPageActions(novelId, state.title)
    // Each thing that holds auto-scroll still is a pause reason; the page sheet is a stop.
    LaunchedEffect(chromeVisible) { auto.dispatch(if (chromeVisible) AutoEvent.BarsShown else AutoEvent.BarsHidden) }
    LaunchedEffect(pageMenu != null) { auto.dispatch(if (pageMenu != null) AutoEvent.PageMenuOpened else AutoEvent.PageMenuClosed) }
    LaunchedEffect(showContents) { if (showContents) auto.dispatch(AutoEvent.SheetOpened) else auto.dispatch(AutoEvent.SheetClosed(resume = false, nowMs = 0L)) }
    // Driven by the sheet's state, not by one dismiss callback: back, scrim, swipe and any other close all resume
    // a running auto-scroll (bars hidden, speed as just chosen) after the same short delay.
    var settingsWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(showModeSheet) {
        if (showModeSheet) {
            settingsWasOpen = true
            auto.dispatch(AutoEvent.SheetOpened)
        } else if (settingsWasOpen) {
            settingsWasOpen = false
            if (auto.running) { chromeVisible = false; autoHidden = true }
            auto.startDelayPending = false
            auto.dispatch(AutoEvent.SheetClosed(resume = true, nowMs = android.os.SystemClock.elapsedRealtime()))
        }
    }
    DisposableEffect(Unit) { onDispose { auto.dispatch(AutoEvent.ReaderLeft); auto.resetDwell() } }
    AutoScrollResumeEffect(auto)
    // At a chapter's end: carry on into the next chapter when asked and there is one, else stop.
    // A webtoon strip only ends at its end card: the next chapter, if any, was appended already.
    val stripWebtoon = state.segments.isNotEmpty() && state.mode == MangaReaderMode.WEBTOON
    val autoEnd = {
        if (stripWebtoon) auto.stop()
        else when (auto.onChapterEnd(state.hasNext, state.pages.isEmpty())) {
            AutoEndAction.ADVANCE -> onNextChapter()
            AutoEndAction.STOP -> auto.stop()
            null -> {}
        }
    }
    // A reader for another chapter or mode starts the paged dwell interval afresh and ends a pending advance.
    LaunchedEffect(state.chapterId, state.mode) { auto.chapterShown() }
    val noticeContext = LocalContext.current
    LaunchedEffect(auto.notice) {
        auto.notice?.let { android.widget.Toast.makeText(noticeContext, it, android.widget.Toast.LENGTH_SHORT).show(); auto.notice = null }
    }
    LaunchedEffect(showHint) { if (showHint) { kotlinx.coroutines.delay(3000); showHint = false } }
    val resume = remember { resumeAt() }
    var currentIndex by remember { mutableIntStateOf(resume?.index ?: state.startIndex) }
    // The page on screen by chapter and page: unloading an earlier chapter shifts the flat index under it.
    var currentKey by remember { mutableStateOf<PageKey?>(null) }
    LaunchedEffect(state.segments) {
        val k = currentKey ?: return@LaunchedEffect
        flatIndexOf(state.segments, k.chapterId, k.pageIndex).takeIf { it >= 0 }?.let { currentIndex = it }
    }
    // Where a (re)built reader opens: follows the reader, but a mode change from the view model wins.
    var start by remember(state.startIndex, state.startOffset, state.mode) {
        val r = resumeAt()
        mutableStateOf(
            if (r != null && r.index in state.pages.indices) r.index to r.offset
            else state.startIndex.coerceIn(0, maxOf(0, state.pages.lastIndex)) to state.startOffset
        )
    }
    val view = LocalView.current

    // Bars stay hidden while reading and come back with the menu (same behaviour as the text reader).
    DisposableEffect(chromeVisible, vs.fullscreen) {
        val window = (view.context as? android.app.Activity)?.window
            ?: return@DisposableEffect onDispose {}
        val controller = WindowInsetsControllerCompat(window, view)
        if (chromeVisible || !vs.fullscreen) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }

    // Bring the bars back as soon as the reader starts to leave, not only once it is disposed (which
    // happens after the exit transition).
    val leave = {
        (view.context as? android.app.Activity)?.window?.let {
            WindowInsetsControllerCompat(it, view).show(WindowInsetsCompat.Type.systemBars())
        }
        onBackClick()
    }
    BackHandler(onBack = leave)

    val activity = view.context as? android.app.Activity
    DisposableEffect(orientation) {
        val previous = activity?.requestedOrientation
        activity?.requestedOrientation = mangaOrientationFlag(orientation)
        onDispose { previous?.let { activity?.requestedOrientation = it } }
    }
    DisposableEffect(vs.drawUnderCutout) {
        val window = activity?.window
        if (android.os.Build.VERSION.SDK_INT < 28 || window == null) return@DisposableEffect onDispose {}
        val old = window.attributes.layoutInDisplayCutoutMode
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (vs.drawUnderCutout) android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES else old
        }
        onDispose { window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = old } }
    }

    // Brightness above 0 sets the window level while the reader is open; the dim overlay is drawn below.
    val brightness = mangaBrightness(vs.brightness)
    DisposableEffect(brightness.windowBrightness) {
        val window = activity?.window ?: return@DisposableEffect onDispose {}
        val old = window.attributes.screenBrightness
        window.attributes = window.attributes.apply { screenBrightness = brightness.windowBrightness }
        onDispose { window.attributes = window.attributes.apply { screenBrightness = old } }
    }

    // Auto-scroll keeps the screen awake whatever the setting says; stopping puts the setting back.
    DisposableEffect(settings.keepScreenOn, auto.running) {
        view.keepScreenOn = settings.keepScreenOn || auto.running
        onDispose { view.keepScreenOn = false }
    }

    val reportPosition = rememberUpdatedState { ref: MangaPageRef, index: Int, offset: Float, atEndNow: Boolean, tailVisible: Boolean ->
        currentIndex = index
        currentKey = PageKey(ref.chapterId, ref.pageIndex)
        if (chromeVisible && !autoHidden) {
            val b = baseline
            if (b == null) baseline = index to offset
            else if (scrolledAway(b.first, b.second, index, offset)) { chromeVisible = false; autoHidden = true }
        }
        start = index to offset
        onPosition(ref, index, offset, atEndNow, tailVisible)
    }
    val chromeDirection = LocalLayoutDirection.current
    val onTapChrome = { chromeVisible = !chromeVisible }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val widthPx = with(density) { maxWidth.roundToPx() }
        val heightPx = with(density) { maxHeight.roundToPx() }
        val fits = spreadFits(maxWidth.value, maxHeight.value)
        val mode = effectiveMangaMode(state.mode, maxWidth.value, maxHeight.value, state.spreadRtl)
        val cards = remember(state.chapterId, state.pages.firstOrNull()?.chapterNumber, state.hasPrevious, state.hasNext, state.chapterTitles, state.pageLoads.isNotEmpty()) {
            val number = state.pages.firstOrNull()?.chapterNumber
            // Remote books get a card at each end of a chapter; a local comic is one whole-book strip.
            if (number == null || !(state.pageLoads.isNotEmpty() || state.hasPrevious || state.hasNext)) MangaCards()
            else MangaCards(
                previous = if (state.hasPrevious) chapterTransition(TransitionSide.PREVIOUS, number, state.chapterTitles.keys) else null,
                next = chapterTransition(TransitionSide.NEXT, number, state.chapterTitles.keys)
            )
        }
        val modeRtl = mode == MangaReaderMode.PAGED_RTL || (mode.isSpread && state.spreadRtl)
        // Splitting wide pages is for single-page paged layouts only (a real spread keeps a wide page whole).
        val splitActive = vs.splitWide && mode != MangaReaderMode.WEBTOON && !mode.isSpread
        val loadsKey = if (splitActive) state.pageLoads else null
        val spreads = remember(state.pages, mode, state.coverAlone, state.spreadShift, splitActive, modeRtl, loadsKey) {
            if (mode.isSpread) buildSpreads(state.pages, state.coverAlone, state.spreadShift)
            else buildSplitUnits(state.pages, splitActive, modeRtl) { state.isPlaceholder(it) }
        }
        val crops = rememberMangaCrops(
            novelId, state.pages, vs.cropBorders, currentIndex, mode == MangaReaderMode.WEBTOON
        ) { !state.isPlaceholder(it) }

        // Reading direction is explicit (paged LTR/RTL), so the system locale must not flip pager or taps.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        key(mode, state.coverAlone, state.spreadShift, state.spreadRtl) {
        if (mode == MangaReaderMode.WEBTOON) {
            WebtoonReader(
                novelId = novelId,
                state = state,
                auto = auto,
                onAutoEnd = autoEnd,
                start = start,
                settings = settings.copy(volumeKeyNavigation = settings.volumeKeyNavigation && !chromeVisible),
                vs = vs,
                onLongPressPage = { pageMenu = it },
                fullWidthPx = widthPx,
                heightPx = heightPx,
                onPosition = { r, i, o, e, t -> reportPosition.value(r, i, o, e, t) },
                onPageShown = { currentIndex = it },
                crops = crops,
                onToggleChrome = onTapChrome,
                onRetryPage = onRetryPage,
                onRetryFailed = onRetryFailed,
                cards = cards,
                onPreviousChapter = onPreviousChapter,
                onNextChapter = onNextChapter,
                onOpenChapter = onOpenChapter,
                onLoadNext = onLoadNext,
                onRetryTail = onRetryTail,
                seek = seek
            )
        } else {
            PagedReader(
                novelId = novelId,
                state = state,
                auto = auto,
                onAutoEnd = autoEnd,
                spreads = spreads,
                rtl = mode == MangaReaderMode.PAGED_RTL || (mode.isSpread && state.spreadRtl),
                vertical = mode == MangaReaderMode.PAGED_VERTICAL,
                startPage = start.first,
                startOffset = start.second,
                crops = crops,
                settings = settings.copy(volumeKeyNavigation = settings.volumeKeyNavigation && !chromeVisible),
                vs = vs,
                onLongPressPage = { pageMenu = it },
                fitWidth = vs.scale == MangaScale.FIT_WIDTH,
                widthPx = widthPx,
                heightPx = heightPx,
                onPosition = { r, i, o, e, t -> reportPosition.value(r, i, o, e, t) },
                onToggleChrome = onTapChrome,
                onRetryPage = onRetryPage,
                onRetryFailed = onRetryFailed,
                cards = cards,
                onPreviousChapter = onPreviousChapter,
                onNextChapter = onNextChapter,
                seek = seek
            )
        }
        }
        }

        // Dim below 0: over pages and transition cards, under the bars. Draws only; touches pass through.
        if (brightness.overlayAlpha > 0f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = brightness.overlayAlpha)))
        }

        val page = state.pages.getOrNull(currentIndex)
        // Announce a chapter change to TalkBack (not the chapter the reader opened on).
        var announcedChapter by remember { mutableStateOf(page?.chapterNumber) }
        LaunchedEffect(page?.chapterNumber) {
            val n = page?.chapterNumber ?: return@LaunchedEffect
            if (n == announcedChapter) return@LaunchedEffect
            // Debounce: a jitter across a webtoon divider restarts this effect before it fires.
            kotlinx.coroutines.delay(500)
            run {
                announcedChapter = n
                view.announceForAccessibility(mangaChapterAnnouncement(state.chapterTitles[n], n))
            }
        }
        val range = page?.let { chapterPageRange(state.pages, it.chapterNumber) } ?: IntRange.EMPTY
        val rtl = mode == MangaReaderMode.PAGED_RTL || (mode.isSpread && state.spreadRtl)
        val jump = { index: Int -> baseline = null; seek = MangaSeek(index, (seek?.nonce ?: 0) + 1) }
        val prevStart = adjacentChapterStart(state.pages, currentIndex, -1)
        val nextStart = adjacentChapterStart(state.pages, currentIndex, 1)
        CompositionLocalProvider(LocalLayoutDirection provides chromeDirection) {
        MangaReaderChrome(
            visible = chromeVisible,
            title = state.title,
            chapterLabel = page?.let { mangaChapterLabel(state.chapterTitles[it.chapterNumber], it.chapterNumber) },
            pageCount = range.count(),
            localPage = currentIndex - range.first,
            rtl = rtl,
            canPrevious = state.hasPrevious || prevStart != null,
            canNext = state.hasNext || nextStart != null,
            onBack = leave,
            onChapters = { showContents = true },
            onSeek = { jump(range.first + it) },
            onPrevious = { prevStart?.let(jump) ?: onPreviousChapter() },
            onNext = { nextStart?.let(jump) ?: onNextChapter() },
            onReadingMode = { showModeSheet = true },
            onFullscreen = { chromeVisible = false; autoHidden = true; showHint = true },
            onSettings = { showModeSheet = true },
            onThumbnails = if (range.isEmpty()) null else ({ showThumbs = true }),
            autoButton = autoButtonState(auto.machine),
            onAutoScroll = if (!autoEnabled) null else ({
                when (autoButtonState(auto.machine)) {
                    AutoButtonState.START -> { auto.start(); chromeVisible = false; autoHidden = true }
                    AutoButtonState.RESUME -> { chromeVisible = false; autoHidden = true }
                    AutoButtonState.STOP -> auto.stop()
                }
            }),
            onAutoStop = { auto.stop() }
        )
        MangaWaitingPill(visible = auto.running && auto.waiting && !chromeVisible)
        MangaPagePill(visible = !chromeVisible && vs.showPageNumber, text = "${currentIndex - range.first + 1} / ${range.count()}")
        MangaMenuHint(visible = showHint && !chromeVisible)
        val hintKey = "${vs.tapLayout.name}_${vs.tapInvert.name}"
        if (tapHintSeen != hintKey && !showModeSheet) {
            LaunchedEffect(hintKey) { kotlinx.coroutines.delay(5000); onTapHintSeen(hintKey) }
            MangaTapHint(mode, vs.tapLayout, vs.tapInvert) { onTapHintSeen(hintKey) }
        }
        pageMenu?.let { MangaPageActionsSheet(pageActions, it) { pageMenu = null } }
        if (showContents) {
            val entries = state.chapterEntries
            ContentsSheet(
                contents = ReaderContents(entries, fromBook = false),
                currentIndex = entries.indexOfFirst { it.chapterId == (page?.chapterId ?: state.chapterId) },
                onSelect = { e ->
                    showContents = false
                    val first = state.pages.indexOfFirst { it.chapterId == e.chapterId }
                    // Local comics hold every chapter in one strip; remote books load the chosen chapter.
                    if (first >= 0) jump(first) else onOpenChapter(e.chapterId)
                },
                onDismiss = { showContents = false }
            )
        }
        if (showThumbs && !range.isEmpty()) {
            MangaThumbnailGrid(
                novelId = novelId, pages = state.pages, range = range, currentIndex = currentIndex,
                isPlaceholder = state::isPlaceholder, onPick = jump, onDismiss = { showThumbs = false }
            )
        }
        if (showModeSheet) {
            MangaSettingsSheet(
                state = state,
                view = vs,
                orientation = orientation,
                onDismiss = { showModeSheet = false },
                onSetMode = { m, d -> onSetMode(m, d, fits) },
                onSpreadOptions = { r, c, sh -> onSpreadOptions(r, c, sh, fits) },
                onOrientation = onOrientation,
                onView = onView,
                seriesActive = seriesActive,
                onSeriesActive = onSeriesActive,
                autoEnabled = autoEnabled,
                autoLevel = auto.level,
                autoAdvance = auto.advance,
                onAutoEnabled = onAutoEnabled,
                onAutoLevel = auto::changeLevel,
                onAutoAdvance = auto::changeAdvance
            )
        }
        }
    }
}

// ───────────────────────────── Cards, placeholders ─────────────────────────────

/** The transition cards at the two ends of a remote chapter; null = no card there. */
private class MangaCards(val previous: ChapterTransition? = null, val next: ChapterTransition? = null)

/** Card between chapters: where you are, where the button leads, and a warning when chapters are missing in between. */
@Composable
private fun TransitionCard(
    t: ChapterTransition,
    titles: Map<Int, String>,
    onGo: () -> Unit,
    modifier: Modifier = Modifier
) {
    val previous = t.side == TransitionSide.PREVIOUS
    Column(
        modifier.padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            (if (previous) "Start of: " else "Finished: ") + mangaChapterLabel(titles[t.fromNumber], t.fromNumber),
            color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(12.dp))
        if (t.toNumber == null && t.unknown) {
            Text("Checking chapters...", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.titleMedium)
        } else if (t.toNumber == null) {
            Text(if (previous) "No previous chapter" else "No next chapter", color = Color.White, style = MaterialTheme.typography.titleMedium)
        } else {
            Text(
                (if (previous) "Previous: " else "Next: ") + mangaChapterLabel(titles[t.toNumber], t.toNumber),
                color = Color.White, style = MaterialTheme.typography.titleMedium
            )
            if (t.gap > 0) {
                Spacer(Modifier.height(8.dp))
                Text(
                    if (t.gap == 1) "1 chapter missing in between" else "${t.gap} chapters missing in between",
                    color = Color(0xFFFFB74D), style = MaterialTheme.typography.bodyMedium
                )
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = onGo) { Text(if (previous) "Previous chapter" else "Next chapter") }
        }
    }
}

/** A card of a chapter strip: the previous-chapter card, a divider between chapters, or what follows the last chapter. */
@Composable
private fun StripCardView(
    card: StripCard,
    titles: Map<Int, String>,
    onPreviousChapter: () -> Unit,
    onLoadNext: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    fun label(n: Int?) = if (n == null) "" else mangaChapterLabel(titles[n], n)
    val dim = Color.White.copy(alpha = 0.7f)
    if (card.kind == StripCardKind.PREVIOUS) {
        TransitionCard(
            chapterTransition(TransitionSide.PREVIOUS, card.toNumber ?: 0, titles.keys), titles,
            onGo = onPreviousChapter, modifier = modifier
        )
        return
    }
    Column(
        modifier.padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Finished: " + label(card.fromNumber), color = dim, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        when (card.kind) {
            StripCardKind.TAIL_END -> Text("No next chapter", color = Color.White, style = MaterialTheme.typography.titleMedium)
            StripCardKind.TAIL_FAILED -> {
                Text("The next chapter could not load", color = Color.White, style = MaterialTheme.typography.titleMedium)
                card.message?.let { Text(it, color = dim, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.height(16.dp))
                Button(onClick = onRetry) { Text("Retry") }
            }
            StripCardKind.TAIL_LOADING -> {
                Text("Loading " + label(card.toNumber) + "…", color = Color.White, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                CircularProgressIndicator()
            }
            else -> {
                Text("Next: " + label(card.toNumber), color = Color.White, style = MaterialTheme.typography.titleMedium)
                if (card.gap > 0) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (card.gap == 1) "1 chapter missing in between" else "${card.gap} chapters missing in between",
                        color = Color(0xFFFFB74D), style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (card.kind == StripCardKind.TAIL_NEXT) {
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onLoadNext) { Text("Load next chapter") }
                }
            }
        }
    }
}

// ───────────────────────────── Webtoon ─────────────────────────────

/** [ref] is null for a transition card. */
private class WebtoonItem(
    val pageIndex: Int,
    val sliceIndex: Int,
    val slice: SliceRange,
    val ref: MangaPageRef?,
    val transition: TransitionSide? = null,
    val card: StripCard? = null,
    val region: PageRegion? = null
)

/** Where the webtoon reader is, by chapter and page, so a size change or an unloaded chapter above cannot misplace it. */
private class WebtoonLogical(var flat: Int, var key: PageKey?, var offset: Float)

private data class WebtoonScroll(val first: Int, val offset: Int, val atEnd: Boolean, val last: Int)

private fun isTailCard(kind: StripCardKind?) =
    kind == StripCardKind.TAIL_NEXT || kind == StripCardKind.TAIL_LOADING || kind == StripCardKind.TAIL_FAILED || kind == StripCardKind.TAIL_END

/**
 * [webtoonScrollTarget] for page [pageIndex] of a strip whose pages start at [firstItemOfPage] with slice heights
 * [heightsByPage]. A page index outside the strip (a position remembered before chapters were unloaded or appended)
 * is clamped to the nearest page instead of throwing; an empty strip gives (0, 0).
 */
internal fun safeWebtoonTarget(
    firstItemOfPage: IntArray,
    heightsByPage: List<List<Float>>,
    pageIndex: Int,
    offset: Float
): Pair<Int, Int> {
    val last = minOf(firstItemOfPage.lastIndex, heightsByPage.lastIndex)
    if (last < 0) return 0 to 0
    val i = pageIndex.coerceIn(0, last)
    return webtoonScrollTarget(firstItemOfPage[i], heightsByPage[i], if (i == pageIndex) offset else 0f)
}

@Composable
private fun WebtoonReader(
    novelId: String,
    state: MangaReaderUiState.Ready,
    auto: MangaAutoScrollState,
    onAutoEnd: () -> Unit,
    start: Pair<Int, Float>,
    settings: ReaderSettings,
    vs: MangaViewSettings,
    onLongPressPage: (MangaPageRef) -> Unit,
    fullWidthPx: Int,
    heightPx: Int,
    onPosition: (MangaPageRef, Int, Float, Boolean, Boolean) -> Unit,
    onPageShown: (Int) -> Unit,
    onToggleChrome: () -> Unit,
    onRetryPage: (Int) -> Unit,
    onRetryFailed: () -> Unit,
    cards: MangaCards,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onOpenChapter: (String) -> Unit,
    onLoadNext: () -> Unit,
    onRetryTail: () -> Unit,
    seek: MangaSeek?,
    crops: Map<String, PageRegion?>
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zoom = remember { MangaZoomState(minScale = WEBTOON_MIN_ZOOM) }
    // Side padding narrows the pages; all sizing below works from the page width, not the screen width.
    val sidePx = webtoonSidePx(fullWidthPx, vs.webtoonSidePct)
    val widthPx = fullWidthPx - 2 * sidePx
    val sideDp = with(LocalDensity.current) { sidePx.toDp() }
    val gapDp = vs.webtoonGapDp.dp
    val pageCounts = remember(state.pages) { pageCountsByChapter(state.pages) }
    val pageCount = state.pages.size

    // One list item per slice (a page of normal proportions is a single slice), plus a card at each end.
    val pageSlices = remember(state.pages, widthPx, heightPx, crops) {
        state.pages.mapIndexed { pi, page ->
            // A page still loading is one viewport tall until its real size is known.
            if (state.isPlaceholder(pi)) {
                val ref = page.copy(width = widthPx, height = heightPx)
                Triple(ref, computeSlices(ref.width, ref.height, widthPx, heightPx), null as PageRegion?)
            } else {
                // Side crop only: the height (and so the saved offset and the slices' rows) is unchanged.
                val region = crops[page.fileName]?.let { regionFor(page, PagePart.WHOLE, false, it, true) }
                val ref = if (region == null) page else page.copy(width = region.width, height = region.height)
                // Slice boundaries come from the uncropped page: a crop must not change the slice count, or the
                // chapter:page:slice keys would point at different rows when it arrives.
                Triple(ref, computeSlices(page.width, page.height, widthPx, heightPx), region)
            }
        }
    }
    // A remote book is a strip of chapters (dividers between them, a card for what follows the last); a local comic
    // keeps its single whole-book strip.
    val strip = state.segments.isNotEmpty()
    val previousChapterId = remember(state.segments, state.chapterEntries) {
        val first = state.segments.firstOrNull() ?: return@remember null
        val at = state.chapterEntries.indexOfFirst { it.chapterId == first.chapterId }
        if (at > 0) state.chapterEntries[at - 1].chapterId else null
    }
    val slots = remember(pageSlices, cards, state.segments, state.tail, previousChapterId) {
        if (strip) {
            buildStripSlots(
                state.segments.map { seg ->
                    StripSegment(seg.chapterId, seg.number, (seg.firstIndex until seg.endIndex).map { pageSlices[it].second.size })
                },
                previousChapterId != null, state.tail
            )
        } else buildStripSlots(pageSlices.map { it.second.size }, cards.previous != null, cards.next != null)
    }
    // Keyed on pageSlices too: slots compare equal when a page turns Ready with the same slice count, and the
    // items must still pick up the page's real size (stale placeholder sizes left every image black).
    val items = remember(slots, pageSlices) {
        slots.map { slot ->
            if (slot.isTransition) WebtoonItem(-1, 0, SliceRange(0, 1), null, slot.transition, slot.card)
            else pageSlices[slot.pageIndex].let { (ref, sl, region) -> WebtoonItem(slot.pageIndex, slot.sliceIndex, sl[slot.sliceIndex], ref, region = region) }
        }
    }
    // Per-page first item and displayed slice heights, computed once per items list.
    val firstItemOfPage = remember(slots) { firstSlotOfPages(slots, pageCount) }
    val heightsByPage = remember(items) {
        val out = List(pageCount) { ArrayList<Float>() }
        items.forEach { it.ref?.let { r -> out[it.pageIndex].add(sliceDisplayHeight(r.width, it.slice, widthPx)) } }
        out
    }
    fun targetFor(pageIndex: Int, offset: Float): Pair<Int, Int> =
        safeWebtoonTarget(firstItemOfPage, heightsByPage, pageIndex, offset)

    // Logical position (page + fraction), kept so a size change can re-derive the list position.
    val startOffset = remember { webtoonStartOffset(start.second) }
    val logical = remember {
        WebtoonLogical(start.first, state.pages.getOrNull(start.first)?.let { PageKey(it.chapterId, it.pageIndex) }, startOffset)
    }
    fun logicalFlat(): Int {
        val byKey = logical.key?.let { k -> if (strip) flatIndexOf(state.segments, k.chapterId, k.pageIndex).takeIf { it >= 0 } else null }
        return (byKey ?: logical.flat).coerceIn(0, max(0, pageCount - 1))
    }
    // Only the first composition's value is used, so work it out once (a stale start must not be looked up again
    // after the strip changed under it).
    val initialTarget = remember { targetFor(start.first, startOffset) }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialTarget.first,
        initialFirstVisibleItemScrollOffset = initialTarget.second
    )

    // The opening page may still be a placeholder: once it turns Ready its height changes, so the saved
    // offset is applied again, unless the reader has moved by then.
    val open = remember { start.first to startOffset }
    val openKey = remember { state.pages.getOrNull(start.first)?.let { PageKey(it.chapterId, it.pageIndex) } }
    // The opening page's index now: its chapter may have been unloaded since (then there is nothing left to re-apply).
    val openFlat = if (strip && openKey != null) flatIndexOf(state.segments, openKey.chapterId, openKey.pageIndex) else open.first
    var userMoved by remember { mutableStateOf(false) }
    var openPageWasReady by remember { mutableStateOf(!state.isPlaceholder(openFlat)) }
    val openPageReady = openFlat < 0 || !state.isPlaceholder(openFlat)
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) userMoved = true }
    }
    LaunchedEffect(openPageReady, slots) {
        if (shouldReapplyOffset(openPageWasReady, openPageReady, open.second, userMoved)) {
            val (i, px) = targetFor(openFlat, open.second)
            listState.scrollToItem(i, px)
        }
        openPageWasReady = openPageReady
    }

    LaunchedEffect(seek) {
        if (seek != null && seek.index in firstItemOfPage.indices && firstItemOfPage[seek.index] >= 0) {
            userMoved = true
            listState.scrollToItem(firstItemOfPage[seek.index])
        }
    }

    // Drives the "Page N / M" counter: recomputed per scroll frame but changes only when the page does.
    val shownPage by remember(listState, slots) {
        derivedStateOf { pageForSlot(slots, listState.firstVisibleItemIndex, pageCount) }
    }
    LaunchedEffect(listState, slots) {
        snapshotFlow { shownPage }.collect { if (it >= 0) onPageShown(it) }
    }

    var restoredFor by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    // Slice heights of the logical page when the position was last applied or reported; a change means a crop
    // arrived and the page grew (or shrank) under the pixel offset.
    val appliedHeights = remember { arrayOfNulls<List<Float>>(1) }
    LaunchedEffect(listState, items) {
        // Restore from the logical position only when the viewport size changes (and on first run), so the
        // stale item index is never reported. A page turning Ready needs no restore: the list keeps the
        // visible item by its key.
        if (restoredFor != widthPx to heightPx) {
            restoredFor = widthPx to heightPx
            val (restoreIndex, restoreOffset) = targetFor(logicalFlat(), logical.offset)
            listState.scrollToItem(restoreIndex, restoreOffset)
        } else if (needsPositionCorrection(appliedHeights[0], heightsByPage.getOrNull(logicalFlat()))) {
            // A crop changed the logical page's height: re-derive the pixel offset from page + fraction, and do it
            // before the collector below reports anything.
            val (ci, co) = targetFor(logicalFlat(), logical.offset)
            listState.scrollToItem(ci, co)
        }
        appliedHeights[0] = heightsByPage.getOrNull(logicalFlat())
        fun report(flat: Int, offset: Float, atEnd: Boolean, tailVisible: Boolean) {
            val ref = state.pages.getOrNull(flat) ?: return
            logical.flat = flat; logical.key = PageKey(ref.chapterId, ref.pageIndex); logical.offset = offset
            appliedHeights[0] = heightsByPage.getOrNull(flat)
            onPosition(ref, flat, webtoonSavedOffset(offset), atEnd, tailVisible)
        }
        snapshotFlow {
            WebtoonScroll(
                listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, !listState.canScrollForward,
                listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: listState.firstVisibleItemIndex
            )
        }.collect { (idx, scrollOffset, atEnd, last) ->
            val item = items.getOrNull(idx) ?: return@collect
            val tailVisible = isTailCard(items.getOrNull(last)?.card?.kind)
            val card = item.card
            when {
                // Cards are not pages: the previous card keeps the last position; a divider counts as the end of the
                // chapter it closes, the tail card as the end of the strip.
                card != null && card.kind == StripCardKind.PREVIOUS -> return@collect
                card != null -> report(pageForSlot(slots, idx, pageCount), 1f, isTailCard(card.kind), tailVisible)
                item.transition == TransitionSide.PREVIOUS -> return@collect
                item.transition == TransitionSide.NEXT -> report(pageCount - 1, 1f, true, false)
                else -> report(item.pageIndex, offsetForSlice(heightsByPage[item.pageIndex], item.sliceIndex, scrollOffset), atEnd, tailVisible)
            }
        }
    }

    // Preload three items either side of the visible range, skipping visible ones and ones already queued.
    LaunchedEffect(listState, items) {
        val queued = HashSet<Int>()
        snapshotFlow {
            val v = listState.layoutInfo.visibleItemsInfo
            (v.firstOrNull()?.index ?: listState.firstVisibleItemIndex) to
                (v.lastOrNull()?.index ?: listState.firstVisibleItemIndex)
        }.collect { (first, last) ->
            val loader = context.imageLoader
            val candidates = ((first - WEBTOON_PRELOAD) until first) + ((last + 1)..(last + WEBTOON_PRELOAD))
            for (i in candidates) {
                val item = items.getOrNull(i) ?: continue
                val ref = item.ref ?: continue
                if (state.isPlaceholder(item.pageIndex)) continue
                // Crop still pending: a preload now would be decoded again (new key) once the crop lands.
                if (vs.cropBorders && !crops.containsKey(ref.fileName)) continue
                if (!queued.add(i)) continue
                loader.enqueue(pageRequest(context, novelId, ref, item.slice, widthPx, webtoonHeight(ref, item.slice, widthPx), item.region?.left ?: 0, item.region?.right ?: -1))
            }
        }
    }

    val scrollBy: suspend (forward: Boolean) -> Unit = { forward ->
        userMoved = true
        listState.animateScrollBy((if (forward) 1 else -1) * heightPx * 0.8f)
    }
    VolumeKeys(settings.volumeKeyNavigation, vs.volumeInvert) { forward -> scrollBy(forward) }

    WebtoonAutoScroll(
        auto, listState, heightPx,
        itemState = { i -> items.getOrNull(i)?.takeIf { it.ref != null }?.let { autoPageState(state.pageLoads.getOrNull(it.pageIndex)) } ?: AutoPageState.READY },
        cardAt = { i -> items.getOrNull(i)?.card },
        onEnd = onAutoEnd
    )
    val failedCount = remember(state.pageLoads) { state.pageLoads.count { it is PageLoad.Failed && it.retryable } }
    // One zoom layer around the whole list: horizontal pan is clamped, vertical drags scroll the list.
    Box(
        Modifier.fillMaxSize().clipToBounds()
            .trackTouch { auto.dispatch(AutoEvent.Touch(it)) }
            .mangaTaps(zoom, MangaReaderMode.WEBTOON, vs, null, true, onLongPress = { p ->
                // Undo the zoom layer (scaled about the centre, shifted horizontally) to find the touched slice.
                val vh = listState.layoutInfo.viewportSize.height.toFloat()
                // Below 1x the list is laid out larger (vh) than the box (vh * min(scale, 1)).
                val boxH = vh * minOf(zoom.scale, 1f)
                val y = (p.y - boxH / 2f) / zoom.scale + vh / 2f
                val hit = listState.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }
                val pageIndex = hit?.let { items.getOrNull(it.index) }?.takeIf { it.ref != null }?.pageIndex
                if (pageIndex != null && !state.isPlaceholder(pageIndex)) onLongPressPage(state.pages[pageIndex])
            }) { tap ->
                when (tap) {
                    MangaTap.MENU -> onToggleChrome()
                    MangaTap.NEXT -> scope.launch { scrollBy(true) }
                    MangaTap.PREVIOUS -> scope.launch { scrollBy(false) }
                }
            }
            .mangaZoomGestures(zoom, webtoon = true, aspect = null)
    ) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize()
            // Zoomed out, give the list the larger area that will shrink back to the box, so more of the strip shows.
            .layout { m, c ->
                val k = minOf(zoom.scale, 1f)
                val w = (c.maxWidth / k).roundToInt(); val h = (c.maxHeight / k).roundToInt()
                val pl = m.measure(Constraints.fixed(w, h))
                layout(c.maxWidth, c.maxHeight) { pl.place((c.maxWidth - w) / 2, (c.maxHeight - h) / 2) }
            }
            .graphicsLayer {
                scaleX = zoom.scale; scaleY = zoom.scale; translationX = zoom.tx
            }
    ) {
        itemsIndexed(
            items,
            // Stable across loads: a placeholder and the first slice of its page share a key, so the list keeps the visible item still.
            key = { _, it -> it.card?.key ?: if (it.ref == null) "card:${it.transition}" else "${it.ref.chapterId}:${it.ref.pageIndex}:${it.sliceIndex}" }
        ) { itemIndex, item ->
            val ref = item.ref
            // The gap sits under a page's last slice only, so a tall page split into slices stays seamless.
            val bottomGap = if (ref != null && !isSliceOfSamePage(item, items.getOrNull(itemIndex + 1))) gapDp else 0.dp
            if (ref == null) {
                val card = item.card
                if (card != null) {
                    StripCardView(
                        card, state.chapterTitles, onPreviousChapter, onLoadNext, onRetryTail,
                        Modifier.fillMaxWidth().heightIn(min = 240.dp)
                    )
                    return@itemsIndexed
                }
                val t = if (item.transition == TransitionSide.PREVIOUS) cards.previous else cards.next
                if (t != null) {
                    TransitionCard(
                        t, state.chapterTitles,
                        onGo = if (t.side == TransitionSide.PREVIOUS) onPreviousChapter else onNextChapter,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp)
                    )
                }
                return@itemsIndexed
            }
            if (state.isPlaceholder(item.pageIndex)) {
                val pi = item.pageIndex
                val retryThis = remember(pi, onRetryPage) { { onRetryPage(pi) } }
                PagePlaceholder(
                    ref.pageIndex + 1, state.pageLoads[pi], failedCount,
                    retryThis, onRetryFailed,
                    Modifier.fillMaxWidth().padding(start = sideDp, end = sideDp, bottom = bottomGap)
                        .aspectRatio(widthPx.toFloat() / heightPx)
                )
                return@itemsIndexed
            }
            AsyncImage(
                model = pageRequest(context, novelId, ref, item.slice, widthPx, webtoonHeight(ref, item.slice, widthPx), item.region?.left ?: 0, item.region?.right ?: -1),
                // Only a page's first slice is described; the rest of a tall page is the same image.
                contentDescription = if (item.sliceIndex == 0) pageDescription(pageCounts, ref) else null,
                colorFilter = mangaImageFilter(vs),
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxWidth().padding(start = sideDp, end = sideDp, bottom = bottomGap)
                    .aspectRatio(ref.width.toFloat() / item.slice.height)
            )
        }
    }
    }
}

private fun pageDescription(counts: Map<Int, Int>, ref: MangaPageRef, part: PagePart = PagePart.WHOLE): String {
    val base = mangaPageDescription(ref.pageIndex + 1, counts[ref.chapterNumber] ?: (ref.pageIndex + 1), ref.chapterNumber)
    val half = when (part) {
        PagePart.WHOLE -> return base
        PagePart.FIRST -> "first half"
        PagePart.SECOND -> "second half"
    }
    return base.replaceFirst(", Chapter ", ", $half, Chapter ")
}

/** Pixels of padding on each side of a webtoon page for [pct] percent of [fullWidthPx]. */
internal fun webtoonSidePx(fullWidthPx: Int, pct: Int): Int = fullWidthPx * pct.coerceIn(0, 20) / 100

private fun isSliceOfSamePage(item: WebtoonItem, next: WebtoonItem?): Boolean =
    next?.ref != null && item.ref != null && next.ref.chapterId == item.ref.chapterId && next.pageIndex == item.pageIndex

private fun webtoonHeight(ref: MangaPageRef, slice: SliceRange, widthPx: Int): Int =
    max(1, sliceDisplayHeight(ref.width, slice, widthPx).roundToInt())

// ───────────────────────────── Paged ─────────────────────────────

@Composable
private fun PagedReader(
    novelId: String,
    state: MangaReaderUiState.Ready,
    auto: MangaAutoScrollState,
    onAutoEnd: () -> Unit,
    spreads: List<Spread>,
    rtl: Boolean,
    vertical: Boolean,
    startPage: Int,
    startOffset: Float,
    crops: Map<String, PageRegion?>,
    settings: ReaderSettings,
    vs: MangaViewSettings,
    onLongPressPage: (MangaPageRef) -> Unit,
    fitWidth: Boolean,
    widthPx: Int,
    heightPx: Int,
    onPosition: (MangaPageRef, Int, Float, Boolean, Boolean) -> Unit,
    onToggleChrome: () -> Unit,
    onRetryPage: (Int) -> Unit,
    onRetryFailed: () -> Unit,
    cards: MangaCards,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    seek: MangaSeek?
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tapMode = when {
        vertical -> MangaReaderMode.PAGED_VERTICAL
        rtl -> MangaReaderMode.PAGED_RTL
        else -> MangaReaderMode.PAGED_LTR
    }
    val prevCard = cards.previous != null
    val pageTotal = pagerPageCount(spreads.size, prevCard, cards.next != null)
    val pagerState: PagerState = rememberPagerState(
        initialPage = pagerPageOfSpread(unitIndexOf(spreads, startPage, isSecondHalfOffset(startOffset)), prevCard)
    ) { pageTotal }
    // Latest units and state for long-lived effects (units change as remote pages load and turn wide).
    val unitsNow by rememberUpdatedState(spreads)
    val stateNow by rememberUpdatedState(state)
    val cropsNow = if (vs.cropBorders) crops else emptyMap()
    val cropsLatest by rememberUpdatedState(cropsNow)
    // Which source page (and half) is on screen, so a change of units can put the pager back on it.
    val anchor = remember { PagerAnchor(startPage, isSecondHalfOffset(startOffset)) }
    val zoom = remember { MangaZoomState() }
    val panelStepper = remember { PanelStepper() }
    // Read through derivedStateOf so the pager recomposes only when this flips, not on every pinch frame.
    val scrollEnabled by remember(zoom) { derivedStateOf { !zoom.zoomed } }
    val failedCount = remember(state.pageLoads) { state.pageLoads.count { it is PageLoad.Failed && it.retryable } }

    LaunchedEffect(pagerState) {
        val queued = HashSet<Int>()
        snapshotFlow { pagerState.currentPage }.collect { page ->
            zoom.reset()
            val units = unitsNow
            val st = stateNow
            val slot = pagerSlot(page, units.size, prevCard)
            anchor.onNextCard = slot.transition == TransitionSide.NEXT
            // A card is not a page: it reports nothing, except that the next card is the end of the chapter.
            if (slot.transition == TransitionSide.PREVIOUS) return@collect
            val si = if (slot.transition == TransitionSide.NEXT) units.lastIndex else slot.spread
            val current = units[si]
            if (slot.transition == null) { anchor.page = current.first; anchor.second = current.part == PagePart.SECOND }
            // Progress stays in source pages; the second half of a split page saves 0.5 so resume lands on it.
            onPosition(st.pages[current.last], current.last, unitOffset(current), si == units.lastIndex, slot.transition == TransitionSide.NEXT)
            val loader = context.imageLoader
            // Neighbouring units only: the current one is loaded by its own composable.
            for (n in listOf(units.getOrNull(si - PAGED_PRELOAD), units.getOrNull(si + PAGED_PRELOAD))) {
                n ?: continue
                // Crop still pending for any page of the unit: skip, a later decode would use another key.
                if (vs.cropBorders && (n.first..n.last).any { !st.isPlaceholder(it) && !cropsLatest.containsKey(st.pages[it].fileName) }) continue
                val regions = unitRegions(st, n, rtl, cropsLatest)
                for (i in n.first..n.last) {
                    val ref = st.pages[i]
                    if (st.isPlaceholder(i) || !queued.add(i * 3 + n.part.ordinal)) continue
                    val region = regions[i] ?: continue
                    loader.enqueue(pagedRequest(context, novelId, ref, region, widthPx / n.count, heightPx))
                }
            }
        }
    }

    LaunchedEffect(seek) {
        if (seek != null) pagerState.scrollToPage(pagerPageOfSpread(unitIndexOf(unitsNow, seek.index, false), prevCard))
    }

    // Units shift when a remote page turns Ready (and wide): put the pager back on the page it was showing.
    LaunchedEffect(spreads) {
        if (prevCard && pagerState.currentPage == 0) return@LaunchedEffect
        val target = if (anchor.onNextCard) pageTotal - 1
        else pagerPageOfSpread(unitIndexOf(spreads, anchor.page, anchor.second), prevCard)
        if (target != pagerState.currentPage) pagerState.scrollToPage(target.coerceIn(0, pageTotal - 1))
    }

    val turn: suspend (forward: Boolean) -> Unit = { forward ->
        val target = (pagerState.currentPage + if (forward) 1 else -1).coerceIn(0, pageTotal - 1)
        pagerState.animateScrollToPage(target)
    }
    VolumeKeys(settings.volumeKeyNavigation, vs.volumeInvert) { forward ->
        if (panelStepper.step?.invoke(forward) != true) turn(forward)
    }
    val autoNow = auto.active
    PagedAutoScroll(
        auto, pagerState, pageTotal,
        pageState = { p ->
            val slot = pagerSlot(p, spreads.size, prevCard)
            if (slot.transition != null) AutoPageState.READY
            else spreads.getOrNull(slot.spread)?.let { sp -> autoSpreadState((sp.first..sp.last).map { autoPageState(state.pageLoads.getOrNull(it)) }) } ?: AutoPageState.READY
        },
        onEnd = onAutoEnd
    )

    val pageContent: @Composable (Int) -> Unit = { page ->
        val slot = pagerSlot(page, spreads.size, prevCard)
        if (slot.transition != null) {
            val t = if (slot.transition == TransitionSide.PREVIOUS) cards.previous else cards.next
            Box(
                Modifier.fillMaxSize().clipToBounds().mangaTaps(zoom, tapMode, vs, null, false) { tap ->
                    when (tap) {
                        MangaTap.MENU -> onToggleChrome()
                        MangaTap.NEXT -> scope.launch { turn(true) }
                        MangaTap.PREVIOUS -> scope.launch { turn(false) }
                    }
                },
                contentAlignment = Alignment.Center
            ) {
                if (t != null) {
                    TransitionCard(
                        t, state.chapterTitles,
                        onGo = if (t.side == TransitionSide.PREVIOUS) onPreviousChapter else onNextChapter
                    )
                }
            }
        } else {
            PagedSpread(
                novelId, state, spreads[slot.spread], rtl, fitWidth && !vertical, widthPx, heightPx, vs, cropsNow, onLongPressPage,
                tapMode, zoom, isCurrent = page == pagerState.currentPage, failedCount, panelStepper,
                auto, autoActive = autoNow,
                onToggleChrome, onRetryPage, onRetryFailed,
                onTap = { tap ->
                    when (tap) {
                        MangaTap.MENU -> onToggleChrome()
                        MangaTap.NEXT -> scope.launch { turn(true) }
                        MangaTap.PREVIOUS -> scope.launch { turn(false) }
                    }
                }
            )
        }
    }
    val pageKey: (Int) -> Any = { page ->
        val slot = pagerSlot(page, spreads.size, prevCard)
        if (slot.transition != null) "card:${slot.transition}"
        else spreads[slot.spread].let { sp -> state.pages[sp.first].let { p -> "${p.chapterId}:${p.pageIndex}:${sp.count}:${sp.part}" } }
    }
    // A swipe the pager cannot take (it rests on an end card) opens the neighbouring chapter, like the card's button.
    val onNextChapterState = rememberUpdatedState(onNextChapter)
    val onPreviousChapterState = rememberUpdatedState(onPreviousChapter)
    val currentGo by rememberUpdatedState(Triple(cards, prevCard, spreads.size))
    val edgeSwipe = remember(pagerState, rtl, vertical) {
        object : NestedScrollConnection {
            var drag = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) drag += if (vertical) available.y else available.x
                return Offset.Zero
            }
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val (c, hasPrev, count) = currentGo
                val side = pagerSlot(pagerState.currentPage, count, hasPrev).transition
                val extent = (if (vertical) pagerState.layoutInfo.viewportSize.height else pagerState.layoutInfo.viewportSize.width).toFloat()
                val speed = if (vertical) available.y else available.x
                val target = edgeSwipeTarget(side, drag, speed, extent, rtl, vertical)
                drag = 0f
                val t = if (side == TransitionSide.PREVIOUS) c.previous else c.next
                if (target != null && t?.toNumber != null) {
                    if (target == TransitionSide.PREVIOUS) onPreviousChapterState.value() else onNextChapterState.value()
                }
                return Velocity.Zero
            }
        }
    }
    if (vertical) {
        VerticalPager(
            state = pagerState, userScrollEnabled = scrollEnabled,
            modifier = Modifier.fillMaxSize().nestedScroll(edgeSwipe).trackTouch { auto.dispatch(AutoEvent.Touch(it)) }, key = pageKey
        ) { pageContent(it) }
    } else {
        HorizontalPager(
            state = pagerState,
            reverseLayout = rtl,
            // Swiping between pages only at 1x; zoomed, a drag pans the page instead.
            userScrollEnabled = scrollEnabled,
            modifier = Modifier.fillMaxSize().nestedScroll(edgeSwipe).trackTouch { auto.dispatch(AutoEvent.Touch(it)) },
            key = pageKey
        ) { pageContent(it) }
    }
}

/** The unit the pager is on, as a source page and half. Not state: only read when units change. */
/** Lets the volume keys reach the current page's panel stepping; step returns true when it took the key. */
private class PanelStepper { var step: ((Boolean) -> Boolean)? = null }

private class PagerAnchor(var page: Int, var second: Boolean, var onNextCard: Boolean = false)

/** Grayscale / invert / warm filter for page images only; null when both are off. */
@Composable
private fun mangaImageFilter(vs: MangaViewSettings): androidx.compose.ui.graphics.ColorFilter? =
    remember(vs.grayscale, vs.invertColors, vs.warmth) {
        mangaColorMatrix(vs.grayscale, vs.invertColors, vs.warmth)?.let {
            androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix(it))
        }
    }

/** One pager page showing a spread (one or two pages), with taps and zoom. */
@Composable
private fun PagedSpread(
    novelId: String,
    state: MangaReaderUiState.Ready,
    sp: Spread,
    rtl: Boolean,
    fitWidth: Boolean,
    widthPx: Int,
    heightPx: Int,
    vs: MangaViewSettings,
    crops: Map<String, PageRegion?>,
    onLongPressPage: (MangaPageRef) -> Unit,
    tapMode: MangaReaderMode,
    zoom: MangaZoomState,
    isCurrent: Boolean,
    failedCount: Int,
    stepper: PanelStepper,
    auto: MangaAutoScrollState,
    autoActive: Boolean,
    onToggleChrome: () -> Unit,
    onRetryPage: (Int) -> Unit,
    onRetryFailed: () -> Unit,
    onTap: (MangaTap) -> Unit
) {
    val context = LocalContext.current
    val pageCounts = remember(state.pages) { pageCountsByChapter(state.pages) }
    val indices = (sp.first..sp.last).toList().let { if (rtl) it.reversed() else it }
    val single = sp.count == 1 && !state.isPlaceholder(sp.first)
    val first = state.pages[sp.first]
    // Visible region of each page (crop, and the chosen half of a split page); placeholders are shown whole.
    fun regionOf(pi: Int): PageRegion {
        val ref = state.pages[pi]
        if (state.isPlaceholder(pi)) return PageRegion(0, 0, ref.width, ref.height)
        return unitRegions(state, sp, rtl, crops)[pi] ?: regionFor(ref, sp.part, rtl, crops[ref.fileName], false)
    }
    val firstRegion = regionOf(sp.first)
    // Fit width shows a tall single page at the screen width and lets it scroll vertically.
    val scrolls = fitWidth && single && fitWidthOverflows(firstRegion.width, firstRegion.height, widthPx, heightPx)
    val aspect = if (scrolls) null
    else indices.sumOf { regionOf(it).let { r -> r.width.toDouble() / r.height } }.toFloat()
    val scrollState = rememberScrollState()
    val scrollEnabled by remember(zoom) { derivedStateOf { !zoom.zoomed } }
    if (scrolls && isCurrent) TallPageAutoScroll(auto, autoActive, scrollState, heightPx)
    val tapScope = rememberCoroutineScope()
    // On a scrolling fit-width page a side tap scrolls by about a viewport; it turns only at the page's edge.
    // Panel by panel: single whole or half pages with a known aspect; spreads and scrolling pages keep normal taps.
    val panelOn = vs.panelByPanel && isCurrent && sp.count == 1 && !scrolls && aspect != null && !state.isPlaceholder(sp.first)
    val eink = LocalEinkMode.current
    val panels by produceState(emptyList<PanelRect>(), panelOn, first.fileName, firstRegion, rtl) {
        value = emptyList()
        value = if (!panelOn) emptyList() else withContext(Dispatchers.IO) {
            val file = mangaPageFile(context.filesDir, novelId, first.fileName)
            try {
                panelsInRegion(PanelCache.panelsFor(file, first.width, first.height, rtl), first.width, first.height, firstRegion)
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }
    var panelIdx by remember { mutableIntStateOf(-1) }
    var framing by remember { mutableStateOf<PanelFraming?>(null) }
    var anim by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(isCurrent, first.fileName, sp.part) { panelIdx = -1; framing = null }
    // True while the zoom is still the one a panel step set (a pinch, pan or double tap cancels it until the next page).
    fun panelEngaged(): Boolean {
        if (!panelOn || panels.size < 2) return false
        val f = framing ?: return false
        if (panelIdx < 0) return false
        if (anim?.isActive == true) return true
        return kotlin.math.abs(zoom.scale - f.scale) < 0.02f && kotlin.math.abs(zoom.tx - f.tx) < 1f && kotlin.math.abs(zoom.ty - f.ty) < 1f
    }
    fun stepPanel(forward: Boolean): Boolean {
        if (!panelOn || panels.size < 2 || aspect == null) return false
        if (panelIdx < 0 && zoom.zoomed) return false
        if (panelIdx >= 0 && !panelEngaged()) return false
        val n = nextPanelIndex(panelIdx, panels.size, forward) ?: return false
        val f = panelFraming(panels[n], widthPx.toFloat(), heightPx.toFloat(), aspect)
        panelIdx = n
        framing = f
        anim?.cancel()
        anim = tapScope.launch { zoom.animateTo(f, if (eink) 0 else 220) }
        return true
    }
    val latestStep = rememberUpdatedState<(Boolean) -> Boolean> { fwd -> stepPanel(fwd) }
    val self = remember { { fwd: Boolean -> latestStep.value(fwd) } }
    if (isCurrent) {
        SideEffect { stepper.step = self }
    }
    // Clear only our own callback: a recycled page leaving composition must not null the current page's stepper.
    DisposableEffect(self) { onDispose { if (stepper.step === self) stepper.step = null } }
    val pageTap: (MangaTap) -> Unit = { tap ->
        val forward = tap == MangaTap.NEXT
        if (tap != MangaTap.MENU && stepPanel(forward)) {
            // Moved to another panel of this page.
        } else if (scrolls && tap != MangaTap.MENU &&
            scrollTapAction(forward, scrollState.value, scrollState.maxValue) == ScrollTapAction.SCROLL
        ) {
            tapScope.launch {
                val d = scrollTapDistance(heightPx)
                scrollState.animateScrollBy(if (forward) d else -d)
            }
        } else onTap(tap)
    }
    Box(
        Modifier.fillMaxSize().clipToBounds()
            .mangaTaps(zoom, tapMode, vs, aspect, false, panelMode = { panelEngaged() }, onLongPress = { p ->
                // Spread pairs: the touched half (zoom undone about the centre), counted in display order.
                val x = if (isCurrent) (p.x - zoom.tx - widthPx / 2f) / zoom.scale + widthPx / 2f else p.x
                val k = (x / widthPx * indices.size).toInt().coerceIn(0, indices.size - 1)
                val pi = indices[k]
                if (!state.isPlaceholder(pi)) onLongPressPage(state.pages[pi])
            }, onTap = pageTap)
            .mangaZoomGestures(zoom, webtoon = false, aspect = aspect)
            .graphicsLayer {
                if (isCurrent) {
                    scaleX = zoom.scale; scaleY = zoom.scale
                    translationX = zoom.tx; translationY = zoom.ty
                }
            }
    ) {
        if (scrolls) {
            val slices = remember(firstRegion, widthPx, heightPx) {
                computeSlices(firstRegion.width, firstRegion.height, widthPx, heightPx)
            }
            val regionRight = if (firstRegion.left == 0 && firstRegion.right == first.width) -1 else firstRegion.right
            Column(Modifier.fillMaxSize().verticalScroll(scrollState, enabled = scrollEnabled)) {
                slices.forEach { slice ->
                    val (w, h) = fitWidthDecodeSize(firstRegion.width, slice.height, widthPx)
                    AsyncImage(
                        model = pageRequest(
                            context, novelId, first, SliceRange(slice.top + firstRegion.top, slice.bottom + firstRegion.top),
                            w, h, firstRegion.left, regionRight
                        ),
                        contentDescription = if (slice == slices.first()) pageDescription(pageCounts, first, sp.part) else null,
                        colorFilter = mangaImageFilter(vs),
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth().aspectRatio(firstRegion.width.toFloat() / slice.height)
                    )
                }
            }
            return@Box
        }
        Row(Modifier.fillMaxSize()) {
            indices.forEachIndexed { k, pi ->
                val ref = state.pages[pi]
                if (state.isPlaceholder(pi)) {
                    val retryThis = remember(pi, onRetryPage) { { onRetryPage(pi) } }
                    PagePlaceholder(pi + 1, state.pageLoads[pi], failedCount, retryThis, onRetryFailed, Modifier.weight(1f).fillMaxHeight())
                    return@forEachIndexed
                }
                AsyncImage(
                    model = pagedRequest(context, novelId, ref, regionOf(pi), widthPx / sp.count, heightPx),
                    contentDescription = pageDescription(pageCounts, ref, sp.part),
                    colorFilter = mangaImageFilter(vs),
                    contentScale = ContentScale.Fit,
                    // In a pair the two pages meet at the gutter.
                    alignment = when {
                        sp.count == 1 -> Alignment.Center
                        k == 0 -> Alignment.CenterEnd
                        else -> Alignment.CenterStart
                    },
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )
            }
        }
    }
}

/** Visible region per page index of [unit]; a pair shares one vertical range so both pages draw at the same height. */
private fun unitRegions(state: MangaReaderUiState.Ready, unit: Spread, rtl: Boolean, crops: Map<String, PageRegion?>): Map<Int, PageRegion> {
    val idx = (unit.first..unit.last).filter { !state.isPlaceholder(it) }
    val raw = idx.map { regionFor(state.pages[it], unit.part, rtl, crops[state.pages[it].fileName], false) }
    val aligned = alignPairRegions(raw, idx.map { state.pages[it].height })
    return idx.zip(aligned).toMap()
}

/**
 * Page still loading (a ring, with progress once the size is known) or failed (the reason, Retry, and
 * "Retry failed pages" when more than one page failed).
 */
@Composable
private fun PagePlaceholder(
    pageNumber: Int,
    load: PageLoad,
    failedCount: Int,
    onRetry: () -> Unit,
    onRetryFailed: () -> Unit,
    modifier: Modifier
) {
    Box(modifier.background(Color(0xFF101010)), contentAlignment = Alignment.Center) {
        when (load) {
            is PageLoad.Failed -> Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Page $pageNumber could not load", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                Text(load.message, color = Color.White, textAlign = TextAlign.Center)
                if (load.retryable) TextButton(onClick = onRetry) { Text("Retry") }
                if (load.retryable && failedCount > 1) TextButton(onClick = onRetryFailed) { Text("Retry failed pages") }
            }
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val progress = (load as? PageLoad.Loading)?.progress
                val ringModifier = Modifier.semantics {
                    contentDescription = "Loading page $pageNumber"
                    if (progress != null) progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
                }
                if (progress != null) CircularProgressIndicator(progress = { progress }, modifier = ringModifier)
                else CircularProgressIndicator(modifier = ringModifier)
                Spacer(Modifier.height(8.dp))
                Text("$pageNumber", color = Color.White.copy(alpha = 0.5f), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Size to decode a whole page at when shown fitted to the screen: twice the fitted size, headroom for zoom. */
private fun pagedDecodeSize(region: PageRegion, widthPx: Int, heightPx: Int): Pair<Int, Int> {
    val scale = min(widthPx.toFloat() / region.width, heightPx.toFloat() / region.height)
    val w = max(1, (region.width * scale * 2).roundToInt())
    val h = max(1, (region.height * scale * 2).roundToInt())
    return w to h
}

/** Request for the visible [region] of a page shown fitted in a [boxW] x [boxH] box. */
private fun pagedRequest(context: Context, novelId: String, ref: MangaPageRef, region: PageRegion, boxW: Int, boxH: Int): ImageRequest {
    val (w, h) = pagedDecodeSize(region, boxW, boxH)
    val right = if (region.left == 0 && region.right == ref.width) -1 else region.right
    return pageRequest(context, novelId, ref, SliceRange(region.top, region.bottom), w, h, region.left, right)
}

// ───────────────────────────── Shared ─────────────────────────────

internal fun pageRequest(
    context: Context,
    novelId: String,
    ref: MangaPageRef,
    slice: SliceRange,
    widthPx: Int,
    heightPx: Int,
    left: Int = 0,
    right: Int = -1
): ImageRequest {
    val file = mangaPageFile(context.filesDir, novelId, ref.fileName)
    return ImageRequest.Builder(context)
        .data(PageSlice(file, slice.top, slice.bottom, left, right))
        .size(Size(widthPx, heightPx))
        .diskCachePolicy(CachePolicy.DISABLED)
        .crossfade(false)
        .build()
}

/**
 * Tap detector for the thirds layout (the action is already direction-resolved) plus double-tap zoom.
 * At 1x a side-zone tap acts the moment the finger lifts; only the centre zone waits out the double-tap
 * timeout (menu toggle vs. zoom in). Zoomed, a double tap anywhere resets the zoom and side taps do
 * nothing, so a tap never turns the page under a zoomed view.
 */
private fun Modifier.mangaTaps(
    zoom: MangaZoomState,
    mode: MangaReaderMode,
    vs: MangaViewSettings,
    aspect: Float?,
    lockY: Boolean,
    panelMode: () -> Boolean = { false },
    onLongPress: ((Offset) -> Unit)? = null,
    onTap: (MangaTap) -> Unit
): Modifier = composed {
    // The gesture loop restarts only when its real inputs change; callbacks (which capture page state) are read fresh.
    val latestLongPress by rememberUpdatedState(onLongPress)
    val latestTap by rememberUpdatedState(onTap)
    val latestPanelMode by rememberUpdatedState(panelMode)
    val hasLongPress = onLongPress != null
    pointerInput(zoom, mode, vs.tapLayout, vs.tapInvert, aspect, lockY, hasLongPress) {
    awaitEachGesture {
        val first = awaitFirstDown()
        var up: androidx.compose.ui.input.pointer.PointerInputChange? = null
        var cancelled = false
        val released = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            up = waitForUpOrCancellation()
            cancelled = up == null
        } != null
        if (!released && hasLongPress) {
            // Held past the long-press timeout without moving: a page menu, never a tap.
            latestLongPress?.invoke(first.position)
            waitForUpOrCancellation()?.consume()
            return@awaitEachGesture
        }
        val lift = (if (released) up else waitForUpOrCancellation()) ?: return@awaitEachGesture
        if (cancelled) return@awaitEachGesture
        val action = mangaTapAction(
            xFrac = lift.position.x / size.width,
            yFrac = lift.position.y / size.height,
            mode = mode,
            layout = vs.tapLayout,
            invert = vs.tapInvert
        )
        // A panel step zooms in on purpose: side taps keep stepping instead of waiting for a double tap.
        val zoomed = zoom.zoomed && !latestPanelMode()
        if (tapActsImmediately(action, zoomed)) {
            lift.consume()
            latestTap(action)
            return@awaitEachGesture
        }
        lift.consume()
        var dragged = false
        val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
            awaitFirstDown()
            waitForUpOrCancellation().also { if (it == null) dragged = true }
        }
        // A second touch that became a drag is a scroll, not a tap: never act on it.
        if (dragged) return@awaitEachGesture
        if (second != null) {
            second.consume()
            if (doubleTapActs(action, zoomed)) {
                zoom.toggle(
                    second.position, size.width.toFloat(), size.height.toFloat(), aspect, lockY,
                    level = vs.doubleTapLevel.toFloat(),
                    start = if (mode == MangaReaderMode.WEBTOON) null else vs.zoomStart,
                    rtl = mode == MangaReaderMode.PAGED_RTL
                )
            }
        } else if (deferredTapActs(action)) {
            latestTap(action)
        }
    }
}
}

/** Volume up = previous, volume down = next (swapped by [invert]), only while the setting is on. */
@Composable
private fun VolumeKeys(enabled: Boolean, invert: Boolean, onKey: suspend (forward: Boolean) -> Unit) {
    if (!enabled) return
    val app = LocalContext.current.applicationContext as? NovelReaderApplication ?: return
    val latest by rememberUpdatedState(onKey)
    LaunchedEffect(Unit) {
        app.volumeKeyEvents.collect { event ->
            latest(volumeKeyForward(event == VolumeKeyEvent.DOWN, invert))
        }
    }
}
