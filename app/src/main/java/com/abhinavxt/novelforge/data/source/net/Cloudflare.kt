package com.abhinavxt.novelforge.data.source.net

// Browser identity and Cloudflare handling for source requests.
//
// Cloudflare answers some requests with a JavaScript challenge page instead
// of the content. A real browser runs the script and is handed a
// cf_clearance cookie, which Cloudflare accepts only together with the
// User-Agent of the browser that earned it. So the interceptor loads the
// page in a hidden WebView, waits for that cookie to appear in the shared
// CookieManager, and replays the request with the WebView's cookies and
// User-Agent. Later requests to the same site send them straight away.

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import com.abhinavxt.novelforge.util.Logger
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import java.io.IOException

/** The User-Agent sent when a source doesn't set its own. */
const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

/** The application context and the system WebView's User-Agent, for code outside the UI. */
object WebViewSupport {

    @Volatile private var appContext: Context? = null
    @Volatile private var cachedUserAgent: String? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    internal val context: Context? get() = appContext

    /** The WebView's User-Agent; null before [init] or on a device without a working WebView. */
    val userAgent: String?
        get() = cachedUserAgent ?: appContext
            ?.let { runCatching { WebSettings.getDefaultUserAgent(it) }.getOrNull() }
            ?.also { cachedUserAgent = it }
}

/**
 * Gets requests past Cloudflare's JavaScript challenge (see the top of this file).
 * Challenges that need a person (a CAPTCHA) time out after [solveTimeoutMs] and
 * the challenge response is returned as is. A host whose solve failed is not tried
 * again for [FAILURE_COOLDOWN_MS] (or until [forgetFailures]), so a blocked site costs
 * one wait, not one per request. Requests tagged with a [BrowserCheck.Probe] are never
 * solved here: the probe is marked and the challenge returned at once.
 *
 * [solver] gets the host and URL and returns whether clearance was obtained; null means
 * the hidden-WebView solver. It exists so tests can run without a WebView.
 */
