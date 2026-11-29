package com.abhinavxt.novelforge.ui.screens

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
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
import com.abhinavxt.novelforge.data.manga.Spread
import com.abhinavxt.novelforge.data.manga.buildSpreads
import com.abhinavxt.novelforge.data.manga.effectiveMangaMode
import com.abhinavxt.novelforge.data.manga.spreadIndexOf
import com.abhinavxt.novelforge.ui.components.MangaZoomState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import com.abhinavxt.novelforge.data.manga.MangaPreferences
import com.abhinavxt.novelforge.data.manga.MangaReaderMode
import com.abhinavxt.novelforge.data.manga.MangaTap
import com.abhinavxt.novelforge.data.manga.SliceRange
import com.abhinavxt.novelforge.data.manga.computeSlices
import com.abhinavxt.novelforge.data.manga.mangaPageFile
import com.abhinavxt.novelforge.data.manga.mangaTapAction
import com.abhinavxt.novelforge.data.manga.offsetForSlice
import com.abhinavxt.novelforge.data.manga.sliceDisplayHeight
import com.abhinavxt.novelforge.data.manga.webtoonScrollTarget
import com.abhinavxt.novelforge.data.model.ReaderSettings
import com.abhinavxt.novelforge.ui.components.PageSlice
import com.abhinavxt.novelforge.ui.viewmodel.MangaReaderUiState
import com.abhinavxt.novelforge.ui.viewmodel.MangaReaderViewModel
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
    downloadManager: com.abhinavxt.novelforge.data.DownloadManager? = null
) {
    val context = LocalContext.current
    val preferences = remember { MangaPreferences(context) }
    val viewModel: MangaReaderViewModel = viewModel(
        factory = MangaReaderViewModel.provideFactory(
            novelId, chapterId, targetPage, repository, statsTracker, preferences,
            androidx.compose.runtime.remember(context) { com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader(context) }, downloadManager
        )
    )
    val state by viewModel.state.collectAsState()
    val settings by viewModel.settings.collectAsState()

    Box(Modifier.fillMaxSize().background(Color.Black)) {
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
                    if (s.total > 0) "Downloading page ${minOf(s.done + 1, s.total)} of ${s.total}" else "Downloading chapter…",
                    color = Color.White
                )
            }
            is MangaReaderUiState.Error -> Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(s.message, color = Color.White)
                if (s.canRetry) TextButton(onClick = viewModel::retry) { Text("Retry") }
                TextButton(onClick = onBackClick) { Text("Go back") }
            }
            is MangaReaderUiState.Ready -> {
                val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) viewModel.flush()
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                key(s.chapterId) {
                MangaReaderContent(
                novelId = novelId,
                state = s,
                settings = settings,
                onPosition = viewModel::onPosition,
                onSetMode = viewModel::setMode,
                onSpreadOptions = viewModel::setSpreadOptions,
                onBackClick = onBackClick,
                onPreviousChapter = viewModel::previousChapter,
                onNextChapter = viewModel::nextChapter
            )
                }
            }
        }
    }
}

