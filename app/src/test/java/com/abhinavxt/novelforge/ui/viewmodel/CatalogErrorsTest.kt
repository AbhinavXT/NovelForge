package com.abhinavxt.novelforge.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class CatalogErrorsTest {
    @Test fun `unknown host shows host only`() {
        val m = friendlyCatalogError(UnknownHostException("Unable to resolve host \"example.com\""))
        assertEquals("Couldn't reach example.com. Check your connection.", m)
        assertEquals("No network connection.", friendlyCatalogError(UnknownHostException(null)))
        val m2 = friendlyCatalogError(IOException("failed", UnknownHostException("https://example.com/a/b?q=secret")))
        assertEquals("Couldn't reach example.com. Check your connection.", m2)
        assertFalse(m2.contains("secret"))
    }

    @Test fun `timeout`() {
        assertEquals("The source took too long to respond.", friendlyCatalogError(SocketTimeoutException("timeout")))
    }

    @Test fun `http status`() {
        assertEquals(
            "The site returned an error (503).",
            friendlyCatalogError(Exception("HTTP 503 for https://a.com/x?token=1")),
        )
    }

    @Test fun `cloudflare message offers the webview`() {
        val m = friendlyCatalogError(Exception("Just a moment..."))
        assertTrue(isBrowserCheckMessage(m))
        assertTrue(m.contains("Open the site"))
        assertFalse(isBrowserCheckMessage("The source failed."))
    }

    @Test fun `cloudflare`() {
        assertTrue(friendlyCatalogError(Exception("Just a moment...")).contains("Cloudflare"))
    }

    @Test fun `plugin message is stripped and capped`() {
        val m = friendlyCatalogError(Exception("popularNovels() failed at https://a.com/p?x=1 " + "z".repeat(300)))
        assertTrue(m.startsWith("The source failed: popularNovels() failed at"))
        assertFalse(m.contains("https"))
        assertTrue(m.length < 160)
    }

    @Test fun `blank message`() {
        assertEquals("The source failed.", friendlyCatalogError(Exception()))
    }

    @Test fun `plugin network error shows the host`() {
        val e = Exception("browseNovels() failed: NetworkError: fetch Unable to resolve host \"nonexistent.invalid\": No address associated with hostname")
        assertEquals("Couldn't reach nonexistent.invalid. Check your connection.", friendlyCatalogError(e))
    }

    @Test fun `plugin connect and timeout errors`() {
        assertEquals("Couldn't reach api.example.com.",
            friendlyCatalogError(Exception("NetworkError: fetch Failed to connect to api.example.com/1.2.3.4:443")))
        assertEquals("The source took too long to respond.",
            friendlyCatalogError(Exception("NetworkError: fetch timed out")))
    }

    @Test fun `browser check errors are told apart from other failures`() {
        assertTrue(isBrowserCheckError(java.io.IOException("HTTP 403 Just a moment...")))
        assertFalse(isBrowserCheckError(java.io.IOException("HTTP 500")))
    }

    private fun challenge(host: String) {
        val page = "<title>Just a moment...</title><script src=\"/cdn-cgi/challenge-platform/x.js\"></script>"
        okhttp3.OkHttpClient.Builder()
            .addInterceptor(com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor(solver = { _, _ -> false }))
            .addInterceptor(okhttp3.Interceptor { chain ->
                okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(403).message("").header("Server", "cloudflare")
                    .body(page.toResponseBody("text/html".toMediaType())).build()
            }).build()
            .newCall(okhttp3.Request.Builder().url("https://$host/x").build()).execute().close()
    }

    @Test fun `empty list from challenged host is a browser check, from other host is empty`() {
        com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.forgetFailures()
        challenge("blocked.catalog.test")
        assertTrue(emptyCatalogIsBlocked(emptyList<String>(), "https://blocked.catalog.test"))
        assertFalse(emptyCatalogIsBlocked(listOf("a"), "https://blocked.catalog.test"))
        assertFalse(emptyCatalogIsBlocked(emptyList<String>(), "https://fine.catalog.test"))
    }

    @Test fun `403 from challenged host is a browser check, from other host is plain http error`() {
        com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.forgetFailures()
        challenge("blocked2.catalog.test")
        val e = IOException("HTTP 403")
        assertEquals(BROWSER_CHECK_MESSAGE, catalogErrorMessage(e, "https://blocked2.catalog.test"))
        assertEquals("The site returned an error (403).", catalogErrorMessage(e, "https://fine.catalog.test"))
    }

    @Test fun `dropped connection never shows the raw socket text`() {
        val e = java.net.SocketException("Software caused connection abort")
        assertEquals(CONNECTION_DROPPED_MESSAGE, friendlyCatalogError(e))
        assertEquals(CONNECTION_DROPPED_MESSAGE, networkErrorMessage(e))
        assertEquals(CONNECTION_DROPPED_MESSAGE, networkErrorMessage(IOException("Connection reset")))
        assertEquals("The source took too long to respond.", networkErrorMessage(java.io.InterruptedIOException("timeout")))
        assertEquals(null, networkErrorMessage(IOException("page larger than 25 MB")))
    }
}
