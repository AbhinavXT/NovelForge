package com.abhinavxt.novelforge.data.source.net

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.abhinavxt.novelforge.data.source.plugin.PluginHttp
import com.abhinavxt.novelforge.data.source.plugin.PluginRequest
import com.abhinavxt.novelforge.data.source.plugin.PluginResponse
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** A page or fetch() answer read out of the browser. [headers] keys are lower-case. */
data class WebFetchResult(
    val status: Int,
    val url: String,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
)

/** What [WebViewPluginHttp] needs from a browser; a fake in tests. Blocking, off the main thread. */
interface Fetcher {
    /** Runs the request with the page's fetch() from a page on [origin] (cookies included). */
    @Throws(IOException::class)
    fun fetch(origin: String, req: PluginRequest): WebFetchResult

    /** Loads [url] as a page and returns its rendered HTML. */
    @Throws(IOException::class)
    fun navigate(url: String): WebFetchResult
}

/**
 * A [PluginHttp] whose client is the device's own browser (a hidden WebView), for
 * sites that refuse the app's HTTP client but serve the browser. Nothing is
 * spoofed: headers the browser forbids are dropped by it, not forged.
 *
 * A GET whose fetch() fails or comes back as a Cloudflare challenge is retried as
 * a page load; other methods are not (a page load can't carry a body). A
 * challenge also reports its host to [onChallenged].
 */
class WebViewPluginHttp(
    private val fetcher: Fetcher,
    private val onChallenged: (host: String) -> Unit = {},
    private val isMainThread: () -> Boolean = { Looper.myLooper() == Looper.getMainLooper() },
) : PluginHttp {

    override fun execute(request: PluginRequest): PluginResponse {
        if (isMainThread()) throw IOException("Browser fetch must not run on the main thread")
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Canceled")
        val url = request.url.toHttpUrlOrNull() ?: throw IOException("invalid URL: ${request.url}")
        val defaultPort = if (url.scheme == "https") 443 else 80
        val origin = "${url.scheme}://${url.host}" + if (url.port != defaultPort) ":${url.port}" else ""

        var failure: IOException? = null
        var result = try {
            fetcher.fetch(origin, request)
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            failure = e
            null
        }
        val challenged = result != null && isChallengeBody(result.status, result.body)
        if (challenged) onChallenged(url.host)
        if ((result == null || challenged) && request.method == "GET") {
            try {
                result = fetcher.navigate(request.url)
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                if (result == null) throw failure ?: e
            }
        }
        val r = result ?: throw failure ?: IOException("no response")
        // shortcut: counts chars not UTF-8 bytes, so a multibyte body may pass a little over 10 MB.
        if (r.body.length > MAX_BODY) throw IOException("Response too large")
        return PluginResponse(r.status, r.url, r.body, r.headers)
    }

    companion object {
        const val MAX_BODY = 10 * 1024 * 1024
        private val CHALLENGE_MARKERS = listOf("challenge-platform", "cf_chl_", "cf-browser-verification", "Just a moment...")

        /** A Cloudflare challenge page rather than the site's own answer. */
        fun isChallengeBody(status: Int, html: String): Boolean =
            (status == 403 || status == 503) && CHALLENGE_MARKERS.any { it in html }

        /** Quotes [s] as a JS string literal that is also safe inside an inline script. */
        internal fun jsString(s: String): String = buildString {
            append('"')
            for (c in s) when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c < ' ' || c == '<' || c == '>' || c == '&' || c == '\'' || c == ' ' || c == ' ' ->
                    append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
            append('"')
        }

        /** The script that starts the request and parks {status,url,headers,text} or {error} in window.__nf[id]. */
        internal fun buildFetchScript(id: String, req: PluginRequest): String {
            val headers = req.headers.entries.joinToString(",", "{", "}") { (k, v) -> "${jsString(k)}:${jsString(v)}" }
            val body = if (req.method == "GET" || req.method == "HEAD" || req.body == null) "undefined" else jsString(req.body)
            val key = jsString(id)
            return "(function(){var w=window;w.__nf=w.__nf||{};" +
                "fetch(${jsString(req.url)},{method:${jsString(req.method)},headers:$headers,body:$body,credentials:'include'})" +
                ".then(function(r){var h={};r.headers.forEach(function(v,k){h[k]=v});" +
                "return r.text().then(function(t){w.__nf[$key]=JSON.stringify({status:r.status,url:r.url,headers:h,text:t})})})" +
                ".catch(function(e){w.__nf[$key]=JSON.stringify({error:String(e)})});return 1})()"
        }

        /** Reads and clears the parked result; null while the request is still running. */
        internal fun buildPollScript(id: String): String =
            "(function(){var v=window.__nf&&window.__nf[${jsString(id)}];" +
                "if(v===undefined)return null;delete window.__nf[${jsString(id)}];return v})()"
    }
}

