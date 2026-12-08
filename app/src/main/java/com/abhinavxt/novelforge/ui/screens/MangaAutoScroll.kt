package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import android.os.SystemClock
import androidx.compose.runtime.Composable
import com.abhinavxt.novelforge.util.Logger
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.abhinavxt.novelforge.data.manga.PageLoad
import com.abhinavxt.novelforge.data.manga.StripCard
import com.abhinavxt.novelforge.data.manga.StripCardKind
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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

/** What a chapter-boundary card at the bottom of the strip asks of the webtoon drift. */
internal enum class AutoCardAction { NONE, WAIT, STOP_TAIL_FAILED, STOP_CHAPTER_END }

/**
 * [kind] is the card that is the last visible item (null for a page), [cardEndsInViewport] whether its bottom is on
 * screen. A loading or not yet appended tail waits; a failed tail stops; a divider stops when "continue into the next
 * chapter" is off. The end card needs no entry: the list cannot scroll further, so the end handler stops.
 */
internal fun autoCardAction(kind: StripCardKind?, advance: Boolean, cardEndsInViewport: Boolean): AutoCardAction = when {
    kind == null || !cardEndsInViewport -> AutoCardAction.NONE
    kind == StripCardKind.TAIL_LOADING || kind == StripCardKind.TAIL_NEXT -> AutoCardAction.WAIT
    kind == StripCardKind.TAIL_FAILED -> AutoCardAction.STOP_TAIL_FAILED
    kind == StripCardKind.DIVIDER && !advance -> AutoCardAction.STOP_CHAPTER_END
    else -> AutoCardAction.NONE
}

/** [scrollPx] to apply this frame, then stop auto-scroll when [stop]. */
internal data class DividerBrake(val scrollPx: Int, val stop: Boolean)

/**
 * "Continue into the next chapter" is off and a chapter divider is on screen: let the drift carry on only until the
 * divider's bottom reaches the viewport's bottom edge (the next chapter's first page starts right below it, with no
 * spacing), clamping the frame's step so it can never overshoot, and stop there.
 */
