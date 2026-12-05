package com.abhinavxt.novelforge.data.source.plugin

import com.abhinavxt.novelforge.data.source.net.USER_AGENT
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Request headers for covers that came from a source plugin. Image hosts often check the Referer (the
 * source's own site) and some reject unknown User-Agents, so a cover gets the same browser UA the plugin's
 * fetch() uses and a Referer of the plugin's site. A plugin source registers each cover host it hands out;
 * the image loader asks here before sending. Hosts nobody registered (local files, built-ins, imports) get null.
 */
object PluginCoverHeaders {
    private val refererByHost = ConcurrentHashMap<String, String>()

    /** Remember that covers on [coverUrl]'s host belong to the plugin whose site is [site]. */
    fun register(coverUrl: String?, site: String) {
        val host = hostOf(coverUrl) ?: return
        val referer = refererFor(site) ?: return
        refererByHost[host] = referer
    }

    /**
     * Rebuild the map from stored covers after a relaunch, so library and history covers load before the
     * source is browsed. [covers] are (source name, cover URL) pairs; [siteBySourceName] maps plugin source names to sites.
     */
    fun registerStored(covers: List<Pair<String, String?>>, siteBySourceName: Map<String, String>) {
        covers.forEach { (source, url) -> siteBySourceName[source]?.let { register(url, it) } }
    }

    /** Headers (Referer and User-Agent) for [url], or null when it is not a plugin cover host. */
    fun headersFor(url: String): Map<String, String>? {
        val referer = refererByHost[hostOf(url) ?: return null] ?: return null
        return mapOf("Referer" to referer, "User-Agent" to USER_AGENT)
    }

    /** The site's origin with a trailing slash, as a browser sends it; null for an unusable site. */
    internal fun refererFor(site: String): String? {
        val uri = runCatching { URI(site.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.takeIf { it == "http" || it == "https" } ?: return null
        val host = uri.host ?: return null
        val port = if (uri.port != -1) ":${uri.port}" else ""
        return "$scheme://$host$port/"
    }

    private fun hostOf(url: String?): String? =
        runCatching { URI(url ?: return null).host?.lowercase() }.getOrNull()

    internal fun clear() = refererByHost.clear()
}
