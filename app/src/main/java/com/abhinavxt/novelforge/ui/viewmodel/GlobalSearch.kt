package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.net.BrowserCheck
import com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

/** Where one source stands in a global search. */
sealed interface SourceSearchStatus {
    object Searching : SourceSearchStatus
    data class Found(val novels: List<NovelPreview>) : SourceSearchStatus
    object Empty : SourceSearchStatus
    object TimedOut : SourceSearchStatus

    /** The site answered with a Cloudflare challenge; global search doesn't wait for the solver. */
    object NeedsBrowserCheck : SourceSearchStatus
    data class Failed(val message: String) : SourceSearchStatus
}

data class SourceSearchResult(
    val sourceId: String,
    val sourceName: String,
    val status: SourceSearchStatus,
)

/**
 * Runs one query against many sources and reports each source as soon as it finishes.
 *
 *  * At most [maxConcurrent] sources run at once; [search] runs on [workContext].
 *  * Each source gets [timeoutMs]. The wait is what times out, not the work: a source stuck
 *    in a blocking read that ignores cancellation is left to finish on its own, and its slot
 *    goes to the next source straight away.
 *  * Sources never start the Cloudflare solve (see [BrowserCheck]); a challenge is reported
 *    as [SourceSearchStatus.NeedsBrowserCheck].
 *  * Cancelling the collector cancels every source still running.
 */
class GlobalSearcher(
    private val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val workContext: CoroutineContext = Dispatchers.IO,
    private val search: suspend (Source, String) -> List<NovelPreview>,
) {

    /** One final [SourceSearchResult] per source, in the order they finish. */
    fun search(sources: List<Source>, query: String): Flow<SourceSearchResult> = channelFlow {
        val work = CoroutineScope(workContext + SupervisorJob())
        val gate = Semaphore(maxConcurrent)
        try {
            coroutineScope {
                sources.forEach { source ->
                    launch {
                        val status = gate.withPermit { searchOne(work, source, query) }
                        send(SourceSearchResult(source.id, source.name, status))
                    }
                }
            }
        } finally {
            work.cancel()
        }
    }

    /**
     * One source, with the same timeout and challenge handling; for a per-source retry. With
     * [probe] false (a row that already needed a browser check) the request may run the one
     * foreground Cloudflare solve, so it gets the solve's time on top of the timeout.
     */
    suspend fun searchOne(source: Source, query: String, probe: Boolean = true): SourceSearchResult {
        val work = CoroutineScope(workContext + SupervisorJob())
        try {
            return SourceSearchResult(source.id, source.name, searchOne(work, source, query, probe))
        } finally {
            work.cancel()
        }
    }

    private suspend fun searchOne(work: CoroutineScope, source: Source, query: String, probed: Boolean = true): SourceSearchStatus {
        val probe = BrowserCheck.Probe()
        // A retry that runs the solve and is still challenged leaves no probe hit, but the host record shows it.
        val challenged = { probe.hit || (!probed && CloudflareInterceptor.wasChallengedRecentlyUrl(source.baseUrl)) }
        val job = work.async { if (probed) withContext(BrowserCheck.element(probe)) { search(source, query) } else search(source, query) }
        return try {
            val novels = withTimeoutOrNull(if (probed) timeoutMs else timeoutMs + SOLVE_BUDGET_MS) { job.await() }
            when {
                novels == null -> {
                    job.cancel()
                    if (challenged()) SourceSearchStatus.NeedsBrowserCheck else SourceSearchStatus.TimedOut
                }
                novels.isNotEmpty() -> SourceSearchStatus.Found(novels)
                challenged() -> SourceSearchStatus.NeedsBrowserCheck
                else -> SourceSearchStatus.Empty
            }
        } catch (e: CancellationException) {
            job.cancel()
            // Ours: the search was cancelled. Otherwise the source threw one of its own.
            currentCoroutineContext().ensureActive()
            if (challenged()) SourceSearchStatus.NeedsBrowserCheck else SourceSearchStatus.Failed(friendlyCatalogError(e))
        } catch (e: Exception) {
            if (challenged()) SourceSearchStatus.NeedsBrowserCheck else SourceSearchStatus.Failed(friendlyCatalogError(e))
        }
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENT = 24
        const val LOW_RAM_MAX_CONCURRENT = 8
        const val DEFAULT_TIMEOUT_MS = 10_000L
        const val SOLVE_BUDGET_MS = 25_000L
    }
}

