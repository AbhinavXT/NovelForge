package com.abhinavxt.novelforge.data.source.net

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.abhinavxt.novelforge.data.source.plugin.PluginHttp
import com.abhinavxt.novelforge.data.source.plugin.PluginRequest
import com.abhinavxt.novelforge.data.source.plugin.PluginResponse
import okhttp3.HttpUrl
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
    /** Parked binary body length (browser binary fetch only); the bytes are read in slices. */
    val length: Int = 0,
    /** The assembled binary body (browser binary fetch only). */
    val bytes: ByteArray? = null,
)

/** An image (or other binary) answer read out of the browser; [contentType] is lower-case or null. */
class WebBytes(val status: Int, val contentType: String?, val bytes: ByteArray)

/** What [WebViewPluginHttp] needs from a browser; a fake in tests. Blocking, off the main thread. */
interface Fetcher {
    /** Runs the request with the page's fetch() from a page on [origin] (cookies included). */
    @Throws(IOException::class)
    fun fetch(origin: String, req: PluginRequest): WebFetchResult

    /** Loads [url] as a page and returns its rendered HTML. */
    @Throws(IOException::class)
    fun navigate(url: String): WebFetchResult

    /**
     * Fetches [url] as bytes with the page's fetch() from a page on [origin] (which must be [url]'s own origin,
     * so the read is same-origin), at most [maxBytes]. Cookies included.
     */
    @Throws(IOException::class)
    fun fetchBinary(origin: String, url: String, maxBytes: Long): WebBytes = throw IOException("Binary browser fetch is not supported")
}

