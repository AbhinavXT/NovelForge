package com.abhinavxt.novelforge.ui.screens

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material3.CircularProgressIndicator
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
    onBackClick: () -> Unit
) {
    val context = LocalContext.current
    val preferences = remember { MangaPreferences(context) }
    val viewModel: MangaReaderViewModel = viewModel(
        factory = MangaReaderViewModel.provideFactory(
            novelId, chapterId, targetPage, repository, statsTracker, preferences
        )
    )
    val state by viewModel.state.collectAsState()
    val settings by viewModel.settings.collectAsState()

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when (val s = state) {
            MangaReaderUiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is MangaReaderUiState.Error -> Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(s.message, color = Color.White)
                TextButton(onClick = onBackClick) { Text("Go back") }
            }
            is MangaReaderUiState.Ready -> MangaReaderContent(
                novelId = novelId,
                state = s,
                settings = settings,
                onPosition = viewModel::onPosition,
                onBackClick = onBackClick
            )
        }
    }
}

@Composable
private fun MangaReaderContent(
    novelId: String,
    state: MangaReaderUiState.Ready,
    settings: ReaderSettings,
    onPosition: (index: Int, offset: Float, atEnd: Boolean) -> Unit,
    onBackClick: () -> Unit
) {
    // Spread mode arrives with the zoom task; until then it reads as plain left-to-right paging.
    val mode = if (state.mode == MangaReaderMode.SPREAD) MangaReaderMode.PAGED_LTR else state.mode
    var chromeVisible by remember { mutableStateOf(false) }
    var currentIndex by remember { mutableIntStateOf(state.startIndex) }
    val view = LocalView.current

    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    val reportPosition = rememberUpdatedState { index: Int, offset: Float, atEnd: Boolean ->
        currentIndex = index
        onPosition(index, offset, atEnd)
    }
    val chromeDirection = LocalLayoutDirection.current
    val onTapChrome = { chromeVisible = !chromeVisible }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val widthPx = with(density) { maxWidth.roundToPx() }
        val heightPx = with(density) { maxHeight.roundToPx() }

        // Reading direction is explicit (paged LTR/RTL), so the system locale must not flip pager or taps.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        if (mode == MangaReaderMode.WEBTOON) {
            WebtoonReader(
                novelId = novelId,
                state = state,
                settings = settings,
                widthPx = widthPx,
                heightPx = heightPx,
                onPosition = { i, o, e -> reportPosition.value(i, o, e) },
                onToggleChrome = onTapChrome
            )
        } else {
            PagedReader(
                novelId = novelId,
                state = state,
                mode = mode,
                settings = settings,
                widthPx = widthPx,
                heightPx = heightPx,
                onPosition = { i, o, e -> reportPosition.value(i, o, e) },
                onToggleChrome = onTapChrome
            )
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
                IconButton(onClick = onBackClick) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        state.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (page != null) {
                        val chapterTitle = state.chapterTitles[page.chapterNumber].orEmpty()
                        Text(
                            "Ch. ${page.chapterNumber}" + if (chapterTitle.isNotBlank()) " · $chapterTitle" else "",
                            color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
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
                Text(
                    "Page ${(page?.pageIndex ?: 0) + 1} / $chapterPages",
                    color = Color.White, style = MaterialTheme.typography.labelLarge
                )
            }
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
    settings: ReaderSettings,
    widthPx: Int,
    heightPx: Int,
    onPosition: (Int, Float, Boolean) -> Unit,
    onToggleChrome: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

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
    val logical = remember { floatArrayOf(state.startIndex.toFloat(), state.startOffset) }

    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = targetFor(state.startIndex, state.startOffset).first,
        initialFirstVisibleItemScrollOffset = targetFor(state.startIndex, state.startOffset).second
    )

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

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().mangaTaps(MangaReaderMode.WEBTOON, settings) { tap ->
            when (tap) {
                MangaTap.MENU -> onToggleChrome()
                MangaTap.NEXT -> scope.launch { scrollBy(true) }
                MangaTap.PREVIOUS -> scope.launch { scrollBy(false) }
            }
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

private fun webtoonHeight(item: WebtoonItem, widthPx: Int): Int =
    max(1, sliceDisplayHeight(item.ref.width, item.slice, widthPx).roundToInt())

// ───────────────────────────── Paged ─────────────────────────────

@Composable
private fun PagedReader(
    novelId: String,
    state: MangaReaderUiState.Ready,
    mode: MangaReaderMode,
    settings: ReaderSettings,
    widthPx: Int,
    heightPx: Int,
    onPosition: (Int, Float, Boolean) -> Unit,
    onToggleChrome: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rtl = mode == MangaReaderMode.PAGED_RTL
    val pagerState: PagerState = rememberPagerState(initialPage = state.startIndex) { state.pages.size }

    LaunchedEffect(pagerState) {
        val queued = HashSet<Int>()
        snapshotFlow { pagerState.currentPage }.collect { page ->
            onPosition(page, 0f, page == state.pages.lastIndex)
            val loader = context.imageLoader
            // Neighbours only: the current page is loaded by its own composable.
            for (i in listOf(page - PAGED_PRELOAD, page + PAGED_PRELOAD)) {
                val ref = state.pages.getOrNull(i) ?: continue
                if (!queued.add(i)) continue
                val (w, h) = pagedDecodeSize(ref, widthPx, heightPx)
                loader.enqueue(pageRequest(context, novelId, ref, SliceRange(0, ref.height), w, h))
            }
        }
    }

    val turn: suspend (forward: Boolean) -> Unit = { forward ->
        val target = (pagerState.currentPage + if (forward) 1 else -1).coerceIn(0, state.pages.size - 1)
        pagerState.animateScrollToPage(target)
    }
    VolumeKeys(settings.volumeKeyNavigation) { forward -> turn(forward) }

    HorizontalPager(
        state = pagerState,
        reverseLayout = rtl,
        modifier = Modifier.fillMaxSize().mangaTaps(mode, settings) { tap ->
            when (tap) {
                MangaTap.MENU -> onToggleChrome()
                MangaTap.NEXT -> scope.launch { turn(true) }
                MangaTap.PREVIOUS -> scope.launch { turn(false) }
            }
        },
        key = { state.pages[it].let { p -> "${p.chapterId}:${p.pageIndex}" } }
    ) { index ->
        val ref = state.pages[index]
        val (w, h) = pagedDecodeSize(ref, widthPx, heightPx)
        AsyncImage(
            model = pageRequest(context, novelId, ref, SliceRange(0, ref.height), w, h),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
        )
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

/** Tap detector for the thirds layout; the action is already direction-resolved. */
private fun Modifier.mangaTaps(
    mode: MangaReaderMode,
    settings: ReaderSettings,
    onTap: (MangaTap) -> Unit
): Modifier = pointerInput(mode, settings.tapZoneLayout) {
    detectTapGestures { offset ->
        onTap(
            mangaTapAction(
                xFrac = offset.x / size.width,
                yFrac = offset.y / size.height,
                mode = mode,
                layout = settings.tapZoneLayout
            )
        )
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
