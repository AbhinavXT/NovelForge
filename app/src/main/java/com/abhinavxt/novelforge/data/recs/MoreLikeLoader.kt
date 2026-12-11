package com.abhinavxt.novelforge.data.recs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import java.util.concurrent.ConcurrentHashMap

/**
 * "More like this" loads shared per book: a fresh cache entry is returned without any request (unless [force]),
 * and callers asking for the same book while a load runs join it instead of starting a second fetch.
 * The load runs in [scope], so leaving the screen does not cancel it; partials go to the first caller's [onPartial] only.
 */
class MoreLikeLoader(
    private val scope: CoroutineScope,
    private val cache: MoreLikeCache,
    /** Shared by every loader of the process, so a recreated screen joins the load its predecessor started. */
    private val running: ConcurrentHashMap<String, Deferred<List<RecCandidate>>> = RUNNING
) {
    suspend fun load(
        novelId: String, force: Boolean = false, onPartial: (List<RecCandidate>) -> Unit = {},
        fetch: suspend (onPartial: (List<RecCandidate>) -> Unit) -> List<RecCandidate>
    ): List<RecCandidate> {
        if (!force) cache.read(novelId)?.let { return it }
        val job = running.computeIfAbsent(novelId) {
            scope.async(start = CoroutineStart.LAZY) {
                try {
                    fetch(onPartial).also { cache.write(novelId, it) }
                } finally {
                    running.remove(novelId)
                }
            }
        }
        job.start()
        return job.await()
    }

    private companion object {
        val RUNNING = ConcurrentHashMap<String, Deferred<List<RecCandidate>>>()
    }
}
