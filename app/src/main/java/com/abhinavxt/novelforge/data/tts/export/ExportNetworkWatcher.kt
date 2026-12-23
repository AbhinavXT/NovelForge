package com.abhinavxt.novelforge.data.tts.export

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Decides when a capability callback is worth a resume: only when a network *becomes* validated or *becomes* unmetered
 * (capability callbacks also fire for signal-strength changes), and at most once per [minIntervalMs].
 */
class NetworkResumeGate(private val minIntervalMs: Long = 30_000L, private val clock: () -> Long = System::currentTimeMillis) {
    private data class State(val validated: Boolean, val unmetered: Boolean)
    private val seen = HashMap<Any, State>()
    private var lastResume = Long.MIN_VALUE

    /** Records the network's state; true if this is a transition that matters. */
    @Synchronized
    fun onCapabilities(id: Any, validated: Boolean, unmetered: Boolean): Boolean {
        val prev = seen.put(id, State(validated, unmetered))
        return validated && (prev == null || !prev.validated || (unmetered && !prev.unmetered))
    }

    @Synchronized fun onLost(id: Any) { seen.remove(id) }

    /** True (and starts a new interval) if enough time passed since the last resume. */
    @Synchronized
    fun tryAcquire(): Boolean {
        val now = clock()
        if (lastResume != Long.MIN_VALUE && now - lastResume < minIntervalMs) return false
        lastResume = now
        return true
    }
}

/**
 * Re-queues export jobs that were parked with WAITING(NETWORK) when a validated network (unmetered, if Wi-Fi-only is on)
 * becomes available. Registered once for the life of the app process, like the other Application-level monitors.
 */
class ExportNetworkWatcher(
    context: Context,
    private val scope: CoroutineScope,
    private val queue: AudioExportQueue,
    private val wifiOnly: () -> Boolean,
    private val gate: NetworkResumeGate = NetworkResumeGate(),
    private val debounceMs: Long = 2_000L,
) {
    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var pending: Job? = null
    @Volatile private var unmetered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val free = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            if (!gate.onCapabilities(network, validated, free)) return
            unmetered = free
            schedule()
        }

        override fun onLost(network: Network) { gate.onLost(network) }
    }

    @Synchronized
    private fun schedule() {
        pending?.cancel()
        pending = scope.launch {
            delay(debounceMs)
            if (gate.tryAcquire()) runCatching { queue.resumeNetwork(unmetered, wifiOnly()) }
        }
    }

    fun start() {
        try { cm?.registerDefaultNetworkCallback(callback) } catch (_: Exception) { /* no connectivity service */ }
    }
}
