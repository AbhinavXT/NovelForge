package com.abhinavxt.novelforge.data.source.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.app.Application
import android.webkit.CookieManager
import androidx.test.core.app.ApplicationProvider
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class CloudflareInterceptorTest {

    private fun response(code: Int, body: String, vararg headers: Pair<String, String>) =
        Response.Builder()
            .request(Request.Builder().url("https://site.test/novel").build())
            .protocol(Protocol.HTTP_1_1).code(code).message("")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .body(body.toResponseBody("text/html".toMediaType()))
            .build()

    @Test
    fun recognisesChallengesButNotOrdinaryErrors() {
        val page = "<title>Just a moment...</title><script src=\"/cdn-cgi/challenge-platform/x.js\"></script>"
        assertTrue(CloudflareInterceptor.isChallenge(response(403, page, "Server" to "cloudflare")))
        assertTrue(CloudflareInterceptor.isChallenge(response(200, "", "cf-mitigated" to "challenge")))
        assertFalse(CloudflareInterceptor.isChallenge(response(403, "Forbidden", "Server" to "cloudflare")))
        assertFalse(CloudflareInterceptor.isChallenge(response(503, page, "Server" to "nginx")))
        assertFalse(CloudflareInterceptor.isChallenge(response(200, page, "Server" to "cloudflare")))
    }

    private val challengePage = "<title>Just a moment...</title><script src=\"/cdn-cgi/challenge-platform/x.js\"></script>"

    private fun challengeClient(challenge: () -> Boolean) = OkHttpClient.Builder()
        .addInterceptor(CloudflareInterceptor(solver = { _, _ -> false }))
        .addInterceptor(Interceptor { chain ->
            val blocked = challenge()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (blocked) 403 else 200).message("").header("Server", "cloudflare")
                .body((if (blocked) challengePage else "ok").toResponseBody("text/html".toMediaType())).build()
        }).build()

    @Test
    fun remembersAHostThatWasChallengedUntilItAnswersNormally() {
        CloudflareInterceptor.forgetFailures()
        var blocked = true
        val c = challengeClient { blocked }
        assertFalse(CloudflareInterceptor.wasChallengedRecently("memo.test"))
        c.newCall(Request.Builder().url("https://memo.test/x").build()).execute().close()
        assertTrue(CloudflareInterceptor.wasChallengedRecently("memo.test"))
        assertTrue(CloudflareInterceptor.wasChallengedRecentlyUrl("https://memo.test/novel/1"))
        assertFalse(CloudflareInterceptor.wasChallengedRecently("memo.test", withinMs = -1))
        assertFalse(CloudflareInterceptor.wasChallengedRecently("other.test"))
        blocked = false
        c.newCall(Request.Builder().url("https://memo.test/x").build()).execute().close()
        assertFalse(CloudflareInterceptor.wasChallengedRecently("memo.test"))
    }

    @Test
    fun theRequestsOwnCookiesWin() {
        assertEquals(
            "a=1; cf_clearance=x",
            CloudflareInterceptor.mergeCookies("a=1", "a=2; cf_clearance=x")
        )
        assertEquals("cf_clearance=x", CloudflareInterceptor.mergeCookies(null, "cf_clearance=x"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CloudflareSolveTest {

    private val page = "<title>Just a moment...</title><script src=\"/cdn-cgi/challenge-platform/x.js\"></script>"
    private val seenCookies = java.util.Collections.synchronizedList(mutableListOf<String>())

    @org.junit.Before
    fun setUp() {
        WebViewSupport.init(ApplicationProvider.getApplicationContext())
        CloudflareInterceptor.forgetFailures()
    }

    // Answers a challenge unless the request carries a clearance cookie.
    private fun client(solver: (String, String) -> Boolean) = OkHttpClient.Builder()
        .addInterceptor(CloudflareInterceptor(solveTimeoutMs = 1_000, solver = solver))
        .addInterceptor(Interceptor { chain ->
            val cookie = chain.request().header("Cookie").orEmpty()
            seenCookies += cookie
            val ok = "cf_clearance=" in cookie
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (ok) 200 else 403).message("").header("Server", "cloudflare")
                .body((if (ok) "ok" else page).toResponseBody("text/html".toMediaType())).build()
        }).build()

    private fun get(c: OkHttpClient, host: String) =
        c.newCall(Request.Builder().url("https://$host/x").build()).execute().use { it.code }

    @Test
    fun `a failing solve happens once for concurrent requests and again only after forgetFailures`() {
        val solves = AtomicInteger()
        val c = client { _, _ -> solves.incrementAndGet(); Thread.sleep(300); false }
        val pool = Executors.newFixedThreadPool(5)
        val started = System.currentTimeMillis()
        val codes = (1..5).map { pool.submit<Int> { get(c, "fail.test") } }.map { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(List(5) { 403 }, codes)
        assertEquals(1, solves.get())
        assertTrue(System.currentTimeMillis() - started < 5_000)

        assertEquals(403, get(c, "fail.test"))
        assertEquals(1, solves.get())
        CloudflareInterceptor.forgetFailures()
        assertEquals(403, get(c, "fail.test"))
        assertEquals(2, solves.get())
    }

    @Test
    fun `a solve that sets the cookie retries the request with the WebView identity`() {
        val c = client { _, url ->
            CookieManager.getInstance().setCookie(url, "cf_clearance=abc; Path=/")
            true
        }
        assertEquals(200, get(c, "ok.test"))
        assertTrue(seenCookies.last().contains("cf_clearance=abc"))
        // Cleared: a later request sends the cookie straight away and needs no solve.
        assertEquals(200, get(c, "ok.test"))
    }
}