@Composable
private fun MangaReaderContent(
    novelId: String,
    state: MangaReaderUiState.Ready,
    settings: ReaderSettings,
    onPosition: (index: Int, offset: Float, atEnd: Boolean) -> Unit,
    onSetMode: (MangaReaderMode, Boolean, Boolean) -> Unit,
    onSpreadOptions: (rtl: Boolean?, coverAlone: Boolean?, shift: Boolean?, spreadsFit: Boolean) -> Unit,
    onBackClick: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit
) {
    var atEnd by remember { mutableStateOf(false) }
    var chromeVisible by remember { mutableStateOf(false) }
    var showModeSheet by remember { mutableStateOf(false) }
    var currentIndex by remember { mutableIntStateOf(state.startIndex) }
    // Where a (re)built reader opens: follows the reader, but a mode change from the view model wins.
    var start by remember(state.startIndex, state.startOffset) {
        mutableStateOf(state.startIndex to state.startOffset)
    }
    val view = LocalView.current

    // Bars stay hidden while reading and come back with the menu (same behaviour as the text reader).
    DisposableEffect(chromeVisible) {
        val window = (view.context as? android.app.Activity)?.window
            ?: return@DisposableEffect onDispose {}
        val controller = WindowInsetsControllerCompat(window, view)
        if (chromeVisible) {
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

    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    val reportPosition = rememberUpdatedState { index: Int, offset: Float, atEndNow: Boolean ->
        currentIndex = index
        atEnd = atEndNow
        start = index to offset
        onPosition(index, offset, atEndNow)
    }
    val chromeDirection = LocalLayoutDirection.current
    val onTapChrome = { chromeVisible = !chromeVisible }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val widthPx = with(density) { maxWidth.roundToPx() }
        val heightPx = with(density) { maxHeight.roundToPx() }
        val fits = spreadFits(maxWidth.value, maxHeight.value)
        val mode = effectiveMangaMode(state.mode, maxWidth.value, maxHeight.value, state.spreadRtl)
        val spreads = remember(state.pages, mode, state.coverAlone, state.spreadShift) {
            if (mode.isSpread) buildSpreads(state.pages, state.coverAlone, state.spreadShift)
            else state.pages.indices.map { Spread(it, 1) }
        }

        // Reading direction is explicit (paged LTR/RTL), so the system locale must not flip pager or taps.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        key(mode, state.coverAlone, state.spreadShift, state.spreadRtl) {
        if (mode == MangaReaderMode.WEBTOON) {
            WebtoonReader(
                novelId = novelId,
                state = state,
                start = start,
                settings = settings,
                widthPx = widthPx,
                heightPx = heightPx,
                onPosition = { i, o, e -> reportPosition.value(i, o, e) },
                onPageShown = { currentIndex = it },
                onToggleChrome = onTapChrome
            )
        } else {
            PagedReader(
                novelId = novelId,
                state = state,
                spreads = spreads,
                rtl = mode == MangaReaderMode.PAGED_RTL || (mode.isSpread && state.spreadRtl),
                startPage = start.first,
                settings = settings,
                widthPx = widthPx,
                heightPx = heightPx,
                onPosition = { i, o, e -> reportPosition.value(i, o, e) },
                onToggleChrome = onTapChrome
            )
        }
        }
        }

        val page = state.pages.getOrNull(currentIndex)
        val chapterPages = page?.let { p -> state.pages.count { it.chapterNumber == p.chapterNumber } } ?: 0
        CompositionLocalProvider(LocalLayoutDirection provides chromeDirection) {
        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.78f))
                    .statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = leave) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        state.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (page != null) {
                        // Source titles already carry the chapter number ("Ch. 423 [group]"): show one label.
                        val chapterTitle = state.chapterTitles[page.chapterNumber].orEmpty()
                        Text(
                            chapterTitle.ifBlank { "Ch. ${page.chapterNumber}" },
                            color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                IconButton(onClick = { showModeSheet = true }) {
                    Icon(Icons.Default.Settings, contentDescription = "Reading mode", tint = Color.White)
                }
            }
        }
        AnimatedVisibility(
            visible = chromeVisible && page != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Box(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.78f))
                    .navigationBarsPadding().padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()) {
                    if (state.hasPrevious) TextButton(onClick = onPreviousChapter) { Text("Previous") } else Spacer(Modifier.width(1.dp))
                    Text(
                        "Page ${(page?.pageIndex ?: 0) + 1} / $chapterPages",
                        color = Color.White, style = MaterialTheme.typography.labelLarge
                    )
                    if (state.hasNext) TextButton(onClick = onNextChapter) { Text("Next") } else Spacer(Modifier.width(1.dp))
                }
            }
        }
        if (atEnd && state.hasNext && !chromeVisible) {
            Button(
                onClick = onNextChapter,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp)
            ) { Text("Next chapter") }
        }
        if (showModeSheet) {
            MangaModeSheet(
                state = state,
                onDismiss = { showModeSheet = false },
                onSetMode = { m, d -> onSetMode(m, d, fits) },
                onSpreadOptions = { r, c, sh -> onSpreadOptions(r, c, sh, fits) }
            )
        }
        }
    }
}

// ───────────────────────────── Webtoon ─────────────────────────────

private class WebtoonItem(val pageIndex: Int, val sliceIndex: Int, val slice: SliceRange, val ref: MangaPageRef)

