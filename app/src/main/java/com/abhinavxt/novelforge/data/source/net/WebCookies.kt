package com.abhinavxt.novelforge.data.source.net

import android.webkit.CookieManager
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.plugin.JsPluginSource
import com.abhinavxt.novelforge.data.source.plugin.PluginPrefType

/**
 * Cookies shared between the in-app WebView screen and source requests. They live in the system
 * WebView store on the device and [CloudflareInterceptor] replays them on every source request.
 */
object WebCookies {

    private val SITE_KEYS = setOf("site", "siteurl", "site_url", "baseurl", "base_url")

    /** Cookie names in a `Cookie`-style header ("a=1; b=2"). */
    fun cookieNames(header: String?): List<String> =
        header.orEmpty().split(';').map { it.trim() }.filter { '=' in it }
            .map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }.distinct()

    /** The host and each parent domain that can hold its cookies ("a.b.com" -> a.b.com, b.com). Never a bare TLD. */
    fun domainsFor(host: String): List<String> {
        val h = host.trim().trim('.').lowercase()
        if (h.isEmpty()) return emptyList()
        val parts = h.split('.')
        if (parts.size < 2) return listOf(h)
        return (0..parts.size - 2).map { parts.drop(it).joinToString(".") }
    }

    /** True for a URL the WebView screen may start on: https only. */
    fun isHttps(url: String?): Boolean = url?.trim()?.startsWith("https://", ignoreCase = true) == true

    /** The first https address among [candidates] (blank and non-https ones skipped). */
    fun firstHttps(vararg candidates: String?): String? =
        candidates.firstNotNullOfOrNull { c -> c?.trim()?.takeIf { it.isNotEmpty() && isHttps(it) } }

    /**
     * The site to open for a source: the value of its "Site address" setting when it is an https
     * address, else the plugin's own site. Null when there is nothing https to open.
     */
    fun siteUrlFor(source: Source?): String? {
        if (source == null) return null
        val custom = (source as? JsPluginSource)?.let { js ->
            runCatching {
                val prefs = js.preferences() ?: return@runCatching null
                val pref = prefs.declared.firstOrNull {
                    it.type == PluginPrefType.TEXT && it.title.contains("site address", ignoreCase = true)
                } ?: prefs.declared.firstOrNull {
                    it.type == PluginPrefType.TEXT && it.key.lowercase() in SITE_KEYS
                }
                pref?.let { prefs.getString(it.key) }
            }.getOrNull()
        }
        return firstHttps(custom, source.baseUrl)
    }

    /** Expires every cookie the WebView holds for [host] and its parent domains. */
    fun clearFor(host: String) {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        for (domain in domainsFor(host)) {
            val url = "https://$domain/"
            for (name in cookieNames(cm.getCookie(url))) {
                cm.setCookie(url, "$name=; Max-Age=0; Path=/")
                cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=$domain")
                cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=.$domain")
            }
        }
        cm.flush()
    }

    /** Removes every cookie in the WebView store. */
    fun clearAll() {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        cm.removeAllCookies(null)
        cm.flush()
    }
}
