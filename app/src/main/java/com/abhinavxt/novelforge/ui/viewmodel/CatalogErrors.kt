package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Shown when Cloudflare blocks a request; screens offer "Open in WebView" for it. */
const val BROWSER_CHECK_MESSAGE =
    "The site is asking for a browser check (Cloudflare). Open the site to pass the check."

fun isBrowserCheckMessage(message: String?): Boolean = message == BROWSER_CHECK_MESSAGE

fun isBrowserCheckError(e: Throwable): Boolean = isBrowserCheckMessage(friendlyCatalogError(e))

/** Plugins often surface a challenge page as "HTTP 403" or a TypeError, so also ask whether [url]'s host was just challenged. */
fun isBrowserCheckError(e: Throwable, url: String): Boolean =
    isBrowserCheckError(e) || CloudflareInterceptor.wasChallengedRecentlyUrl(url)

/** The plugin source to offer "Load through browser" for after a browser check: only plugins with the setting off. */
fun browserFetchOffer(source: com.abhinavxt.novelforge.data.source.Source?): com.abhinavxt.novelforge.data.source.plugin.JsPluginSource? =
    (source as? com.abhinavxt.novelforge.data.source.plugin.JsPluginSource)?.takeIf { !it.browserFetchEnabled() }

/** The message for a failed catalog list or search of the source at [baseUrl]; a challenged host gets the browser-check one. */
fun catalogErrorMessage(e: Throwable, baseUrl: String): String =
    if (isBrowserCheckError(e, baseUrl)) BROWSER_CHECK_MESSAGE else friendlyCatalogError(e)

/** An empty list from a host that was just challenged is the challenge page parsed as nothing, not an empty catalog. */
fun emptyCatalogIsBlocked(items: List<*>, baseUrl: String): Boolean =
    items.isEmpty() && CloudflareInterceptor.wasChallengedRecentlyUrl(baseUrl)

const val CONNECTION_DROPPED_MESSAGE = "Connection dropped. Check your connection and retry."
private const val TIMEOUT_MESSAGE = "The source took too long to respond."

/** True for the text of a socket torn down under a request, e.g. "Software caused connection abort". */
fun isConnectionDroppedText(text: String): Boolean =
    text.contains("connection abort", ignoreCase = true) || text.contains("connection reset", ignoreCase = true)

/** The message for a dropped or stalled connection, or null when [e] is something else. */
fun networkErrorMessage(e: Throwable): String? {
    val chain = generateSequence(e) { it.cause }.take(6).toList()
    return when {
        chain.any { it is SocketTimeoutException || (it is InterruptedIOException && it.message == "timeout") } -> TIMEOUT_MESSAGE
        chain.any { (it is SocketException && it !is ConnectException) || isConnectionDroppedText(it.message.orEmpty()) } ->
            CONNECTION_DROPPED_MESSAGE
        else -> null
    }
}

private val URL_RE =Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
private val HTTP_STATUS_RE = Regex("""\bHTTP[ /]?(\d{3})\b""", RegexOption.IGNORE_CASE)
private const val MAX_DETAIL = 120
// Plugin (JS) errors reach us as text only, e.g. `NetworkError: fetch Unable to resolve host "x.com": ...`.
private val RESOLVE_HOST_RE = Regex("""Unable to resolve host "([^"\s]+)"""", RegexOption.IGNORE_CASE)
private val CONNECT_HOST_RE = Regex("""Failed to connect to ([A-Za-z0-9.-]+)""", RegexOption.IGNORE_CASE)

/**
 * A short, user-facing reason a source's list or search failed. Raw exception messages can carry
 * full URLs, query strings or plugin internals, so only the host, an HTTP status or a trimmed
 * plugin message ever reaches the screen.
 */
fun friendlyCatalogError(e: Throwable): String {
    val chain = generateSequence(e) { it.cause }.take(6).toList()
    val text = chain.mapNotNull { it.message }.joinToString(" ")
    val host = hostOf(text)

    RESOLVE_HOST_RE.find(text)?.groupValues?.get(1)?.let { return "Couldn't reach $it. Check your connection." }
    if (chain.any { it is UnknownHostException }) {
        return if (host != null) "Couldn't reach $host. Check your connection." else "No network connection."
    }
    if (chain.any { it is SocketTimeoutException } ||
        (chain.any { it is InterruptedIOException } && text.contains("timeout", ignoreCase = true))
    ) return TIMEOUT_MESSAGE
    if (text.contains("timed out", ignoreCase = true) || text.contains("SocketTimeout", ignoreCase = true))
        return TIMEOUT_MESSAGE
    CONNECT_HOST_RE.find(text)?.groupValues?.get(1)?.let { return "Couldn't reach $it." }
    if (chain.any { it is ConnectException }) {
        return if (host != null) "Couldn't reach $host." else "Couldn't connect to the source."
    }
    if (isConnectionDroppedText(text) || chain.any { it is SocketException }) return CONNECTION_DROPPED_MESSAGE
    if (chain.any { it is SSLException }) return "A secure connection to the source couldn't be made."

    val status = HTTP_STATUS_RE.find(text)?.groupValues?.get(1)
    val cloudflare = text.contains("cloudflare", ignoreCase = true) ||
        text.contains("just a moment", ignoreCase = true) || text.contains("cf-mitigated", ignoreCase = true)
    if (cloudflare) return BROWSER_CHECK_MESSAGE
    if (status != null) return "The site returned an error ($status)."

    val detail = e.message?.let(::cleanDetail).orEmpty()
    return if (detail.isEmpty()) "The source failed." else "The source failed: $detail"
}

private fun hostOf(text: String): String? =
    URL_RE.find(text)?.value?.let { raw ->
        raw.substringAfter("://").substringBefore('/').substringBefore('?')
            .substringBefore('#').substringAfter('@').substringBefore(':').trimEnd('.', ',', ')', '"', '\'')
            .takeIf { it.isNotBlank() }
    }

private fun cleanDetail(message: String): String {
    val oneLine = message.replace(URL_RE, "").replace(Regex("\\s+"), " ").trim().trim(':', '-', ' ')
    return if (oneLine.length > MAX_DETAIL) oneLine.take(MAX_DETAIL - 1).trimEnd() + "…" else oneLine
}