/**
 * A [PluginHttp] whose client is the device's own browser (a hidden WebView), for
 * sites that refuse the app's HTTP client but serve the browser. Nothing is
 * spoofed: headers the browser forbids are dropped by it, not forged.
 *
 * A GET whose fetch() fails or is refused (403/503, e.g. a Cloudflare challenge or block) is retried as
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
        val origin = originOf(url)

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
        var reported = false
        if (result != null && isStillChallenged(result.status, result.body)) { onChallenged(url.host); reported = true }
        // A site's firewall can refuse fetch() yet serve the same URL as a page load (as the browser does).
        val refused = result != null && (result.status == 403 || result.status == 503)
        if ((result == null || challenged || refused) && request.method == "GET") {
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
        // A challenge page served as 200 (or via navigate) is still a challenge, not the site's answer.
        // Only the interstitial's own markers count: the passive challenge-platform script is on ordinary pages.
        val stillChallenged = isStillChallenged(r.status, r.body)
        if (stillChallenged && !reported) onChallenged(url.host)
        // Still a challenge after the page-load retry: say so, rather than hand the challenge page to the plugin as content.
        if (stillChallenged && request.method == "GET") throw BrowserCheckRequiredException()
        if (r.body.length > MAX_BODY) throw IOException("Response too large")
        return PluginResponse(r.status, r.url, r.body, r.headers)
    }

    companion object {
        const val MAX_BODY = 10 * 1024 * 1024
        internal fun originOf(url: HttpUrl): String {
            val defaultPort = if (url.scheme == "https") 443 else 80
            return "${url.scheme}://${url.host}" + if (url.port != defaultPort) ":${url.port}" else ""
        }

        /** True when [a] and [b] are URLs on the same scheme, host and port. */
        internal fun sameOrigin(a: String, b: String): Boolean {
            val x = a.toHttpUrlOrNull() ?: return false
            val y = b.toHttpUrlOrNull() ?: return false
            return originOf(x) == originOf(y)
        }

        /** A Cloudflare challenge page rather than the site's own answer. */
        fun isChallengeBody(status: Int, html: String): Boolean =
            (status == 403 || status == 503) && CloudflareInterceptor.CHALLENGE_MARKERS.any { it in html }

        /**
         * True when the final response of a browser fetch is a Cloudflare challenge page, not the site's answer.
         * Only markers the interstitial itself carries count, for every status: ordinary Cloudflare pages (and
         * origin error pages behind it) also load the passive `challenge-platform` script, and a chapter may
         * say "Just a moment...".
         */
        fun isStillChallenged(status: Int, html: String): Boolean {
            if ((status == 403 || status == 503) && STRICT_CHALLENGE_MARKERS.any { it in html }) return true
            return html.contains("_cf_chl_opt") || html.contains("cf-browser-verification") ||
                Regex("<title>\\s*Just a moment", RegexOption.IGNORE_CASE).containsMatchIn(html)
        }

        private val STRICT_CHALLENGE_MARKERS = listOf("cf_chl_", "cf-browser-verification", "Just a moment...")

        /** Quotes [s] as a JS string literal that is also safe inside an inline script. */
        internal fun jsString(s: String): String = buildString {
            append('"')
            for (c in s) when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c < ' ' || c == '<' || c == '>' || c == '&' || c == '\'' || c == '\u2028' || c == '\u2029' ->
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
                "return r.text().then(function(t){" +
                "if(t.length>$MAX_BODY){w.__nf[$key]=JSON.stringify({error:\"Response too large\"});return}" +
                "w.__nf[$key]=JSON.stringify({status:r.status,url:r.url,headers:h,text:t})})})" +
                ".catch(function(e){w.__nf[$key]=JSON.stringify({error:String(e)})});return 1})()"
        }

        /**
         * Like [buildFetchScript] for a GET of a binary body: streams the body with getReader(), giving up on a
         * Content-Length or a running byte count over [maxBytes], and parks the bytes (a Uint8Array) in window.__nfb[id]
         * and {status,url,headers,length} (or {error}) in window.__nf[id]. The bytes are then read out in slices
         * ([buildSliceScript]) so no single string handed to the app is large. Same-origin only (fetch() reads need CORS).
         */
        internal fun buildBinaryFetchScript(id: String, url: String, maxBytes: Long): String {
            val key = jsString(id)
            return "(function(){var w=window;w.__nf=w.__nf||{};w.__nfb=w.__nfb||{};" +
                "function err(m){if(w.__nft&&w.__nft[$key]){delete w.__nft[$key];return}w.__nf[$key]=JSON.stringify({error:m})}" +
                "fetch(${jsString(url)},{method:\"GET\",credentials:'include'})" +
                ".then(function(r){var h={};r.headers.forEach(function(v,k){h[k]=v});" +
                "function park(u){if(w.__nft&&w.__nft[$key]){delete w.__nft[$key];return}w.__nfb[$key]=u;w.__nf[$key]=JSON.stringify({status:r.status,url:r.url,headers:h,length:u.length})}" +
                "var cl=parseInt(r.headers.get('content-length'),10);" +
                "if(cl>$maxBytes){if(r.body&&r.body.cancel)r.body.cancel();return err(\"Response too large\")}" +
                "if(!r.body||!r.body.getReader){return r.arrayBuffer().then(function(b){if(b.byteLength>$maxBytes)return err(\"Response too large\");park(new Uint8Array(b))})}" +
                "var rd=r.body.getReader(),ch=[],n=0;" +
                "function step(){return rd.read().then(function(x){" +
                "if(x.done){var u=new Uint8Array(n),o=0;for(var i=0;i<ch.length;i++){u.set(ch[i],o);o+=ch[i].length}park(u);return}" +
                "n+=x.value.length;if(n>$maxBytes){rd.cancel();return err(\"Response too large\")}" +
                "ch.push(x.value);return step()})}" +
                "return step()})" +
                ".catch(function(e){err(String(e))});return 1})()"
        }

        /** Base64 of bytes [offset, offset+length) of the parked binary body, or null when it is gone. */
        internal fun buildSliceScript(id: String, offset: Int, length: Int): String =
            "(function(){var u=window.__nfb&&window.__nfb[${jsString(id)}];if(!u)return null;" +
                "var e=Math.min(u.length,$offset+$length),s='';" +
                "for(var i=$offset;i<e;i+=32768){s+=String.fromCharCode.apply(null,u.subarray(i,Math.min(e,i+32768)))}" +
                "return btoa(s)})()"

        /** Drops a parked result nobody will read (timeout, cancel). */
        internal fun buildCleanupScript(id: String): String =
            "(function(){var w=window,k=${jsString(id)};w.__nft=w.__nft||{};" +
                "var parked=w.__nfb&&w.__nfb[k]!==undefined;if(w.__nf)delete w.__nf[k];if(w.__nfb)delete w.__nfb[k];" +
                "if(!parked)w.__nft[k]=1})()"

        /** Reads and clears the parked result; null while the request is still running. */
        internal fun buildPollScript(id: String): String =
            "(function(){var v=window.__nf&&window.__nf[${jsString(id)}];" +
                "if(v===undefined)return null;delete window.__nf[${jsString(id)}];return v})()"
    }
}