@Composable
private fun WebtoonReader(
    novelId: String,
    state: MangaReaderUiState.Ready,
    start: Pair<Int, Float>,
    settings: ReaderSettings,
    widthPx: Int,
    heightPx: Int,
    onPosition: (Int, Float, Boolean) -> Unit,
    onPageShown: (Int) -> Unit,
    onToggleChrome: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zoom = remember { MangaZoomState() }

    // One list item per slice; a page of normal proportions is a single slice.
    val items = remember(state.pages, widthPx, heightPx) {
        state.pages.flatMapIndexed { pi, ref ->
            computeSlices(ref.width, ref.height, widthPx, heightPx)
                .mapIndexed { si, s -> WebtoonItem(pi, si, s, ref) }
        }
    }
    // Per-page first item and displayed slice heights, computed once per items list.
    val firstItemOfPage = remember(items) {
        IntArray(state.pages.size) { -1 }.also { arr ->
            items.forEachIndexed { i, it -> if (arr[it.pageIndex] < 0) arr[it.pageIndex] = i }
        }
    }
    val heightsByPage = remember(items) {
        val out = List(state.pages.size) { ArrayList<Float>() }
        items.forEach { out[it.pageIndex].add(sliceDisplayHeight(it.ref.width, it.slice, widthPx)) }
        out
    }
    fun targetFor(pageIndex: Int, offset: Float): Pair<Int, Int> =
        webtoonScrollTarget(firstItemOfPage[pageIndex], heightsByPage[pageIndex], offset)

    // Logical position (page + fraction), kept so a size change can re-derive the list position.
    val logical = remember { floatArrayOf(start.first.toFloat(), start.second) }

    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = targetFor(start.first, start.second).first,
        initialFirstVisibleItemScrollOffset = targetFor(start.first, start.second).second
    )

    // Drives the "Page N / M" counter: recomputed per scroll frame but changes only when the page does.
    val shownPage by remember(listState, items) {
        derivedStateOf { items.getOrNull(listState.firstVisibleItemIndex)?.pageIndex ?: -1 }
    }
    LaunchedEffect(listState, items) {
        snapshotFlow { shownPage }.collect { if (it >= 0) onPageShown(it) }
    }

    LaunchedEffect(listState, items) {
        // Items were rebuilt (first run or new viewport size): restore from the logical position
        // before observing, so the stale item index is never reported.
        val (restoreIndex, restoreOffset) = targetFor(logical[0].toInt(), logical[1])
        listState.scrollToItem(restoreIndex, restoreOffset)
        snapshotFlow {
            Triple(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, !listState.canScrollForward)
        }.collect { (idx, scrollOffset, atEnd) ->
            val item = items.getOrNull(idx) ?: return@collect
            val offset = offsetForSlice(heightsByPage[item.pageIndex], item.sliceIndex, scrollOffset)
            logical[0] = item.pageIndex.toFloat()
            logical[1] = offset
            onPosition(item.pageIndex, offset, atEnd)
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
                if (!queued.add(i)) continue
                loader.enqueue(pageRequest(context, novelId, item.ref, item.slice, widthPx, webtoonHeight(item, widthPx)))
            }
        }
    }

    val scrollBy: suspend (forward: Boolean) -> Unit = { forward ->
        listState.animateScrollBy((if (forward) 1 else -1) * heightPx * 0.8f)
    }
    VolumeKeys(settings.volumeKeyNavigation) { forward -> scrollBy(forward) }

    // One zoom layer around the whole list: horizontal pan is clamped, vertical drags scroll the list.
    Box(
        Modifier.fillMaxSize().clipToBounds()
            .mangaTaps(zoom, MangaReaderMode.WEBTOON, settings, null, true) { tap ->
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
        modifier = Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom.scale; scaleY = zoom.scale; translationX = zoom.tx
        }
    ) {
        itemsIndexed(items, key = { _, it -> "${it.ref.chapterId}:${it.ref.pageIndex}:${it.sliceIndex}" }) { _, item ->
            AsyncImage(
                model = pageRequest(context, novelId, item.ref, item.slice, widthPx, webtoonHeight(item, widthPx)),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxWidth()
                    .aspectRatio(item.ref.width.toFloat() / item.slice.height)
            )
        }
    }
    }
}

