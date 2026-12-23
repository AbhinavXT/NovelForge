package com.abhinavxt.novelforge.data.tts.export

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Debounced "reader went quiet" trigger: [onPlaying](false) starts a [quietMs] timer that calls [resume]; any
 * [onPlaying](true) cancels it. Keeps the reader and the export packages apart: the app feeds it the reader's state.
 */
class LowMemoryResumer(
    private val scope: CoroutineScope,
    private val quietMs: Long = 45_000L,
    private val resume: suspend () -> Unit,
) {
    private var pending: Job? = null

    @Synchronized
    fun onPlaying(playing: Boolean) {
        if (playing) {
            pending?.cancel(); pending = null
        } else if (pending?.isActive != true) {
            pending = scope.launch { delay(quietMs); resume() }
        }
    }
}