/** Pure rules for binary reads out of the browser (testable without a WebView). */
object BrowserBinary {
    /** Raw bytes per slice: a multiple of 3, so each slice's base64 is 512 KB of text and slices concatenate cleanly. */
    const val SLICE_BYTES = 393_216

    /** (offset, length) of each slice of a body of [length] bytes. */
    fun plan(length: Int, slice: Int = SLICE_BYTES): List<Pair<Int, Int>> {
        require(slice > 0)
        val out = ArrayList<Pair<Int, Int>>()
        var off = 0
        while (off < length) { val n = minOf(slice, length - off); out += off to n; off += n }
        return out
    }

    /** Whether a parked body of [length] bytes is acceptable under [maxBytes]. */
    fun withinCap(length: Long, maxBytes: Long): Boolean = length in 0..maxBytes
}

/** Which view an incoming request may use; the pool keeps one view free for page loads when images are fetched. */
enum class ViewChoice { Reuse, Create, EvictIdleImage, EvictIdle, Wait }

object ViewPolicy {
    /** At most this many views may be held for image reads at once. */
    const val MAX_IMAGE_VIEWS = 1

    fun choose(
        image: Boolean, originExists: Boolean, views: Int, maxViews: Int,
        imageViews: Int, hasIdleImageView: Boolean, hasIdleView: Boolean,
    ): ViewChoice {
        if (originExists) return ViewChoice.Reuse
        if (image && imageViews >= MAX_IMAGE_VIEWS) return if (hasIdleImageView) ViewChoice.EvictIdleImage else ViewChoice.Wait
        if (views < maxViews) return ViewChoice.Create
        return if (hasIdleView) ViewChoice.EvictIdle else ViewChoice.Wait
    }
}

/**
 * The real browser: one hidden WebView per origin, destroyed after [IDLE_MS] unused,
 * images off. At most [MAX_VIEWS] views are alive at once (pooled and page-load ones
 * together); a request that finds no free slot waits for one. Views live on the main
 * looper; callers block on their own thread.
 */
class AndroidFetcher(context: Context) : Fetcher {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val pool = LinkedHashMap<String, Entry>(4, 0.75f, true) // main thread only
    private var navViews = 0 // main thread only
    private val waiting = ArrayDeque<Waiter>() // main thread only
    private val ids = AtomicLong()

    private class Entry(val origin: String, val view: WebView) {
        /** Created for an image read and not used by a page fetch since; counts against [ViewPolicy.MAX_IMAGE_VIEWS]. */
        var imageOnly = false
        var anchored = false
        var anchoring = false
        var dead = false
        var anchorUrl: String? = null
        var busy = 0
        val onAnchor = mutableListOf<(String?) -> Unit>()
        val pending = mutableListOf<(IOException) -> Unit>()
        var idle: Runnable? = null
        var anchorTimeout: Runnable? = null
    }

    private class Waiter(val call: Call<WebFetchResult>, val origin: String?, val image: Boolean, val run: () -> Unit)

    override fun fetch(origin: String, req: PluginRequest): WebFetchResult {
        val id = "r${ids.incrementAndGet()}"
        val call = Call<WebFetchResult>()
        main.post { submit(call, origin, false) { startFetch(origin, id, req, call, WebViewPluginHttp.buildFetchScript(id, req), false) } }
        return call.await(ANCHOR_MS + REQUEST_MS + 5_000)
    }

    override fun fetchBinary(origin: String, url: String, maxBytes: Long): WebBytes {
        val id = "r${ids.incrementAndGet()}"
        val call = Call<WebFetchResult>()
        val req = PluginRequest(url = url, method = "GET", headers = emptyMap(), body = null)
        main.post { submit(call, origin, true) { startFetch(origin, id, req, call, WebViewPluginHttp.buildBinaryFetchScript(id, url, maxBytes), true, maxBytes) } }
        val r = call.await(ANCHOR_MS + REQUEST_MS + 5_000)
        val bytes = r.bytes ?: throw IOException("Unreadable browser response")
        return WebBytes(r.status, r.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase(), bytes)
    }

