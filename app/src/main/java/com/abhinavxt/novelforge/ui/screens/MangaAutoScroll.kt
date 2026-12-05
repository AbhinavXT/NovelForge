package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToInt

// ── Pure helpers (unit-tested) ─────────────────────────────────────────

internal const val AUTO_SCROLL_MIN_LEVEL = 1
internal const val AUTO_SCROLL_MAX_LEVEL = 10

/** Webtoon drift: level 1 is 1.5 screens a minute, level 10 is 15 (one screen in 4 seconds). */
internal fun autoScrollPxPerSecond(level: Int, viewportHeightPx: Int): Float {
    val screensPerMinute = level.coerceIn(AUTO_SCROLL_MIN_LEVEL, AUTO_SCROLL_MAX_LEVEL) * 1.5f
    return viewportHeightPx.coerceAtLeast(0) * screensPerMinute / 60f
}

/** Paged timer: level 1 turns every 11 seconds, level 10 every 2. */
internal fun autoScrollPageIntervalMs(level: Int): Long =
    (11 - (level.coerceIn(AUTO_SCROLL_MIN_LEVEL, AUTO_SCROLL_MAX_LEVEL) - 1)) * 1000L

/** Pixels to carry after a frame: [carry] plus the drift for [dtNanos], with one long frame (a hitch) capped at 100 ms. */
internal fun autoScrollAccumulate(carry: Float, pxPerSecond: Float, dtNanos: Long): Float =
    carry + pxPerSecond * (dtNanos.coerceIn(0L, 100_000_000L) / 1_000_000_000f)

/** Auto-scroll stands still while the user touches the page or any bar or sheet is open. */
internal fun autoScrollPaused(touching: Boolean, barsVisible: Boolean, sheetOpen: Boolean): Boolean =
    touching || barsVisible || sheetOpen

/** Webtoon: hold back while the last visible item, or the one about to enter at its edge, is a page still loading. */
internal fun autoScrollShouldWait(lastIsPlaceholder: Boolean, nextIsPlaceholder: Boolean, lastEndsInViewport: Boolean): Boolean =
    lastIsPlaceholder || (nextIsPlaceholder && lastEndsInViewport)

/** Paged: what to do once the timer fires on [currentPage]. */
internal enum class PagedAutoStep { WAIT, TURN, END }

internal fun pagedAutoStep(currentPage: Int, pageTotal: Int, nextIsPlaceholder: Boolean, tallPageBusy: Boolean): PagedAutoStep = when {
    tallPageBusy -> PagedAutoStep.WAIT
    currentPage >= pageTotal - 1 -> PagedAutoStep.END
    nextIsPlaceholder -> PagedAutoStep.WAIT
    else -> PagedAutoStep.TURN
}

// ── State ──────────────────────────────────────────────────────────────

/** Auto-scroll settings and run flag. Lives above the per-chapter reader so it survives a chapter change. */
internal class MangaAutoScrollState(
    level: Int,
    advance: Boolean,
    private val saveLevel: (Int) -> Unit,
    private val saveAdvance: (Boolean) -> Unit
) {
    var running by mutableStateOf(false)
    var level by mutableStateOf(level)
        private set
    var advance by mutableStateOf(advance)
        private set
    /** True while the current tall fit-width page is still scrolling; the paged timer waits for it. */
    var tallBusy by mutableStateOf(false)

    fun changeLevel(v: Int) { level = v.coerceIn(AUTO_SCROLL_MIN_LEVEL, AUTO_SCROLL_MAX_LEVEL); saveLevel(level) }
    fun changeAdvance(v: Boolean) { advance = v; saveAdvance(v) }
}

// ── Effects and UI ─────────────────────────────────────────────────────

private const val START_DELAY_MS = 1500L

/** Reports whether a finger is down anywhere inside, without consuming anything. */
internal fun Modifier.trackTouch(onTouch: (Boolean) -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            onTouch(event.changes.any { it.pressed })
        }
    }
}