internal fun dividerBrake(dividerBottomPx: Int, viewportEndPx: Int, scrollPx: Int): DividerBrake {
    val remaining = dividerBottomPx - viewportEndPx
    return when {
        remaining <= 0 -> DividerBrake(0, true)
        scrollPx >= remaining -> DividerBrake(remaining, true)
        else -> DividerBrake(scrollPx, false)
    }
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

// ── Pause model (pure, unit-tested) ────────────────────────────────────

/** Why auto-scroll is standing still while it is on. Several can hold at once; it moves only when none does. */
internal enum class PauseReason { BARS, SHEET, TOUCH, PAGE_MENU, LIFECYCLE }

/** Pause between closing the settings sheet and the first movement, so the sheet is gone before the page drifts. */
internal const val AUTO_RESUME_DELAY_MS = 600L

/** [running] is the user's intent; [reasons] are what currently holds it still; [resumeAtMs] is a pending post-sheet delay. */
internal data class AutoScrollMachine(
    val running: Boolean = false,
    val reasons: Set<PauseReason> = emptySet(),
    val resumeAtMs: Long? = null
) {
    val active: Boolean get() = running && reasons.isEmpty() && resumeAtMs == null
    val paused: Boolean get() = running && !active
}

internal sealed interface AutoEvent {
    data object Start : AutoEvent
    data object Stop : AutoEvent
    data object BarsShown : AutoEvent
    data object BarsHidden : AutoEvent
    data object SheetOpened : AutoEvent
    /** [resume] is true for the settings sheet: bars go away and movement restarts after [AUTO_RESUME_DELAY_MS]. */
    data class SheetClosed(val resume: Boolean, val nowMs: Long) : AutoEvent
    data class Touch(val down: Boolean) : AutoEvent
    data object PageMenuOpened : AutoEvent
    data object PageMenuClosed : AutoEvent
    data object LifecyclePaused : AutoEvent
    data object LifecycleResumed : AutoEvent
    /** ON_STOP: a configuration change (rotation) keeps running, real backgrounding stops. */
    data class Stopped(val changingConfigurations: Boolean) : AutoEvent
    data class Tick(val nowMs: Long) : AutoEvent
    /** The reader that raised the reasons is gone; its reasons go with it, the run flag stays. */
    data object ReaderLeft : AutoEvent
}

internal fun reduceAutoScroll(m: AutoScrollMachine, e: AutoEvent): AutoScrollMachine = when (e) {
    AutoEvent.Start -> m.copy(running = true, resumeAtMs = null)
    AutoEvent.Stop -> m.copy(running = false, resumeAtMs = null)
    AutoEvent.BarsShown -> m.copy(reasons = m.reasons + PauseReason.BARS)
    AutoEvent.BarsHidden -> m.copy(reasons = m.reasons - PauseReason.BARS)
    AutoEvent.SheetOpened -> m.copy(reasons = m.reasons + PauseReason.SHEET, resumeAtMs = null)
    is AutoEvent.SheetClosed ->
        if (e.resume && m.running) m.copy(reasons = m.reasons - PauseReason.SHEET - PauseReason.BARS, resumeAtMs = e.nowMs + AUTO_RESUME_DELAY_MS)
        else m.copy(reasons = m.reasons - PauseReason.SHEET)
    is AutoEvent.Touch -> m.copy(reasons = if (e.down) m.reasons + PauseReason.TOUCH else m.reasons - PauseReason.TOUCH)
    AutoEvent.PageMenuOpened -> m.copy(running = false, reasons = m.reasons + PauseReason.PAGE_MENU, resumeAtMs = null)
    AutoEvent.PageMenuClosed -> m.copy(reasons = m.reasons - PauseReason.PAGE_MENU)
    AutoEvent.LifecyclePaused -> m.copy(reasons = m.reasons + PauseReason.LIFECYCLE)
    AutoEvent.LifecycleResumed -> m.copy(reasons = m.reasons - PauseReason.LIFECYCLE)
    is AutoEvent.Stopped -> if (e.changingConfigurations) m else m.copy(running = false, resumeAtMs = null)
    is AutoEvent.Tick -> if (m.resumeAtMs != null && e.nowMs >= m.resumeAtMs) m.copy(resumeAtMs = null) else m
    AutoEvent.ReaderLeft -> m.copy(reasons = emptySet(), resumeAtMs = null)
}

/** Top-bar button: Start when off, Resume when on but held still (tap hides the bars), Stop while moving. */
internal enum class AutoButtonState { START, RESUME, STOP }

internal fun autoButtonState(m: AutoScrollMachine): AutoButtonState = when {
    !m.running -> AutoButtonState.START
    m.paused -> AutoButtonState.RESUME
    else -> AutoButtonState.STOP
}

/** What a tick of either driver asks its caller to do. */
internal enum class AutoDecision { CONTINUE, WAIT, TURN, END, STOP }

internal data class WebtoonTick(val scrollPx: Int, val carry: Float, val decision: AutoDecision)

/** One webtoon frame: the whole pixels to scroll now, the fraction to carry, and what to do at the edges. */
internal fun webtoonTick(
    carry: Float, dtNanos: Long, level: Int, viewportHeightPx: Int, step: WebtoonAutoStep, canScrollForward: Boolean
): WebtoonTick = when {
    step == WebtoonAutoStep.STOP -> WebtoonTick(0, 0f, AutoDecision.STOP)
    step == WebtoonAutoStep.WAIT -> WebtoonTick(0, 0f, AutoDecision.WAIT)
    !canScrollForward -> WebtoonTick(0, 0f, AutoDecision.END)
    else -> {
        val total = autoScrollAccumulate(carry, autoScrollPxPerSecond(level, viewportHeightPx), dtNanos)
        val whole = total.toInt()
        WebtoonTick(whole, total - whole, AutoDecision.CONTINUE)
    }
}

internal data class PagedTick(val elapsedMs: Long, val decision: AutoDecision)

/**
 * One paged timer step. The dwell time is kept by the caller per page, so a pause does not restart it; it is not reset
 * by a turn either (the page change does that), so a turn that was interrupted is simply tried again.
 */
internal fun pagedTick(elapsedMs: Long, dtMs: Long, tallBusy: Boolean, level: Int, step: PagedAutoStep): PagedTick {
    val interval = autoScrollPageIntervalMs(level)
    val elapsed = autoDwellElapsed(elapsedMs, tallBusy, dtMs).coerceAtMost(interval)
    if (elapsed < interval) return PagedTick(elapsed, AutoDecision.CONTINUE)
    val decision = when (step) {
        PagedAutoStep.WAIT -> AutoDecision.WAIT
        PagedAutoStep.TURN -> AutoDecision.TURN
        PagedAutoStep.END -> AutoDecision.END
        PagedAutoStep.STOP -> AutoDecision.STOP
    }
    return PagedTick(elapsed, decision)
}

/** Caption under the speed slider. */
internal fun autoScrollCaption(level: Int, paged: Boolean): String =
    if (paged) "${autoScrollPageIntervalMs(level) / 1000} s per page"
    else "≈ 1 screen / ${(40f / level.coerceIn(AUTO_SCROLL_MIN_LEVEL, AUTO_SCROLL_MAX_LEVEL)).roundToInt()} s"

// ── State ──────────────────────────────────────────────────────────────

/** Auto-scroll settings and run state. Lives above the per-chapter reader so it survives a chapter change. */
internal class MangaAutoScrollState(
    level: Int,
    advance: Boolean,
    private val saveLevel: (Int) -> Unit,
    private val saveAdvance: (Boolean) -> Unit,
    running: Boolean = false
) {
    var machine by mutableStateOf(AutoScrollMachine(running = running))
        private set
    val running: Boolean get() = machine.running
    val active: Boolean get() = machine.active
    var level by mutableStateOf(level)
        private set
    var advance by mutableStateOf(advance)
        private set
    /** True while the current tall fit-width page is still scrolling; the paged timer waits for it. */
    var tallBusy by mutableStateOf(false)
    /** True while the drivers wait for the next page to load; the screen shows a pill. */
    var waiting by mutableStateOf(false)
    /** Consecutive empty chapters entered by auto-advance. */
    var emptyHops = 0
    /** A fresh Start waits a moment before the first movement; a resume does not. */
    var startDelayPending = false
    /** Paged dwell time on [dwellPage]; kept here so a pause or a rebuilt effect does not restart the interval. */
    var dwellPage = -1
    var dwellMs = 0L
    /** Key of the divider card auto-scroll last stopped at, so starting again there carries on instead of stopping at once. */
    var stoppedAtCard: String? = null
    /** A short message for the screen to show once (auto-scroll stopped on a failed page). */
    var notice by mutableStateOf<String?>(null)

    fun dispatch(event: AutoEvent) {
        val before = machine
        val after = reduceAutoScroll(before, event)
        if (after == before) return
        machine = after
        if (after.running != before.running || after.active != before.active) {
            Logger.d("MangaAuto", "$event -> running=${after.running} active=${after.active} reasons=${after.reasons} resumeAt=${after.resumeAtMs}")
        }
    }

    /** True from a chapter-end advance being asked for until the next reader is on screen; repeated ends meanwhile are ignored. */
    var advanceInFlight = false

    /** Forgets the paged dwell clock: a new run, a new chapter or a new mode starts its interval afresh. */
    fun resetDwell() { dwellPage = -1; dwellMs = 0L }

    /** A reader for a (new) chapter is on screen: an advance that was under way has landed. */
    fun chapterShown() { advanceInFlight = false; resetDwell() }

    /**
     * The reader reached the end of its chapter. Null while an earlier advance is still opening the next chapter
     * (the 1 s retry of the drivers must neither count as another empty hop nor stop a slow open).
     */
    fun onChapterEnd(hasNext: Boolean, chapterEmpty: Boolean): AutoEndAction? {
        if (advanceInFlight) return null
        val action = autoEndAction(advance, hasNext, chapterEmpty, emptyHops)
        if (action == AutoEndAction.ADVANCE) { emptyHops = if (chapterEmpty) emptyHops + 1 else 0; advanceInFlight = true }
        else emptyHops = 0
        return action
    }

    fun start() { startDelayPending = true; advanceInFlight = false; resetDwell(); dispatch(AutoEvent.Start) }
    fun stop() { dispatch(AutoEvent.Stop); waiting = false; advanceInFlight = false }
    fun stopWith(message: String) { stop(); notice = message }

    fun changeLevel(v: Int) { level = v.coerceIn(AUTO_SCROLL_MIN_LEVEL, AUTO_SCROLL_MAX_LEVEL); saveLevel(level) }
    fun changeAdvance(v: Boolean) { advance = v; saveAdvance(v) }
}

// ── Effects ────────────────────────────────────────────────────────────

private const val START_DELAY_MS = 1500L
private const val PAGED_TICK_MS = 100L
private const val PAGE_FAILED_NOTICE = "Auto-scroll stopped: a page failed to load"
internal const val NEXT_FAILED_NOTICE = "Auto-scroll stopped: the next chapter failed to load"
internal const val CHAPTER_END_NOTICE = "Auto-scroll stopped at chapter end"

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

/** Clears the post-sheet delay once it is due. */
@Composable
internal fun AutoScrollResumeEffect(auto: MangaAutoScrollState) {
    val resumeAt = auto.machine.resumeAtMs
    LaunchedEffect(resumeAt) {
        if (resumeAt == null) return@LaunchedEffect
        delay((resumeAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        auto.dispatch(AutoEvent.Tick(SystemClock.elapsedRealtime()))
    }
}

/** Frame-by-frame drift of the webtoon list; calls [onEnd] when the list can scroll no further. Runs for as long as it is active. */
@Composable
internal fun WebtoonAutoScroll(
    auto: MangaAutoScrollState,
    listState: LazyListState,
    viewportHeightPx: Int,
    itemState: (Int) -> AutoPageState,
    cardAt: (Int) -> StripCard? = { null },
    onEnd: () -> Unit
) {
    val active = auto.active
    val height by rememberUpdatedState(viewportHeightPx)
    val pageState by rememberUpdatedState(itemState)
    val card by rememberUpdatedState(cardAt)
    val end by rememberUpdatedState(onEnd)
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        try {
            if (auto.startDelayPending) { delay(START_DELAY_MS); auto.startDelayPending = false }
            var last = withFrameNanos { it }
            var carry = 0f
            while (true) {
                val now = withFrameNanos { it }
                val dt = now - last
                last = now
                if (listState.isScrollInProgress) continue
                val info = listState.layoutInfo
                val tail = info.visibleItemsInfo.lastOrNull()
                val lastCard = tail?.let { card(it.index) }
                val cardAction = if (tail == null) AutoCardAction.NONE
                else autoCardAction(lastCard?.kind, auto.advance, tail.offset + tail.size <= info.viewportEndOffset)
                if (cardAction == AutoCardAction.STOP_TAIL_FAILED) { auto.stopWith(NEXT_FAILED_NOTICE); return@LaunchedEffect }
                if (cardAction == AutoCardAction.STOP_CHAPTER_END && lastCard != null && auto.stoppedAtCard != lastCard.key) {
                    auto.stoppedAtCard = lastCard.key
                    auto.stopWith(CHAPTER_END_NOTICE)
                    return@LaunchedEffect
                }
                val step = if (tail == null) WebtoonAutoStep.SCROLL
                else if (cardAction == AutoCardAction.WAIT) WebtoonAutoStep.WAIT
                else webtoonAutoStep(pageState(tail.index), pageState(tail.index + 1), tail.offset + tail.size <= info.viewportEndOffset)
                val tick = webtoonTick(carry, dt, auto.level, height, step, listState.canScrollForward)
                carry = tick.carry
                auto.waiting = tick.decision == AutoDecision.WAIT
                when (tick.decision) {
                    AutoDecision.STOP -> { auto.stopWith(PAGE_FAILED_NOTICE); return@LaunchedEffect }
                    AutoDecision.WAIT -> { delay(200); last = withFrameNanos { it } }
                    AutoDecision.END -> {
                        end()
                        // Still active means the end handler did nothing (no next chapter ready yet): look again shortly.
                        delay(1000); last = withFrameNanos { it }
                    }
                    else -> {
                        var px = tick.scrollPx
                        var stopAtDivider: StripCard? = null
                        if (!auto.advance) {
                            val d = info.visibleItemsInfo.firstOrNull { v -> card(v.index)?.let { it.kind == StripCardKind.DIVIDER && it.key != auto.stoppedAtCard } == true }
                            if (d != null) {
                                val brake = dividerBrake(d.offset + d.size, info.viewportEndOffset, px)
                                px = brake.scrollPx
                                if (brake.stop) stopAtDivider = card(d.index)
                            }
                        }
                        if (px >= 1) scrollOrYield(listState, px.toFloat())
                        if (stopAtDivider != null) {
                            auto.stoppedAtCard = stopAtDivider.key
                            auto.stopWith(CHAPTER_END_NOTICE)
                            return@LaunchedEffect
                        }
                    }
                }
            }
        } finally {
            auto.waiting = false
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
    pagerState: PagerState,
    pageTotal: Int,
    pageState: (Int) -> AutoPageState,
    onEnd: () -> Unit
) {
    val active = auto.active
    val total by rememberUpdatedState(pageTotal)
    val stateOf by rememberUpdatedState(pageState)
    val end by rememberUpdatedState(onEnd)
    // Keyed on `active` only; the dwell clock lives in [auto], keyed by the settled page (a turn flips currentPage
    // mid-animation, so the settled one is the page the reader is actually on).
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        try {
            if (auto.startDelayPending) { delay(START_DELAY_MS); auto.startDelayPending = false }
            while (true) {
                delay(PAGED_TICK_MS)
                val page = pagerState.settledPage
                if (auto.dwellPage != page) { auto.dwellPage = page; auto.dwellMs = 0L }
                val tick = pagedTick(auto.dwellMs, PAGED_TICK_MS, auto.tallBusy, auto.level, pagedAutoStep(page, total, stateOf(page + 1)))
                auto.dwellMs = tick.elapsedMs
                auto.waiting = tick.decision == AutoDecision.WAIT
                when (tick.decision) {
                    AutoDecision.TURN -> {
                        // Let a started turn finish even if auto-scroll is paused meanwhile; a user drag still preempts it.
                        try { withContext(NonCancellable) { pagerState.animateScrollToPage(page + 1) } }
                        catch (e: CancellationException) { currentCoroutineContext().ensureActive() }
                    }
                    AutoDecision.END -> { end(); delay(1000) }
                    AutoDecision.STOP -> { auto.stopWith(PAGE_FAILED_NOTICE); return@LaunchedEffect }
                    else -> {}
                }
            }
        } finally {
            auto.waiting = false
        }
    }
}

/** Scrolls a tall fit-width page through before the pager timer is allowed to turn it. */
@Composable
internal fun TallPageAutoScroll(auto: MangaAutoScrollState, active: Boolean, scrollState: androidx.compose.foundation.ScrollState, viewportHeightPx: Int) {
    val height by rememberUpdatedState(viewportHeightPx)
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        auto.tallBusy = true
        try {
            // Wait before the first movement on a page, not again on every resume part-way down.
            if (scrollState.value == 0) delay(START_DELAY_MS)
            var last = withFrameNanos { it }
            var carry = 0f
            while (scrollState.value < scrollState.maxValue) {
                val now = withFrameNanos { it }
                val dt = now - last
                last = now
                if (scrollState.isScrollInProgress) continue
                carry = autoScrollAccumulate(carry, autoScrollPxPerSecond(auto.level, height), dt)
                val whole = carry.toInt()
                if (whole >= 1) { carry -= whole; scrollOrYield(scrollState, whole.toFloat()) }
            }
        } finally {
            auto.tallBusy = false
        }
    }
}
