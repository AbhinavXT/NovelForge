package com.abhinavxt.novelforge.data.source.plugin

import com.abhinavxt.novelforge.data.source.net.USER_AGENT
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Request headers for covers that came from a source plugin. Image hosts often check the Referer (the
 * source's own site) and some reject unknown User-Agents, so a cover gets the same browser UA the plugin's
 * fetch() uses and a Referer of the plugin's site. A plugin source registers each cover host it hands out;
 * the image loader asks here before sending. Hosts nobody registered (local files, built-ins, imports) and hosts shared by several
 * plugins whose exact URL is unknown get null.
 */
object PluginCoverHeaders {
    /** Per-site cap on remembered cover URLs; the host fallback still covers anything past it. */
    private const val MAX_URLS_PER_SITE = 5000

    private val lock = Any()
    private val refererByUrl = HashMap<String, String>()
    private val urlsByReferer = HashMap<String, HashSet<String>>()
    private val hostsByReferer = HashMap<String, HashSet<String>>()
    private val refererSetByHost = HashMap<String, HashSet<String>>()

    /**
     * Remember that [coverUrl] belongs to the plugin whose site is [site]. The exact URL wins at lookup;
     * its host is used as a fallback only while a single site uses that host.
     */
    fun register(coverUrl: String?, site: String) {
        val host = hostOf(coverUrl) ?: return
        val referer = refererFor(site) ?: return
        synchronized(lock) {
            hostsByReferer.getOrPut(referer) { HashSet() }.add(host)
            refererSetByHost.getOrPut(host) { HashSet() }.add(referer)
            val urls = urlsByReferer.getOrPut(referer) { HashSet() }
            val key = coverUrl!!.trim()
            val previous = refererByUrl[key]
            if (previous == referer) return
            if (previous != null) urlsByReferer[previous]?.remove(key)
            if (urls.size < MAX_URLS_PER_SITE) {
                urls.add(key)
                refererByUrl[key] = referer
            } else if (previous != null) {
                refererByUrl.remove(key)
            }
        }
    }

    /**
     * Rebuild the map from stored covers after a relaunch, so library and history covers load before the
     * source is browsed. [covers] are (source name, cover URL) pairs; [siteBySourceName] maps plugin source names to sites.
     */
    fun registerStored(covers: List<Pair<String, String?>>, siteBySourceName: Map<String, String>) {
        covers.forEach { (source, url) -> siteBySourceName[source]?.let { register(url, it) } }
    }

    /** Forget every site that is not in [sites] (plugin uninstalled, or its site changed). */
    fun retainSites(sites: Collection<String>) {
        val keep = sites.mapNotNull { refererFor(it) }.toSet()
        synchronized(lock) {
            hostsByReferer.keys.filter { it !in keep }.forEach { removeLocked(it) }
        }
    }

    /** Forget everything registered for [site]. */
    fun removeSite(site: String) {
        val referer = refererFor(site) ?: return
        synchronized(lock) { removeLocked(referer) }
    }

    private fun removeLocked(referer: String) {
        urlsByReferer.remove(referer)?.forEach { refererByUrl.remove(it) }
        hostsByReferer.remove(referer)?.forEach { host ->
            refererSetByHost[host]?.let { it.remove(referer); if (it.isEmpty()) refererSetByHost.remove(host) }
        }
    }

    /** The site referer a registered cover URL belongs to, or null. */
    internal fun refererForUrl(url: String): String? {
        val host = hostOf(url) ?: return null
        return synchronized(lock) {
            refererByUrl[url.trim()] ?: refererSetByHost[host]?.singleOrNull()
        }
    }

    /** Headers (Referer and User-Agent) for [url], or null when it is not a plugin cover host. */
    fun headersFor(url: String): Map<String, String>? {
        val referer = refererForUrl(url) ?: return null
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

    internal fun clear() = synchronized(lock) {
        refererByUrl.clear(); urlsByReferer.clear(); hostsByReferer.clear(); refererSetByHost.clear()
    }
}
