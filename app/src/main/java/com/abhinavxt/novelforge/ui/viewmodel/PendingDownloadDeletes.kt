package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Deletes that wait for an Undo. [request] hides a chapter at once; every request restarts one shared timer in
 * [scope], so the whole batch is deleted [delayMs] after the last request and each delete gets the full Undo
 * window. [commit] does the real delete. [undoAll] and [restore] bring chapters back while they still wait.
 * A delete that has started cannot be undone.
 *
 * [scope] must outlive the screen: leaving it does not cancel the timer, so the deletes still happen.
 */
class PendingDownloadDeletes(
    private val scope: CoroutineScope,
    private val delayMs: Long = UNDO_WINDOW_MS,
    private val commit: suspend (chapterId: String) -> Unit
) {
    private val lock = Any()
    private val waiting = LinkedHashSet<String>()
    private var inFlight: String? = null
    private var timer: Job? = null
    private val commitMutex = Mutex()
    private val _pending = MutableStateFlow<Set<String>>(emptySet())

    /** Chapter ids whose download is hidden and not yet deleted. */
    val pending: StateFlow<Set<String>> = _pending.asStateFlow()

    private val _undoable = MutableStateFlow(0)

    /** How many deletes can still be undone: those waiting out the window; 0 once the timer has run out and the deletes start. The Undo offer lasts while this is above 0. */
    val undoable: StateFlow<Int> = _undoable.asStateFlow()

    private fun publish() {
        _undoable.value = if (timer != null) waiting.size else 0
        _pending.value = LinkedHashSet(waiting).also { set -> inFlight?.let { set.add(it) } }
    }

    fun request(chapterId: String) {
        synchronized(lock) {
            if (chapterId == inFlight) return
            waiting.add(chapterId)
            timer?.cancel()
            lateinit var job: Job
            job = scope.launch {
                delay(delayMs)
                val batch = synchronized(lock) {
                    if (timer !== job) return@launch
                    timer = null
                    publish()
                    waiting.toList()
                }
                commitMutex.withLock { commitAll(batch) }
            }
            timer = job
            publish()
        }
    }

    private suspend fun commitAll(batch: List<String>) {
        for (id in batch) {
            // Restored (or undone) since the timer ran out: nothing to delete.
            val owned = synchronized(lock) {
                waiting.remove(id).also { if (it) { inFlight = id; publish() } }
            }
            if (!owned) continue
            try {
                commit(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Failed to delete download of chapter $id", e)
            } finally {
                synchronized(lock) { inFlight = null; publish() }
            }
        }
    }

    /** Takes one chapter off the waiting deletes (it was opened, or is downloading again). */
    fun restore(chapterId: String) {
        synchronized(lock) {
            if (waiting.remove(chapterId)) publish()
        }
    }

    /** Cancels every delete still waiting; returns how many were restored. One already running carries on. */
    fun undoAll(): Int = synchronized(lock) {
        val restored = waiting.size
        timer?.cancel()
        timer = null
        waiting.clear()
        publish()
        restored
    }

    companion object {
        const val UNDO_WINDOW_MS = 5_000L
    }
}
