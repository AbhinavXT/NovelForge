package com.abhinavxt.novelforge.data.source.net

import com.abhinavxt.novelforge.data.source.plugin.PluginRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException

class WebViewPluginHttpTest {

    private class Fake(
        var fetchResult: () -> WebFetchResult = { ok("fetched") },
        var navResult: () -> WebFetchResult = { ok("navigated") },
    ) : Fetcher {
        val fetched = mutableListOf<Pair<String, PluginRequest>>()
        val navigated = mutableListOf<String>()
        override fun fetch(origin: String, req: PluginRequest): WebFetchResult { fetched += origin to req; return fetchResult() }
        override fun navigate(url: String): WebFetchResult { navigated += url; return navResult() }
    }

    private val challenge = WebFetchResult(403, "https://a.test/x", "<html>Just a moment...</html>")
    private val challenged = mutableListOf<String>()

    private fun http(f: Fetcher) = WebViewPluginHttp(f, { challenged += it }, { false })
    private fun get(url: String = "https://a.test/x") = PluginRequest(url, "GET", emptyMap(), null)

    @Test fun postPassesMethodBodyHeadersAndOrigin() {
        val f = Fake()
        val req = PluginRequest("https://a.test:8443/ajax", "POST", mapOf("X-A" to "1"), "a=b")
        val r = http(f).execute(req)
        assertEquals("fetched", r.body)
        assertEquals("https://a.test:8443" to req, f.fetched.single())
    }

    @Test fun redirectFinalUrlKept() {
        val f = Fake(fetchResult = { WebFetchResult(200, "https://a.test/final", "x", mapOf("k" to "v")) })
        val r = http(f).execute(get())
        assertEquals("https://a.test/final", r.url)
        assertEquals("v", r.headers["k"])
    }

    @Test fun getFallsBackToNavigateOnFetchError() {
        val f = Fake(fetchResult = { throw IOException("TypeError") })
        assertEquals("navigated", http(f).execute(get()).body)
        assertEquals(listOf("https://a.test/x"), f.navigated)
    }

    @Test fun postDoesNotFallBack() {
        val f = Fake(fetchResult = { throw IOException("TypeError") })
        val e = assertThrows(IOException::class.java) {
            http(f).execute(PluginRequest("https://a.test/x", "POST", emptyMap(), "b"))
        }
        assertEquals("TypeError", e.message)
        assertTrue(f.navigated.isEmpty())
    }

    @Test fun challengeReportsAndGetTriesNavigate() {
        val f = Fake(fetchResult = { challenge })
        assertEquals("navigated", http(f).execute(get()).body)
        assertEquals(listOf("a.test"), challenged)
    }

    @Test fun challengePageServedAs200OnNavigateIsReported() {
        val page = WebFetchResult(200, "https://a.test/x", "<html><title>Just a moment...</title></html>")
        val f = Fake(fetchResult = { throw IOException("TypeError") }, navResult = { page })
        assertThrows(BrowserCheckRequiredException::class.java) { http(f).execute(get()) }
        assertEquals(listOf("a.test"), challenged)
    }

    @Test fun challengeOnPostIsReturnedNotRetried() {
        val f = Fake(fetchResult = { challenge })
        val r = http(f).execute(PluginRequest("https://a.test/x", "POST", emptyMap(), "b"))
        assertEquals(403, r.status)
        assertEquals(listOf("a.test"), challenged)
        assertTrue(f.navigated.isEmpty())
    }

    @Test fun forbiddenGetIsRetriedAsPageButNotReportedAsChallenge() {
        val f = Fake(fetchResult = { WebFetchResult(403, "https://a.test/x", "<html>Sorry, you have been blocked</html>") })
        assertEquals("navigated", http(f).execute(get()).body)
        assertTrue(challenged.isEmpty())
    }

    @Test fun unavailableGetIsRetriedAsPage() {
        val f = Fake(fetchResult = { WebFetchResult(503, "https://a.test/x", "<html>Service Unavailable</html>") })
        assertEquals("navigated", http(f).execute(get()).body)
    }

    @Test fun forbiddenPostIsReturnedNotRetried() {
        val f = Fake(fetchResult = { WebFetchResult(403, "https://a.test/x", "no") })
        assertEquals(403, http(f).execute(PluginRequest("https://a.test/x", "POST", emptyMap(), "b")).status)
        assertTrue(f.navigated.isEmpty())
    }

    @Test fun plainForbiddenIsNotAChallenge() {
        assertFalse(WebViewPluginHttp.isChallengeBody(403, "<html>Forbidden</html>"))
        assertFalse(WebViewPluginHttp.isChallengeBody(200, "Just a moment..."))
        assertTrue(WebViewPluginHttp.isChallengeBody(503, "x challenge-platform y"))
    }

    @Test fun serviceUnavailableWithOnlyThePassiveScriptIsNotHeld() {
        val page = WebFetchResult(503, "https://a.test/x", "<html>Origin down <script src=\"/cdn-cgi/challenge-platform/scripts/jsd/main.js\"></script></html>")
        assertFalse(WebViewPluginHttp.isStillChallenged(503, page.body))
        val f = Fake(fetchResult = { page }, navResult = { page })
        assertEquals(503, http(f).execute(get()).status)
        assertTrue(challenged.isEmpty())
    }