/**
 * The real browser: one hidden WebView per origin (at most [MAX_VIEWS], least recently
 * used goes first), destroyed after [IDLE_MS] unused, images off. Views live on the
 * main looper; callers block on their own thread.
 */
class AndroidFetcher(context: Context) : Fetcher {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val pool = LinkedHashMap<String, Entry>(4, 0.75f, true) // main thread only
    private val ids = AtomicLong()

    private class Entry(val origin: String, val view: WebView) {
        var anchored = false
        var anchoring = false
        var busy = 0
        val onAnchor = mutableListOf<(String?) -> Unit>()
        var idle: Runnable? = null
    }

    override fun fetch(origin: String, req: PluginRequest): WebFetchResult {
        val id = "r${ids.incrementAndGet()}"
        val call = Call<WebFetchResult>()
        main.post {
            try {
                startFetch(origin, id, req, call)
            } catch (e: RuntimeException) {
                call.fail(IOException("Browser unavailable", e))
            }
        }
        return call.await(ANCHOR_MS + REQUEST_MS + 5_000)
    }

    override fun navigate(url: String): WebFetchResult {
        val call = Call<WebFetchResult>()
        main.post {
            try {
                startNavigate(url, call)
            } catch (e: RuntimeException) {
                call.fail(IOException("Browser unavailable", e))
            }
        }
        return call.await(REQUEST_MS + 5_000)
    }

    /** One blocking wait. await() slices so an interrupt cancels it, like OkHttpPluginHttp. */
    private class Call<T> {
        private val latch = CountDownLatch(1)
        val cancelled = AtomicBoolean()
        @Volatile private var value: T? = null
        @Volatile private var error: IOException? = null

        fun ok(v: T) { value = v; latch.countDown() }
        fun fail(e: IOException) { error = e; latch.countDown() }

        fun await(timeoutMs: Long): T {
            val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            try {
                while (!latch.await(250, TimeUnit.MILLISECONDS)) {
                    if (System.nanoTime() > end) {
                        cancelled.set(true)
                        throw IOException("Browser request timed out")
                    }
                }
            } catch (e: InterruptedException) {
                cancelled.set(true)
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Canceled")
            }
            error?.let { throw it }
            return value ?: throw IOException("no response")
        }
    }

    // ---- main thread from here ----

    private fun startFetch(origin: String, id: String, req: PluginRequest, call: Call<WebFetchResult>) {
        val e = acquire(origin) ?: throw IllegalStateException("no WebView")
        e.busy++
        var settled = false
        fun settle(r: WebFetchResult?, err: IOException?) {
            if (settled) return
            settled = true
            e.busy--
            touch(e)
            CookieManager.getInstance().flush()
            if (r != null) call.ok(r) else call.fail(err ?: IOException("no response"))
        }
        ensureAnchor(e) { err ->
            if (err != null) return@ensureAnchor settle(null, IOException(err))
            if (call.cancelled.get()) return@ensureAnchor settle(null, IOException("Canceled"))
            e.view.evaluateJavascript(WebViewPluginHttp.buildFetchScript(id, req), null)
            poll(e, id, call, System.currentTimeMillis() + REQUEST_MS) { r, err2 -> settle(r, err2) }
        }
    }

