package com.abhinavxt.novelforge.data.recs

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * "More like this" loads shared per book: callers asking for the same book (and the same [variant], the settings that
 * change the result) while a load runs join it instead of starting a second fetch, and receive its partials too.
 * The load runs in [scope], so leaving the screen does not cancel it. Results are written to [cache].
 */
class MoreLikeLoader(
    private val cache: MoreLikeCache,
    private val scope: CoroutineScope = SCOPE,
    /** Shared by every loader of the process, so a recreated screen joins the load its predecessor started. */
    private val running: ConcurrentHashMap<String, Load> = RUNNING
) {
    class Load internal constructor(val result: Deferred<List<RecCandidate>>, val partial: MutableStateFlow<List<RecCandidate>>)

    suspend fun load(
        novelId: String, variant: String = "", onPartial: (List<RecCandidate>) -> Unit = {},
        fetch: suspend (onPartial: (List<RecCandidate>) -> Unit) -> List<RecCandidate>
    ): List<RecCandidate> {
        val key = "$novelId|$variant"
        val load = running.computeIfAbsent(key) {
            val partial = MutableStateFlow<List<RecCandidate>>(emptyList())
            Load(scope.async(start = CoroutineStart.LAZY) {
                try {
                    fetch { partial.value = it }.also { cache.write(novelId, it) }
                } finally {
                    running.remove(key)
                }
            }, partial)
        }
        load.result.start()
        return coroutineScope {
            val watcher = launch {
                load.partial.collect { if (it.isNotEmpty()) try { onPartial(it) } catch (e: CancellationException) { throw e } catch (e: Exception) { } }
            }
            try { load.result.await() } finally { watcher.cancel() }
        }
    }

    private companion object {
        val SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val RUNNING = ConcurrentHashMap<String, Load>()
    }
}