/** How many sources a global search runs at once: fewer on a low-memory device, where each live request costs real memory. */
fun globalSearchConcurrency(lowRamDevice: Boolean): Int =
    if (lowRamDevice) GlobalSearcher.LOW_RAM_MAX_CONCURRENT else GlobalSearcher.DEFAULT_MAX_CONCURRENT

/**
 * Tells searches apart: [begin] starts a new one and makes every earlier one stale, so late
 * results from a previous query are dropped by [isCurrent].
 */
class SearchGeneration {
    @Volatile private var current = 0

    fun begin(): Int = ++current

    fun current(): Int = current

    /** Invalidates the running search without starting another. */
    fun invalidate() { current++ }

    fun isCurrent(generation: Int): Boolean = generation == current
}

/** A source that couldn't be searched, with what to offer the user. */
data class SourceProblem(
    val sourceId: String,
    val sourceName: String,
    val message: String,
    /** True when opening the source (where the browser check can run) is the fix, not a retry. */
    val needsBrowser: Boolean,
)

/**
 * What the grouped results screen shows. [groups] are pinned sources first, then the rest in the
 * order they answered, so a group never moves once shown (unless a pinned one lands above it).
 */
fun buildGlobalState(
    results: List<SourceSearchResult>,
    pinnedIds: Set<String>,
    typeOf: (sourceId: String) -> String = { "NOVEL" },
    aliases: Map<String, String> = emptyMap(),
    memo: MutableMap<String, String> = HashMap(),
): SearchUiState.SuccessGrouped {
    val found = results.mapNotNull { r ->
        (r.status as? SourceSearchStatus.Found)?.let { SourceResults(r.sourceName, r.sourceId, it.novels) }
    }
    val (pinned, rest) = found.partition { it.sourceId in pinnedIds }
    val problems = results.mapNotNull { r ->
        when (val s = r.status) {
            SourceSearchStatus.TimedOut -> SourceProblem(r.sourceId, r.sourceName, "The source took too long to respond.", false)
            SourceSearchStatus.NeedsBrowserCheck ->
                SourceProblem(r.sourceId, r.sourceName, "The site is asking for a browser check (Cloudflare). Open it to continue.", true)
            is SourceSearchStatus.Failed -> SourceProblem(r.sourceId, r.sourceName, s.message, false)
            else -> null
        }
    }
    return SearchUiState.SuccessGrouped(
        groups = pinned + rest,
        titleGroups = buildTitleGroups(pinned + rest, aliases, typeOf, memo),
        searching = results.count { it.status == SourceSearchStatus.Searching },
        total = results.size,
        problems = problems,
        emptyCount = results.count { it.status == SourceSearchStatus.Empty },
    )
}

/**
 * The one path that turns results into UI state. [request] is cheap and may be called from anywhere and as often as
 * results arrive; a single consumer takes a fresh [snapshot] (on the caller's dispatcher), computes it on [compute]'s
 * dispatcher and hands it to [assign] when [isCurrent] still holds.
 * So a slow computation can never overwrite a newer state, and the last request always ends up shown.
 */
class LatestPublisher<S, R>(
    scope: kotlinx.coroutines.CoroutineScope,
    private val snapshot: () -> S,
    private val compute: suspend (S) -> R,
    private val isCurrent: (S) -> Boolean,
    private val assign: (R) -> Unit,
    computeContext: kotlin.coroutines.CoroutineContext = kotlinx.coroutines.Dispatchers.Default,
) {
    private val requests = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    init {
        scope.launch {
            for (ignored in requests) {
                try {
                    val snap = snapshot()
                    val result = kotlinx.coroutines.withContext(computeContext) { compute(snap) }
                    // Single consumer: a finished result is newer than the one shown, and a queued request recomputes anyway.
                    if (isCurrent(snap)) assign(result)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // One failed computation must not stop later publishes.
                }
            }
        }
    }

    fun request() {
        requests.trySend(Unit)
    }
}
