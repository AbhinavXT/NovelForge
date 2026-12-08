package com.abhinavxt.novelforge.ui.viewmodel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Deletes that wait for an Undo. [request] hides a chapter at once and starts a timer in [scope];
 * when it runs out [commit] does the real delete. [undoAll] stops every timer and shows the chapters again.
 *
 * [scope] must outlive the screen: leaving it does not cancel the timers, so a delete still happens.
 */
class PendingDownloadDeletes(
    private val scope: CoroutineScope,
    private val delayMs: Long = UNDO_WINDOW_MS,
    private val commit: suspend (chapterId: String) -> Unit
) {
    private val jobs = HashMap<String, Job>()
    private val _pending = MutableStateFlow<Set<String>>(emptySet())

    /** Chapter ids whose download is hidden and not yet deleted. */
    val pending: StateFlow<Set<String>> = _pending.asStateFlow()

    fun request(chapterId: String) {
        synchronized(jobs) {
            if (jobs.containsKey(chapterId)) return
            _pending.update { it + chapterId }
            jobs[chapterId] = scope.launch {
                delay(delayMs)
                val owned = synchronized(jobs) { jobs.remove(chapterId) != null }
                if (!owned) return@launch
                try {
                    commit(chapterId)
                } finally {
                    _pending.update { it - chapterId }
                }
            }
        }
    }

    /** Cancels every waiting delete; returns how many were restored. */
    fun undoAll(): Int = synchronized(jobs) {
        val restored = jobs.size
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        _pending.value = emptySet()
        restored
    }

    companion object {
        const val UNDO_WINDOW_MS = 5_000L
    }
}