class CloudflareInterceptor(
    private val solveTimeoutMs: Long = 20_000L,
    private val solver: ((host: String, url: String) -> Boolean)? = null,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val host = chain.request().url.host
        val response = handle(chain)
        // Remember a challenge handed back to the caller, so screens can tell a block from "no result".
        if (isChallenge(response)) challengedAt[host] = System.currentTimeMillis() else challengedAt.remove(host)
        return response
    }

    private fun handle(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val sentClearance = clearanceFor(original.url)
        val response = chain.proceed(withWebViewIdentity(original))
        if (!isChallenge(response)) return response

        // Background work (global search) must not wait on a solve: report the challenge instead.
        original.tag(BrowserCheck.Probe::class.java)?.let { probe ->
            probe.hit = true
            return response
        }
        val host = original.url.host
        val solve: (String, String) -> Boolean = solver ?: run {
            val context = WebViewSupport.context ?: return response
            // The solver needs the main thread; waiting on it from there would deadlock.
            if (Looper.myLooper() == Looper.getMainLooper()) return response
            ({ _, url -> webViewSolve(context, original, url, chain) })
        }
        if (failedRecently(host)) return response
        response.close()

        val lock = locks.getOrPut(host) { ReentrantLock() }
        // Wait for another request's solve in slices, so a cancelled call stops waiting.
        while (!lock.tryLock(POLL_MS, TimeUnit.MILLISECONDS)) {
            if (chain.call().isCanceled()) throw IOException("Canceled")
        }
        try {
            // Another request may have solved (or failed) it while this one waited.
            if (clearanceFor(original.url) == sentClearance && !failedRecently(host)) {
                val started = System.currentTimeMillis()
                val cleared = solve(host, original.url.toString())
                val retried = chain.proceed(withWebViewIdentity(original))
                val outcome = when {
                    !cleared -> "timeout"
                    isChallenge(retried) -> "cleared-but-challenged-again"
                    else -> "cleared"
                }
                // A timed-out solve whose retry got through (cookie set late, or no challenge) is not a failure.
                if (outcome == "cleared" || (outcome == "timeout" && !isChallenge(retried))) failedAt.remove(host)
                else failedAt[host] = System.currentTimeMillis()
                // Log.i directly: Logger is debug-only and this is for diagnosing release builds. No paths or cookies.
                runCatching { Log.i(TAG, "solve host=$host outcome=$outcome ms=${System.currentTimeMillis() - started}") }
                return retried
            }
        } finally {
            lock.unlock()
        }
        return chain.proceed(withWebViewIdentity(original))
    }

    private fun failedRecently(host: String): Boolean =
        failedAt[host]?.let { System.currentTimeMillis() - it < FAILURE_COOLDOWN_MS } == true

    @SuppressLint("SetJavaScriptEnabled")
    private fun webViewSolve(context: Context, request: Request, url: String, chain: Interceptor.Chain): Boolean {
        val before = clearanceFor(request.url)
        val done = CountDownLatch(1)
        val main = Handler(Looper.getMainLooper())
        var view: WebView? = null
        val rendererGone = java.util.concurrent.atomic.AtomicBoolean()

        val poll = object : Runnable {
            override fun run() {
                val now = clearanceFor(request.url)
                if (now != null && now != before) done.countDown() else main.postDelayed(this, POLL_MS)
            }
        }
        main.post {
            runCatching {
                CookieManager.getInstance().setAcceptCookie(true)
                view = WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.blockNetworkImage = true
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        // Without this the system kills the whole app when the renderer dies.
                        override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                            rendererGone.set(true)
                            main.removeCallbacks(poll)
                            v.destroy()
                            view = null
                            done.countDown()
                            return true
                        }
                    }
                    loadUrl(url, mapOf("Referer" to url))
                }
                main.postDelayed(poll, POLL_MS)
            }.onFailure {
                Logger.e(TAG, "no WebView to solve the challenge: ${it.message}")
                done.countDown()
            }
        }

        // Waits in slices so a cancelled call gives up the solve instead of holding a thread.
        val deadline = System.currentTimeMillis() + solveTimeoutMs
        var solved = false
        while (!solved && System.currentTimeMillis() < deadline && !chain.call().isCanceled()) {
            solved = done.await(POLL_MS, TimeUnit.MILLISECONDS)
        }
        main.post {
            main.removeCallbacks(poll)
            CookieManager.getInstance().flush()
            view?.stopLoading()
            view?.destroy()
        }
        return solved && !rendererGone.get()
    }

    internal companion object {
        private const val TAG = "Cloudflare"
        private const val POLL_MS = 500L
        private const val CLEARANCE = "cf_clearance"
        private const val FAILURE_COOLDOWN_MS = 5 * 60_000L
        private val locks = ConcurrentHashMap<String, ReentrantLock>()
        private val failedAt = ConcurrentHashMap<String, Long>()
        private val challengedAt = ConcurrentHashMap<String, Long>()

        /** Forget failed solves, e.g. after the user passed a check by hand in the browser screen. */
        fun forgetFailures() { failedAt.clear(); challengedAt.clear() }

        /** Records that [host] answered with a browser check (for the browser transport, which has no OkHttp response). */
        fun markChallenged(host: String) { challengedAt[host] = System.currentTimeMillis() }

        /** Whether the last response a request to [host] got was a challenge page, within [withinMs]. */
        fun wasChallengedRecently(host: String?, withinMs: Long = 60_000L): Boolean =
            host != null && challengedAt[host]?.let { System.currentTimeMillis() - it < withinMs } == true

        /** Whether a response to [url]'s host was a challenge at or after [sinceMs]: this attempt's own request, not an older one. */
        fun wasChallengedSince(url: String, sinceMs: Long): Boolean {
            val host = url.toHttpUrlOrNull()?.host ?: return false
            return challengedAt[host]?.let { it >= sinceMs } == true
        }

        /** [wasChallengedRecently] for the host of [url]. */
        fun wasChallengedRecentlyUrl(url: String): Boolean =
            wasChallengedRecently(url.toHttpUrlOrNull()?.host)

        /** A Cloudflare challenge page rather than the site's own answer (an error page or real content). */
        fun isChallenge(response: Response): Boolean {
            if (response.header("cf-mitigated").equals("challenge", ignoreCase = true)) return true
            if (response.code != 403 && response.code != 503) return false
            if (response.header("Server")?.startsWith("cloudflare", ignoreCase = true) != true) return false
            val body = runCatching { response.peekBody(64 * 1024).string() }.getOrDefault("")
            return CHALLENGE_MARKERS.any { it in body }
        }

        val CHALLENGE_MARKERS = listOf("challenge-platform", "cf_chl_", "cf-browser-verification", "Just a moment...")

        /**
         * [request] with the WebView's cookies for its URL and, when one of them is
         * a clearance cookie, the WebView's User-Agent. Cookies the request sets itself win.
         */
        fun withWebViewIdentity(request: Request): Request {
            val webCookies = webViewCookies(request.url) ?: return request
            val merged = mergeCookies(request.header("Cookie"), webCookies)
            val builder = request.newBuilder().header("Cookie", merged)
            if ("$CLEARANCE=" in webCookies) WebViewSupport.userAgent?.let { builder.header("User-Agent", it) }
            return builder.build()
        }

        fun mergeCookies(own: String?, extra: String): String {
            fun parse(header: String?) = header.orEmpty().split(';').map { it.trim() }.filter { '=' in it }
            val ownCookies = parse(own)
            val ownNames = ownCookies.map { it.substringBefore('=') }.toSet()
            return (ownCookies + parse(extra).filter { it.substringBefore('=') !in ownNames }).joinToString("; ")
        }

        private fun webViewCookies(url: HttpUrl): String? =
            if (WebViewSupport.context == null) null
            else runCatching { CookieManager.getInstance().getCookie(url.toString()) }.getOrNull()?.ifBlank { null }

        private fun clearanceFor(url: HttpUrl): String? =
            webViewCookies(url)?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$CLEARANCE=") }
    }
}
