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
import androidx.compose.ui.semantics.stateDescription
import com.abhinavxt.novelforge.data.manga.PageLoad
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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

/** What auto-scroll needs to know about a page: usable, still on its way, or given up. */
internal enum class AutoPageState { READY, LOADING, FAILED }

internal fun autoPageState(load: PageLoad?): AutoPageState = when (load) {
    null, is PageLoad.Ready -> AutoPageState.READY
    is PageLoad.Failed -> AutoPageState.FAILED
    else -> AutoPageState.LOADING
}

/** A spread is as bad as its worst page. */
internal fun autoSpreadState(parts: List<AutoPageState>): AutoPageState = when {
    AutoPageState.FAILED in parts -> AutoPageState.FAILED
    AutoPageState.LOADING in parts -> AutoPageState.LOADING
    else -> AutoPageState.READY
}

/** Webtoon: what to do given the last visible item, and the one about to enter at its edge. */
internal enum class WebtoonAutoStep { SCROLL, WAIT, STOP }

internal fun webtoonAutoStep(last: AutoPageState, next: AutoPageState, lastEndsInViewport: Boolean): WebtoonAutoStep = when {
    last == AutoPageState.FAILED || (next == AutoPageState.FAILED && lastEndsInViewport) -> WebtoonAutoStep.STOP
    last == AutoPageState.LOADING || (next == AutoPageState.LOADING && lastEndsInViewport) -> WebtoonAutoStep.WAIT
    else -> WebtoonAutoStep.SCROLL
}

/** Paged: what to do once the timer fires on [currentPage]. */
internal enum class PagedAutoStep { WAIT, TURN, END, STOP }

internal fun pagedAutoStep(currentPage: Int, pageTotal: Int, next: AutoPageState): PagedAutoStep = when {
    currentPage >= pageTotal - 1 -> PagedAutoStep.END
    next == AutoPageState.FAILED -> PagedAutoStep.STOP
    next == AutoPageState.LOADING -> PagedAutoStep.WAIT
    else -> PagedAutoStep.TURN
}

/** Dwell clock: it holds at zero while a tall page is still scrolling, so the page gets its full interval at the bottom. */
internal fun autoDwellElapsed(elapsedMs: Long, tallBusy: Boolean, tickMs: Long): Long =
    if (tallBusy) 0L else elapsedMs + tickMs

internal enum class AutoEndAction { STOP, ADVANCE }

/** At a chapter's end. Entering one empty chapter is allowed; a second in a row stops, so empty chapters cannot loop. */
internal fun autoEndAction(advance: Boolean, hasNext: Boolean, chapterEmpty: Boolean, emptyHops: Int): AutoEndAction = when {
    !advance || !hasNext -> AutoEndAction.STOP
    chapterEmpty && emptyHops >= 1 -> AutoEndAction.STOP
    else -> AutoEndAction.ADVANCE
}

/** True once a pointer has travelled past [slop]: a drag, not a tap. */
internal fun touchIsDrag(dx: Float, dy: Float, slop: Float): Boolean = dx * dx + dy * dy > slop * slop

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
    /** Consecutive empty chapters entered by auto-advance. */
    var emptyHops = 0
    /** A short message for the screen to show once (auto-scroll stopped on a failed page). */
    var notice by mutableStateOf<String?>(null)

    fun stopWith(message: String) { running = false; notice = message }

    fun changeLevel(v: Int) { level = v.coerceIn(AUTO_SCROLL_MIN_LEVEL, AUTO_SCROLL_MAX_LEVEL); saveLevel(level) }
    fun changeAdvance(v: Boolean) { advance = v; saveAdvance(v) }
}

// ── Effects and UI ─────────────────────────────────────────────────────

private const val START_DELAY_MS = 1500L
private const val PAGE_FAILED_NOTICE = "Auto-scroll stopped: a page failed to load"

/** Reports whether a finger is dragging inside (a tap or a still press is not), without consuming anything. */
internal fun Modifier.trackTouch(onTouch: (Boolean) -> Unit): Modifier = pointerInput(Unit) {
    val slop = viewConfiguration.touchSlop
    awaitPointerEventScope {
        var down: androidx.compose.ui.geometry.Offset? = null
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) { down = null; onTouch(false); continue }
            val origin = down ?: pressed.first().position.also { down = it }
            val c = pressed.first()
            onTouch(pressed.size > 1 || touchIsDrag(c.position.x - origin.x, c.position.y - origin.y, slop))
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
    itemState: (Int) -> AutoPageState,
    onEnd: () -> Unit
) {
    val active = auto.running && !paused
    val level by rememberUpdatedState(auto.level)
    val pageState by rememberUpdatedState(itemState)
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
            if (tail != null) {
                when (webtoonAutoStep(pageState(tail.index), pageState(tail.index + 1), tail.offset + tail.size <= info.viewportEndOffset)) {
                    WebtoonAutoStep.STOP -> { auto.stopWith(PAGE_FAILED_NOTICE); return@LaunchedEffect }
                    WebtoonAutoStep.WAIT -> { delay(200); last = withFrameNanos { it }; carry = 0f; continue }
                    WebtoonAutoStep.SCROLL -> {}
                }
            }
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
    pageState: (Int) -> AutoPageState,
    onEnd: () -> Unit
) {
    val active = auto.running && !paused
    val level by rememberUpdatedState(auto.level)
    val stateOf by rememberUpdatedState(pageState)
    val end by rememberUpdatedState(onEnd)
    // Keyed on the settled page, not the moving one: a turn flips currentPage mid-animation, and relaunching then
    // would cancel the animation and leave the pager between two pages.
    LaunchedEffect(active, pagerState.settledPage, pageTotal) {
        if (!active) return@LaunchedEffect
        var elapsed = 0L
        while (elapsed < autoScrollPageIntervalMs(level)) { delay(100); elapsed = autoDwellElapsed(elapsed, auto.tallBusy, 100) }
        while (true) {
            val page = pagerState.settledPage
            when (pagedAutoStep(page, pageTotal, stateOf(page + 1))) {
                PagedAutoStep.WAIT -> delay(250)
                PagedAutoStep.END -> { end(); return@LaunchedEffect }
                PagedAutoStep.STOP -> { auto.stopWith(PAGE_FAILED_NOTICE); return@LaunchedEffect }
                PagedAutoStep.TURN -> {
                    // Let a started turn finish even if auto-scroll is paused meanwhile; a user drag still preempts it.
                    try { withContext(NonCancellable) { pagerState.animateScrollToPage(page + 1) } }
                    catch (e: CancellationException) { currentCoroutineContext().ensureActive() }
                    return@LaunchedEffect
                }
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
            modifier = Modifier.weight(1f).semantics { stateDescription = "Speed ${auto.level} of $AUTO_SCROLL_MAX_LEVEL" }
        )
        Text("Next ch.", color = content, style = MaterialTheme.typography.labelMedium)
        Switch(
            checked = auto.advance,
            onCheckedChange = { auto.changeAdvance(it) },
            modifier = Modifier.semantics { contentDescription = "Continue into the next chapter" }
        )
    }
}