private fun webtoonHeight(item: WebtoonItem, widthPx: Int): Int =
    max(1, sliceDisplayHeight(item.ref.width, item.slice, widthPx).roundToInt())

// ───────────────────────────── Paged ─────────────────────────────

@Composable
private fun PagedReader(
    novelId: String,
    state: MangaReaderUiState.Ready,
    spreads: List<Spread>,
    rtl: Boolean,
    startPage: Int,
    settings: ReaderSettings,
    widthPx: Int,
    heightPx: Int,
    onPosition: (Int, Float, Boolean) -> Unit,
    onToggleChrome: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tapMode = if (rtl) MangaReaderMode.PAGED_RTL else MangaReaderMode.PAGED_LTR
    val pagerState: PagerState = rememberPagerState(initialPage = spreadIndexOf(spreads, startPage)) { spreads.size }
    val zoom = remember { MangaZoomState() }
    // Read through derivedStateOf so the pager recomposes only when this flips, not on every pinch frame.
    val scrollEnabled by remember(zoom) { derivedStateOf { !zoom.zoomed } }

    LaunchedEffect(pagerState) {
        val queued = HashSet<Int>()
        snapshotFlow { pagerState.currentPage }.collect { si ->
            zoom.reset()
            val current = spreads[si]
            onPosition(current.last, 0f, current.last == state.pages.lastIndex)
            val loader = context.imageLoader
            // Neighbouring spreads only: the current one is loaded by its own composable.
            for (n in listOf(spreads.getOrNull(si - PAGED_PRELOAD), spreads.getOrNull(si + PAGED_PRELOAD))) {
                n ?: continue
                for (i in n.first..n.last) {
                    val ref = state.pages[i]
                    if (!queued.add(i)) continue
                    val (w, h) = pagedDecodeSize(ref, widthPx / n.count, heightPx)
                    loader.enqueue(pageRequest(context, novelId, ref, SliceRange(0, ref.height), w, h))
                }
            }
        }
    }

    val turn: suspend (forward: Boolean) -> Unit = { forward ->
        val target = (pagerState.currentPage + if (forward) 1 else -1).coerceIn(0, spreads.size - 1)
        pagerState.animateScrollToPage(target)
    }
    VolumeKeys(settings.volumeKeyNavigation) { forward -> turn(forward) }

    HorizontalPager(
        state = pagerState,
        reverseLayout = rtl,
        // Swiping between pages only at 1x; zoomed, a drag pans the page instead.
        userScrollEnabled = scrollEnabled,
        modifier = Modifier.fillMaxSize(),
        key = { spreads[it].let { sp -> state.pages[sp.first].let { p -> "${p.chapterId}:${p.pageIndex}:${sp.count}" } } }
    ) { si ->
        val sp = spreads[si]
        val indices = (sp.first..sp.last).toList().let { if (rtl) it.reversed() else it }
        val aspect = indices.sumOf { state.pages[it].let { p -> p.width.toDouble() / p.height } }.toFloat()
        Box(
            Modifier.fillMaxSize().clipToBounds()
                .mangaTaps(zoom, tapMode, settings, aspect, false) { tap ->
                    when (tap) {
                        MangaTap.MENU -> onToggleChrome()
                        MangaTap.NEXT -> scope.launch { turn(true) }
                        MangaTap.PREVIOUS -> scope.launch { turn(false) }
                    }
                }
                .mangaZoomGestures(zoom, webtoon = false, aspect = aspect)
                .graphicsLayer {
                    if (si == pagerState.currentPage) {
                        scaleX = zoom.scale; scaleY = zoom.scale
                        translationX = zoom.tx; translationY = zoom.ty
                    }
                }
        ) {
            Row(Modifier.fillMaxSize()) {
                indices.forEachIndexed { k, pi ->
                    val ref = state.pages[pi]
                    val (w, h) = pagedDecodeSize(ref, widthPx / sp.count, heightPx)
                    AsyncImage(
                        model = pageRequest(context, novelId, ref, SliceRange(0, ref.height), w, h),
                        contentDescription = null,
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
}

/** Size to decode a whole page at when shown fitted to the screen: twice the fitted size, headroom for zoom. */
private fun pagedDecodeSize(ref: MangaPageRef, widthPx: Int, heightPx: Int): Pair<Int, Int> {
    val scale = min(widthPx.toFloat() / ref.width, heightPx.toFloat() / ref.height)
    val w = max(1, (ref.width * scale * 2).roundToInt())
    val h = max(1, (ref.height * scale * 2).roundToInt())
    return w to h
}

// ───────────────────────────── Shared ─────────────────────────────

private fun pageRequest(
    context: Context,
    novelId: String,
    ref: MangaPageRef,
    slice: SliceRange,
    widthPx: Int,
    heightPx: Int
): ImageRequest {
    val file = mangaPageFile(context.filesDir, novelId, ref.fileName)
    return ImageRequest.Builder(context)
        .data(PageSlice(file, slice.top, slice.bottom))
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
    settings: ReaderSettings,
    aspect: Float?,
    lockY: Boolean,
    onTap: (MangaTap) -> Unit
): Modifier = pointerInput(zoom, mode, settings.tapZoneLayout, aspect, lockY) {
    awaitEachGesture {
        awaitFirstDown()
        val up = waitForUpOrCancellation() ?: return@awaitEachGesture
        val action = mangaTapAction(
            xFrac = up.position.x / size.width,
            yFrac = up.position.y / size.height,
            mode = mode,
            layout = settings.tapZoneLayout
        )
        val zoomed = zoom.zoomed
        if (tapActsImmediately(action, zoomed)) {
            up.consume()
            onTap(action)
            return@awaitEachGesture
        }
        up.consume()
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
                zoom.toggle(second.position, size.width.toFloat(), size.height.toFloat(), aspect, lockY)
            }
        } else if (deferredTapActs(action)) {
            onTap(action)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MangaModeSheet(
    state: MangaReaderUiState.Ready,
    onDismiss: () -> Unit,
    onSetMode: (MangaReaderMode, Boolean) -> Unit,
    onSpreadOptions: (rtl: Boolean?, coverAlone: Boolean?, shift: Boolean?) -> Unit
) {
    val options = listOf(
        MangaReaderMode.WEBTOON to "Webtoon (vertical scroll)",
        MangaReaderMode.PAGED_RTL to "Paged, right to left",
        MangaReaderMode.PAGED_LTR to "Paged, left to right",
        MangaReaderMode.SPREAD to "Two-page spread"
    )
    // Any spread variant selects the single "Two-page spread" row.
    val selected = { m: MangaReaderMode -> if (m == MangaReaderMode.SPREAD) state.mode.isSpread else state.mode == m }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("Reading mode", style = MaterialTheme.typography.titleMedium)
            options.forEach { (mode, label) ->
                Row(
                    Modifier.fillMaxWidth()
                        .selectable(selected = selected(mode), role = Role.RadioButton) { onSetMode(mode, false); onDismiss() }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = selected(mode), onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(label)
                }
            }
            if (state.mode.isSpread) {
                Text(
                    "Spreads are used when the screen is landscape or wide; otherwise pages show one at a time.",
                    style = MaterialTheme.typography.bodySmall
                )
                SheetSwitch("Right-to-left spreads", state.spreadRtl) { onSpreadOptions(it, null, null) }
                SheetSwitch("Show the cover alone", state.coverAlone) { onSpreadOptions(null, it, null) }
                SheetSwitch("Shift pairing by one page", state.spreadShift) { onSpreadOptions(null, null, it) }
            }
            TextButton(onClick = { onSetMode(state.mode, true); onDismiss() }) { Text("Set as default for new comics") }
        }
    }
}

@Composable
private fun SheetSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** Volume up = previous, volume down = next, only while the setting is on. */
@Composable
private fun VolumeKeys(enabled: Boolean, onKey: suspend (forward: Boolean) -> Unit) {
    if (!enabled) return
    val app = LocalContext.current.applicationContext as? NovelReaderApplication ?: return
    val latest by rememberUpdatedState(onKey)
    LaunchedEffect(Unit) {
        app.volumeKeyEvents.collect { event ->
            latest(event == VolumeKeyEvent.DOWN)
        }
    }
}