/** Frame-by-frame drift of the webtoon list; calls [onEnd] when the list can scroll no further. */
@Composable
internal fun WebtoonAutoScroll(
    auto: MangaAutoScrollState,
    paused: Boolean,
    listState: LazyListState,
    viewportHeightPx: Int,
    itemIsPlaceholder: (Int) -> Boolean,
    onEnd: () -> Unit
) {
    val active = auto.running && !paused
    val level by rememberUpdatedState(auto.level)
    val isPlaceholder by rememberUpdatedState(itemIsPlaceholder)
    val end by rememberUpdatedState(onEnd)
    LaunchedEffect(active, viewportHeightPx) {
        if (!active) return@LaunchedEffect
        delay(START_DELAY_MS)
        var last = withFrameNanos { it }
        var carry = 0f
        while (true) {
            val now = withFrameNanos { it }
            val dt = now - last
            last = now
            val info = listState.layoutInfo
            val tail = info.visibleItemsInfo.lastOrNull()
            if (tail != null && autoScrollShouldWait(
                    isPlaceholder(tail.index), isPlaceholder(tail.index + 1),
                    tail.offset + tail.size <= info.viewportEndOffset
                )
            ) { carry = 0f; continue }
            if (listState.isScrollInProgress) continue
            if (!listState.canScrollForward) { end(); return@LaunchedEffect }
            carry = autoScrollAccumulate(carry, autoScrollPxPerSecond(level, viewportHeightPx), dt)
            val whole = carry.toInt()
            if (whole >= 1) {
                carry -= whole
                scrollOrYield(listState, whole.toFloat())
            }
        }
    }
}

/** A user fling can preempt our scroll; that is not a reason to end the drift. */
private suspend fun scrollOrYield(state: ScrollableState, px: Float) {
    try { state.scrollBy(px) } catch (e: CancellationException) { currentCoroutineContext().ensureActive() }
}

/** Timer for the pagers: waits the interval on each page, then turns to the next, or calls [onEnd] on the last. */
@Composable
internal fun PagedAutoScroll(
    auto: MangaAutoScrollState,
    paused: Boolean,
    pagerState: PagerState,
    pageTotal: Int,
    pageIsPlaceholder: (Int) -> Boolean,
    onEnd: () -> Unit
) {
    val active = auto.running && !paused
    val level by rememberUpdatedState(auto.level)
    val isPlaceholder by rememberUpdatedState(pageIsPlaceholder)
    val end by rememberUpdatedState(onEnd)
    LaunchedEffect(active, pagerState.currentPage, pageTotal) {
        if (!active) return@LaunchedEffect
        var elapsed = 0L
        while (elapsed < autoScrollPageIntervalMs(level)) { delay(100); elapsed += 100 }
        while (true) {
            val page = pagerState.currentPage
            when (pagedAutoStep(page, pageTotal, isPlaceholder(page + 1), auto.tallBusy)) {
                PagedAutoStep.WAIT -> delay(150)
                PagedAutoStep.END -> { end(); return@LaunchedEffect }
                PagedAutoStep.TURN -> { pagerState.animateScrollToPage(page + 1); return@LaunchedEffect }
            }
        }
    }
}

/** Scrolls a tall fit-width page through before the pager timer is allowed to turn it. */
@Composable
internal fun TallPageAutoScroll(auto: MangaAutoScrollState, active: Boolean, scrollState: androidx.compose.foundation.ScrollState, viewportHeightPx: Int) {
    val level by rememberUpdatedState(auto.level)
    LaunchedEffect(active, viewportHeightPx) {
        if (!active) return@LaunchedEffect
        auto.tallBusy = true
        try {
            delay(START_DELAY_MS)
            var last = withFrameNanos { it }
            var carry = 0f
            while (scrollState.value < scrollState.maxValue) {
                val now = withFrameNanos { it }
                val dt = now - last
                last = now
                if (scrollState.isScrollInProgress) continue
                carry = autoScrollAccumulate(carry, autoScrollPxPerSecond(level, viewportHeightPx), dt)
                val whole = carry.toInt()
                if (whole >= 1) { carry -= whole; scrollOrYield(scrollState, whole.toFloat()) }
            }
        } finally {
            auto.tallBusy = false
        }
    }
}

/** Speed slider and next-chapter switch, shown in the bottom bar. */
@Composable
internal fun MangaAutoScrollPanel(auto: MangaAutoScrollState) {
    val content = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Auto-scroll", color = content, style = MaterialTheme.typography.labelMedium)
        Slider(
            value = auto.level.toFloat(),
            onValueChange = { auto.changeLevel(it.roundToInt()) },
            valueRange = AUTO_SCROLL_MIN_LEVEL.toFloat()..AUTO_SCROLL_MAX_LEVEL.toFloat(),
            steps = AUTO_SCROLL_MAX_LEVEL - AUTO_SCROLL_MIN_LEVEL - 1,
            modifier = Modifier.weight(1f).semantics { contentDescription = "Auto-scroll speed ${auto.level} of $AUTO_SCROLL_MAX_LEVEL" }
        )
        Text("Next ch.", color = content, style = MaterialTheme.typography.labelMedium)
        Switch(
            checked = auto.advance,
            onCheckedChange = { auto.changeAdvance(it) },
            modifier = Modifier.semantics { contentDescription = "Continue into the next chapter" }
        )
    }
}
