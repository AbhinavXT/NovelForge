package com.abhinavxt.novelforge.data.tts.export

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Re-queues export jobs that were parked with WAITING(NETWORK) when a validated network (unmetered, if Wi-Fi-only is on)
 * becomes available. Registered once for the life of the app process, like the other Application-level monitors.
 */
class ExportNetworkWatcher(
    context: Context,
    private val scope: CoroutineScope,
    private val queue: AudioExportQueue,
    private val wifiOnly: () -> Boolean,
) {
    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val usable = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (!usable) return
            val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            scope.launch { runCatching { queue.resumeNetwork(unmetered, wifiOnly()) } }
        }
    }

    fun start() {
        try { cm?.registerDefaultNetworkCallback(callback) } catch (_: Exception) { /* no connectivity service */ }
    }
}