    override fun navigate(url: String): WebFetchResult {
        val call = Call<WebFetchResult>()
        main.post { submit(call, null, false) { startNavigate(url, call) } }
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

    /** Runs [run] now if a view slot is free (or [origin]'s view exists), else when one frees up. */
    private fun submit(call: Call<WebFetchResult>, origin: String?, image: Boolean, run: () -> Unit) {
        val w = Waiter(call, origin, image, run)
        if (!tryStart(w)) waiting += w
    }

    private fun tryStart(w: Waiter): Boolean {
        if (w.call.cancelled.get()) return true // gave up while waiting
        if (!makeRoom(w)) return false
        try {
            w.run()
        } catch (e: RuntimeException) {
            w.call.fail(IOException("Browser unavailable", e))
        }
        return true
    }

    private fun drain() {
        for (w in waiting.toList()) if (tryStart(w)) waiting.remove(w)
    }

    /** True when [w] may run now: its origin's view exists, or a new view may be created (evicting an idle one if need be). */
    private fun makeRoom(w: Waiter): Boolean {
        val imageViews = pool.values.count { it.imageOnly }
        return when (ViewPolicy.choose(
            w.image, w.origin != null && pool.containsKey(w.origin), pool.size + navViews, MAX_VIEWS,
            imageViews, pool.values.any { it.imageOnly && it.busy == 0 }, pool.values.any { it.busy == 0 },
        )) {
            ViewChoice.Reuse, ViewChoice.Create -> true
            ViewChoice.EvictIdleImage -> { destroy(pool.values.first { it.imageOnly && it.busy == 0 }); true }
            ViewChoice.EvictIdle -> { destroy(pool.values.first { it.busy == 0 }); true }
            ViewChoice.Wait -> false
        }
    }

    private fun startFetch(
        origin: String, id: String, req: PluginRequest, call: Call<WebFetchResult>, script: String,
        image: Boolean, maxBytes: Long = 0,
    ) {
        val e = pool[origin] ?: newView()?.let { Entry(origin, it).also { n -> n.imageOnly = image; pool[origin] = n } }
            ?: throw IllegalStateException("no WebView")
        if (!image) e.imageOnly = false
        e.busy++
        var settled = false
        var watchdog: Runnable? = null
        lateinit var fail: (IOException) -> Unit
        fun settle(r: WebFetchResult?, err: IOException?) {
            if (settled) return
            settled = true
            watchdog?.let { main.removeCallbacks(it) }
            e.pending.remove(fail)
            if (!e.dead) {
                e.busy--
                touch(e)
                if (r == null) e.view.evaluateJavascript(WebViewPluginHttp.buildCleanupScript(id), null)
            }
            CookieManager.getInstance().flush()
            if (r != null) call.ok(r) else call.fail(err ?: IOException("no response"))
            drain()
        }
        fail = { settle(null, it) }
        e.pending += fail
        // Settles even if a JS callback never arrives, so the view is never left busy.
        val wd = Runnable { settle(null, IOException("Browser request timed out")) }
        watchdog = wd
        main.postDelayed(wd, ANCHOR_MS + REQUEST_MS + 2_000)
        ensureAnchor(e) { err ->
            if (err != null) return@ensureAnchor settle(null, IOException(err))
            if (call.cancelled.get()) return@ensureAnchor settle(null, IOException("Canceled"))
            // The anchor may have redirected to another origin; fetch() there would be cross-origin.
            if (!WebViewPluginHttp.sameOrigin(e.anchorUrl ?: e.origin, req.url)) {
                return@ensureAnchor settle(null, IOException("Cross-origin request in browser mode"))
            }
            e.view.evaluateJavascript(script, null)
            poll(e, id, call, System.currentTimeMillis() + REQUEST_MS) { r, err2 ->
                if (r == null || !image) settle(r, err2)
                else readSlices(e, id, r, call, maxBytes, { settled }) { full, err3 -> settle(full, err3) }
            }
        }
    }

    /** Reads the parked body out in [BrowserBinary.SLICE_BYTES] slices, one at a time, into one preallocated buffer. */
    private fun readSlices(e: Entry, id: String, r: WebFetchResult, call: Call<WebFetchResult>, maxBytes: Long, settled: () -> Boolean, done: (WebFetchResult?, IOException?) -> Unit) {
        if (!BrowserBinary.withinCap(r.length.toLong(), maxBytes)) return done(null, IOException("Response too large"))
        val buf = ByteArray(r.length)
        val plan = BrowserBinary.plan(r.length)
        fun next(i: Int) {
            if (e.dead) return
            if (settled() || call.cancelled.get()) return done(null, IOException("Canceled"))
            if (i >= plan.size) {
                e.view.evaluateJavascript(WebViewPluginHttp.buildCleanupScript(id), null)
                return done(WebFetchResult(r.status, r.url, "", r.headers, r.length, buf), null)
            }
            val (off, n) = plan[i]
            e.view.evaluateJavascript(WebViewPluginHttp.buildSliceScript(id, off, n)) { raw ->
                val b64 = decode(raw)
                val chunk = b64?.let { runCatching { android.util.Base64.decode(it, android.util.Base64.NO_WRAP) }.getOrNull() }
                if (chunk == null || chunk.size != n) return@evaluateJavascript done(null, IOException("Unreadable browser response"))
                System.arraycopy(chunk, 0, buf, off, n)
                main.post { next(i + 1) }
            }
        }
        next(0)
    }

    private fun poll(e: Entry, id: String, call: Call<WebFetchResult>, deadline: Long, done: (WebFetchResult?, IOException?) -> Unit) {
        if (e.dead) return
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
                    done(WebFetchResult(o.optInt("status"), o.optString("url"), o.optString("text"), headers, o.optInt("length")), null)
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
        val timeout = Runnable { finishAnchor(e, "Browser anchor timed out") }
        e.anchorTimeout = timeout
        e.view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) = finishAnchor(e, null)
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) finishAnchor(e, error.description?.toString() ?: "Browser unavailable")
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                e.pending.toList().forEach { it(IOException("Browser process crashed")) }
                destroy(e)
                return true
            }
        }
        main.postDelayed(timeout, ANCHOR_MS)
        e.view.loadUrl("${e.origin}/robots.txt")
    }

    private fun finishAnchor(e: Entry, err: String?) {
        if (!e.anchoring) return
        e.anchoring = false
        e.anchorTimeout?.let { main.removeCallbacks(it) }
        e.anchorTimeout = null
        e.anchored = err == null
        if (err == null) e.anchorUrl = e.view.url else e.view.stopLoading()
        val callbacks = e.onAnchor.toList()
        e.onAnchor.clear()
        callbacks.forEach { it(err) }
    }

    /** A page load in a throwaway view (the pooled ones keep their anchor page). */
    private fun startNavigate(url: String, call: Call<WebFetchResult>) {
        val view = newView() ?: throw IllegalStateException("no WebView")
        navViews++
        var status = 200 // set per navigation; only we start one, so a page callback never resets it
        var settled = false
        var watchdog: Runnable? = null
        fun settle(r: WebFetchResult?, err: IOException?) {
            if (settled) return
            settled = true
            watchdog?.let { main.removeCallbacks(it) }
            CookieManager.getInstance().flush()
            view.stopLoading()
            view.destroy()
            navViews--
            if (r != null) call.ok(r) else call.fail(err ?: IOException("no response"))
            drain()
        }
        view.webViewClient = object : WebViewClient() {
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
            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                settle(null, IOException("Browser process crashed"))
                return true
            }
        }
        val wd = Runnable { settle(null, IOException("Browser request timed out")) }
        watchdog = wd
        main.postDelayed(wd, REQUEST_MS)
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

    private fun touch(e: Entry) {
        e.idle?.let { main.removeCallbacks(it) }
        val r = Runnable { if (e.busy == 0) destroy(e) else touch(e) }
        e.idle = r
        main.postDelayed(r, IDLE_MS)
    }

    private fun destroy(e: Entry) {
        if (e.dead) return
        e.dead = true
        pool.remove(e.origin)
        e.idle?.let { main.removeCallbacks(it) }
        e.anchorTimeout?.let { main.removeCallbacks(it) }
        e.view.stopLoading()
        e.view.destroy()
        drain()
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

/** The browser got a Cloudflare challenge it cannot pass on its own; the user has to open the site and pass it. */
class BrowserCheckRequiredException : IOException("The site is asking for a browser check (Cloudflare)")
