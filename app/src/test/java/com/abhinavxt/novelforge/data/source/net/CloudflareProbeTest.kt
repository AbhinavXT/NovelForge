package com.abhinavxt.novelforge.data.source.net

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** With a [BrowserCheck.Probe] on the request, a challenge is reported at once instead of solved. */
class CloudflareProbeTest {

    private val challengePage = "<title>Just a moment...</title><script src=\"/cdn-cgi/challenge-platform/x.js\"></script>"

    private fun client(code: Int = 403, body: String = challengePage): OkHttpClient {
        val fakeNetwork = Interceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
                .header("Server", "cloudflare")
                .body(body.toResponseBody("text/html".toMediaType())).build()
        }
        // The solver can't start on the JVM (no WebView); a long timeout would show up as a hang if it were tried.
        return OkHttpClient.Builder().addInterceptor(CloudflareInterceptor(solveTimeoutMs = 60_000)).addInterceptor(fakeNetwork).build()
    }

    @Test
    fun `a tagged request gets the challenge back at once and marks the probe`() {
        val probe = BrowserCheck.Probe()
        val request = Request.Builder().url("https://site.test/search").tag(BrowserCheck.Probe::class.java, probe).build()
        val started = System.currentTimeMillis()
        client().newCall(request).execute().use { response ->
            assertEquals(403, response.code)
            assertTrue(CloudflareInterceptor.isChallenge(response))
        }
        assertTrue(probe.hit)
        assertTrue("took ${System.currentTimeMillis() - started}ms", System.currentTimeMillis() - started < 2_000)
    }

    @Test
    fun `the probe in the coroutine context is what the request is tagged with`() = runBlocking {
        val probe = BrowserCheck.Probe()
        assertEquals(null, BrowserCheck.current())
        withContext(BrowserCheck.element(probe)) { assertEquals(probe, BrowserCheck.current()) }
        assertEquals(null, BrowserCheck.current())
    }

    @Test
    fun `without a probe the probe flag is untouched and the solver path is taken`() {
        // No WebView context on the JVM, so the solver path returns the response as is.
        val untagged = Request.Builder().url("https://site.test/search").build()
        client().newCall(untagged).execute().use { assertEquals(403, it.code) }

        // A probe-tagged request to a non-challenge answer is not marked.
        val probe = BrowserCheck.Probe()
        val tagged = Request.Builder().url("https://site.test/search").tag(BrowserCheck.Probe::class.java, probe).build()
        client(code = 200, body = "ok").newCall(tagged).execute().use { assertEquals(200, it.code) }
        assertFalse(probe.hit)
    }
}
