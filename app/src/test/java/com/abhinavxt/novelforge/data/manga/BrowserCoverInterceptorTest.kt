package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.source.net.BrowserCheckRequiredException
import com.abhinavxt.novelforge.data.source.net.WebBytes
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserCoverInterceptorTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 0x4A, 0x46, 0x49, 0x46, 0, 1, 2, 3)

    private fun run(
        status: Int, body: String = "x", browserMode: Boolean = true, calls: IntArray = IntArray(1),
        browser: BrowserImageSource = BrowserImageSource { _, _ -> calls[0]++; WebBytes(200, "image/jpeg", jpeg) },
        onChallenged: (String) -> Unit = {},
    ): okhttp3.Response {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(status).setBody(body))
        server.start()
        try {
            val client = OkHttpClient.Builder()
                .addInterceptor(BrowserCoverInterceptor({ browserMode }, browser, onChallenged)).build()
            val r = client.newCall(Request.Builder().url(server.url("/c.jpg")).build()).execute()
            // read the body while the server is alive
            return r.newBuilder().body(okhttp3.ResponseBody.create(r.body!!.contentType(), r.body!!.bytes())).build()
        } finally { server.shutdown() }
    }

    @Test fun forbiddenCoverComesFromBrowser() {
        val calls = IntArray(1)
        val r = run(403, calls = calls)
        assertEquals(200, r.code)
        assertEquals(1, calls[0])
        assertArrayEquals(jpeg, r.body!!.bytes())
        assertEquals("image/jpeg", r.header("Content-Type"))
    }

    @Test fun challengePageWith200AlsoFallsBack() {
        val calls = IntArray(1)
        assertEquals(200, run(200, "<html>Just a moment</html>", calls = calls).code)
        assertEquals(1, calls[0])
    }

    @Test fun nonBrowserSourceNeverUsesBrowser() {
        val calls = IntArray(1)
        assertEquals(403, run(403, browserMode = false, calls = calls).code)
        assertEquals(0, calls[0])
    }

    @Test fun notFoundDoesNotUseBrowser() {
        val calls = IntArray(1)
        assertEquals(404, run(404, calls = calls).code)
        assertEquals(0, calls[0])
    }

    @Test fun browserCheckKeepsOriginalAndMarksHost() {
        var marked: String? = null
        val r = run(403, browser = { _, _ -> throw BrowserCheckRequiredException() }, onChallenged = { marked = it })
        assertEquals(403, r.code)
        assertEquals(true, marked != null)
    }

    @Test fun browserIoErrorKeepsOriginal() {
        assertEquals(403, run(403, browser = { _, _ -> throw java.io.IOException("x") }).code)
    }

    @Test fun mimeTypes() {
        assertEquals("image/webp", BrowserCoverInterceptor.mimeFor("webp"))
    }
}
