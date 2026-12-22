package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.source.net.BrowserCheckRequiredException
import com.abhinavxt.novelforge.data.source.net.WebBytes
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserCoverInterceptorTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 0x4A, 0x46, 0x49, 0x46, 0, 1, 2, 3)

    private fun run(
        status: Int, body: String = "x", browserMode: Boolean = true, calls: IntArray = IntArray(1),
        browser: BrowserImageSource = BrowserImageSource { _, _ -> calls[0]++; WebBytes(200, "image/jpeg", jpeg) },
        onChallenged: (String) -> Unit = {},
        recently: Boolean = false,
        contentType: String = "text/html",
    ): okhttp3.Response {
        val canned = okhttp3.Interceptor { chain ->
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(status).message("m")
                .body(body.toResponseBody(contentType.toMediaTypeOrNull())).build()
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(BrowserCoverInterceptor({ browserMode }, browser, onChallenged, recentlyChallenged = { recently }))
            .addInterceptor(canned).build()
        val r = client.newCall(Request.Builder().url("https://cdn.example/c.jpg").build()).execute()
        return r.newBuilder().body(r.body!!.bytes().toResponseBody(r.body!!.contentType())).build()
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

    @Test fun recentlyChallengedHostSkipsBrowser() {
        val calls = IntArray(1)
        assertEquals(403, run(403, calls = calls, recently = true).code)
        assertEquals(0, calls[0])
    }

    @Test fun nonHtmlNonImage2xxIsNotRetried() {
        val calls = IntArray(1)
        assertEquals(200, run(200, "<svg xmlns=\"x\"/>", calls = calls, contentType = "image/svg+xml").code)
        assertEquals(0, calls[0])
    }

    @Test fun fallThroughBodyIsReadable() {
        val r = run(403, "blocked", browser = { _, _ -> throw java.io.IOException("x") })
        assertEquals("blocked", r.body!!.string())
    }

    @Test fun canceledCallDoesNotReturnBrowserImage() {
        val canceled = okhttp3.Interceptor { chain -> chain.call().cancel(); chain.proceed(chain.request()) }
        val canned = okhttp3.Interceptor { chain ->
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(403).message("m")
                .body("x".toResponseBody(null)).build()
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(canceled)
            .addInterceptor(BrowserCoverInterceptor({ true }, { _, _ -> WebBytes(200, "image/jpeg", jpeg) }))
            .addInterceptor(canned).build()
        try {
            client.newCall(Request.Builder().url("https://cdn.example/c.jpg").build()).execute().close()
            org.junit.Assert.fail("expected cancel")
        } catch (e: java.io.IOException) { /* canceled */ }
    }
}