    @Test fun realInterstitialIsStillChallengedOnAnyStatus() {
        assertTrue(WebViewPluginHttp.isStillChallenged(503, "<title>Just a moment...</title>"))
        assertTrue(WebViewPluginHttp.isStillChallenged(403, "window._cf_chl_opt={}"))
        assertTrue(WebViewPluginHttp.isStillChallenged(200, "<title>Just a moment...</title>"))
        assertFalse(WebViewPluginHttp.isStillChallenged(200, "challenge-platform"))
    }

    @Test fun oversizedBodyRejected() {
        val f = Fake(fetchResult = { ok("a".repeat(WebViewPluginHttp.MAX_BODY + 1)) })
        assertThrows(IOException::class.java) { http(f).execute(get()) }
    }

    @Test fun interruptCancels() {
        val f = Fake()
        Thread.currentThread().interrupt()
        try {
            assertThrows(InterruptedIOException::class.java) { http(f).execute(get()) }
        } finally {
            Thread.interrupted()
        }
        assertTrue(f.fetched.isEmpty())
    }

    @Test fun interruptFromFetcherSkipsFallback() {
        val f = Fake(fetchResult = { throw InterruptedIOException("Canceled") })
        assertThrows(InterruptedIOException::class.java) { http(f).execute(get()) }
        assertTrue(f.navigated.isEmpty())
    }

    @Test fun mainThreadRejected() {
        val h = WebViewPluginHttp(Fake(), isMainThread = { true })
        assertThrows(IOException::class.java) { h.execute(get()) }
    }

    @Test fun jsStringEscapes() {
        val s = WebViewPluginHttp.jsString("a\"b\\c\nd\re</script>' ")
        assertEquals("\"a\\\"b\\\\c\\nd\\re\\u003c/script\\u003e\\u0027\\u2028\"", s)
        val script = WebViewPluginHttp.buildFetchScript(
            "r1",
            PluginRequest("https://a.test/?q=\"</script>", "POST", mapOf("X\"" to "v\n"), "x'</script>"),
        )
        assertFalse("</script>" in script)
        assertTrue("body:\"x\\u0027\\u003c/script\\u003e\"" in script)
    }

    @Test fun jsStringEscapesLineSeparators() {
        assertEquals("\"\\u2028\\u2029\"", WebViewPluginHttp.jsString("\u2028\u2029"))
    }

    @Test fun scriptChecksSizeBeforeStringify() {
        val script = WebViewPluginHttp.buildFetchScript("r1", PluginRequest("https://a.test/", "GET", emptyMap(), null))
        val check = script.indexOf("t.length>${WebViewPluginHttp.MAX_BODY}")
        assertTrue(check in 0 until script.indexOf("text:t"))
        assertTrue("Response too large" in script)
    }

    @Test fun cleanupScriptDeletesResultAndTombstonesAnUnparkedFetch() {
        val js = WebViewPluginHttp.buildCleanupScript("r1")
        assertTrue(js.contains("delete w.__nf[k]"))
        assertTrue(js.contains("delete w.__nfb[k]"))
        assertTrue(js.contains("if(!parked)w.__nft[k]=1"))
    }

    @Test fun sameOriginDecision() {
        assertTrue(WebViewPluginHttp.sameOrigin("https://a.test/robots.txt", "https://a.test:443/x?y"))
        assertFalse(WebViewPluginHttp.sameOrigin("https://www.a.test/robots.txt", "https://a.test/x"))
        assertFalse(WebViewPluginHttp.sameOrigin("https://a.test/", "http://a.test/"))
        assertFalse(WebViewPluginHttp.sameOrigin("not a url", "https://a.test/"))
    }

    @Test fun challengeStillThereAfterPageLoadThrowsBrowserCheck() {
        val f = Fake(fetchResult = { challenge }, navResult = { challenge })
        assertThrows(BrowserCheckRequiredException::class.java) { http(f).execute(get()) }
        assertTrue("a.test" in challenged)
    }

    @Test fun challengeClearedByPageLoadIsReturned() {
        val f = Fake(fetchResult = { challenge }, navResult = { ok("chapter text") })
        assertEquals("chapter text", http(f).execute(get()).body)
    }

    @Test fun stillChallengedDecision() {
        assertTrue(WebViewPluginHttp.isStillChallenged(403, "<html>Just a moment...</html>"))
        assertFalse(WebViewPluginHttp.isStillChallenged(503, "x challenge-platform y"))
        // A served interstitial is a challenge even with a 200.
        assertTrue(WebViewPluginHttp.isStillChallenged(200, "<html><title>Just a moment...</title>"))
        assertTrue(WebViewPluginHttp.isStillChallenged(200, "window._cf_chl_opt={}"))
        // Ordinary Cloudflare pages carry the passive script; a chapter may say the words.
        assertFalse(WebViewPluginHttp.isStillChallenged(200, "<script src=\"/cdn-cgi/challenge-platform/scripts/jsd/main.js\">"))
        assertFalse(WebViewPluginHttp.isStillChallenged(200, "He said, \"Just a moment...\" and left."))
        assertFalse(WebViewPluginHttp.isStillChallenged(404, "not found"))
    }

    private companion object {
        fun ok(body: String) = WebFetchResult(200, "https://a.test/x", body)
    }
}