    private fun poll(e: Entry, id: String, call: Call<WebFetchResult>, deadline: Long, done: (WebFetchResult?, IOException?) -> Unit) {
        if (call.cancelled.get()) return done(null, IOException("Canceled"))
        if (System.currentTimeMillis() > deadline) return done(null, IOException("Browser request timed out"))
        e.view.evaluateJavascript(WebViewPluginHttp.buildPollScript(id)) { raw ->
            val json = decode(raw)
            if (json == null) {
                main.postDelayed({ poll(e, id, call, deadline, done) }, POLL_MS)
                return@evaluateJavascript
            }
            val o = runCatching { JSONObject(json) }.getOrNull()
            when {
                o == null -> done(null, IOException("Unreadable browser response"))
                o.has("error") -> done(null, IOException(o.optString("error")))
                else -> {
                    val h = o.optJSONObject("headers")
                    val headers = h?.keys()?.asSequence()?.associate { it.lowercase() to h.optString(it) }.orEmpty()
                    done(WebFetchResult(o.optInt("status"), o.optString("url"), o.optString("text"), headers), null)
                }
            }
        }
    }

    /** Loads origin/robots.txt once so fetch() runs same-origin; any HTTP status will do. */
    private fun ensureAnchor(e: Entry, then: (String?) -> Unit) {
        if (e.anchored) return then(null)
        e.onAnchor += then
        if (e.anchoring) return
        e.anchoring = true
        fun finish(err: String?) {
            if (!e.anchoring) return
            e.anchoring = false
            e.anchored = err == null
            if (err != null) e.view.stopLoading()
            val waiting = e.onAnchor.toList()
            e.onAnchor.clear()
            waiting.forEach { it(err) }
        }
        e.view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) = finish(null)
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) finish(error.description?.toString() ?: "Browser unavailable")
            }
        }
        main.postDelayed({ finish("Browser anchor timed out") }, ANCHOR_MS)
        e.view.loadUrl("${e.origin}/robots.txt")
    }

    /** A page load in a throwaway view (the pooled ones keep their anchor page). */
    private fun startNavigate(url: String, call: Call<WebFetchResult>) {
        val view = newView() ?: throw IllegalStateException("no WebView")
        var status = 200
        var settled = false
        fun settle(r: WebFetchResult?, err: IOException?) {
            if (settled) return
            settled = true
            CookieManager.getInstance().flush()
            view.stopLoading()
            view.destroy()
            if (r != null) call.ok(r) else call.fail(err ?: IOException("no response"))
        }
        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView, u: String?, favicon: Bitmap?) { status = 200 }
            override fun onPageFinished(v: WebView, u: String?) {
                v.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                    val html = decode(raw)
                    if (html == null) settle(null, IOException("Empty page")) else settle(WebFetchResult(status, v.url ?: url, html), null)
                }
            }
            override fun onReceivedHttpError(v: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) status = response.statusCode
            }
            override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) settle(null, IOException(error.description?.toString() ?: "Browser unavailable"))
            }
        }
        main.postDelayed({ settle(null, IOException("Browser request timed out")) }, REQUEST_MS)
        view.loadUrl(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun newView(): WebView? {
        val view = try { WebView(app) } catch (e: RuntimeException) { return null }
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.blockNetworkImage = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        return view
    }

    private fun acquire(origin: String): Entry? {
        pool[origin]?.let { return it }
        if (pool.size >= MAX_VIEWS) {
            pool.values.firstOrNull { it.busy == 0 }?.let { destroy(it) }
        }
        val view = newView() ?: return null
        return Entry(origin, view).also { pool[origin] = it; touch(it) }
    }

    private fun touch(e: Entry) {
        e.idle?.let { main.removeCallbacks(it) }
        val r = Runnable { if (e.busy == 0) destroy(e) else touch(e) }
        e.idle = r
        main.postDelayed(r, IDLE_MS)
    }

    private fun destroy(e: Entry) {
        pool.remove(e.origin)
        e.idle?.let { main.removeCallbacks(it) }
        e.view.stopLoading()
        e.view.destroy()
    }

    private fun decode(raw: String?): String? {
        if (raw.isNullOrEmpty() || raw == "null") return null
        return runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
    }

    private companion object {
        const val MAX_VIEWS = 2
        const val IDLE_MS = 60_000L
        const val ANCHOR_MS = 15_000L
        const val REQUEST_MS = 30_000L
        const val POLL_MS = 200L
    }
}
