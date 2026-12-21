package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.net.BrowserCheckRequiredException
import com.abhinavxt.novelforge.data.source.net.WebBytes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class BrowserFallbackImageHttpTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 0x4A, 0x46, 0x49, 0x46, 0, 1, 2, 3)
    private val html = "<html><head><title>Just a moment...</title></head></html>".toByteArray()

    private fun dest() = File.createTempFile("page", ".part").also { it.deleteOnExit() }
    private val req = PageRequest("https://cdn.example/a/1.jpg")

    private fun inner(status: Int, body: ByteArray? = null, calls: IntArray = IntArray(1)) = ImageHttp { _, d, _ ->
        calls[0]++
        if (body != null) d.writeBytes(body)
        ImageResult(status)
    }

    @Test fun decisionRules() {
        assertTrue(BrowserImageLogic.needsBrowser(403, null))
        assertTrue(BrowserImageLogic.needsBrowser(503, null))
        assertTrue(BrowserImageLogic.needsBrowser(200, html.copyOf(16)))
        assertFalse(BrowserImageLogic.needsBrowser(200, jpeg))
        assertFalse(BrowserImageLogic.needsBrowser(404, null))
        assertFalse(BrowserImageLogic.needsBrowser(429, null))
    }

    @Test fun sniffsMagicBytes() {
        assertEquals("jpg", BrowserImageLogic.imageExtension(jpeg))
        assertNull(BrowserImageLogic.imageExtension(html))
        assertNull(BrowserImageLogic.imageExtension(ByteArray(3)))
    }

    @Test fun classifiesBrowserAnswers() {
        assertEquals(BrowserImageVerdict.Image, BrowserImageLogic.classify(200, jpeg))
        assertEquals(BrowserImageVerdict.Challenge, BrowserImageLogic.classify(200, html))
        assertEquals(BrowserImageVerdict.Challenge, BrowserImageLogic.classify(403, "cf-browser-verification".toByteArray()))
        assertEquals(BrowserImageVerdict.HttpError(404), BrowserImageLogic.classify(404, "gone".toByteArray()))
        assertEquals(BrowserImageVerdict.NotImage, BrowserImageLogic.classify(200, "plain text".toByteArray()))
    }

    @Test fun nonBrowserSourceNeverTouchesBrowser() = runBlocking {
        val http = BrowserFallbackImageHttp(inner(403), { _, _ -> fail("browser used"); error("x") })
        assertEquals(403, http.fetch(req, dest(), 1000).status)
    }

    @Test fun okImageSkipsBrowser() = runBlocking {
        val http = BrowserFallbackImageHttp(inner(200, jpeg), { _, _ -> fail("browser used"); error("x") })
        assertEquals(200, withContext(BrowserImageMode()) { http.fetch(req, dest(), 1000) }.status)
    }

    @Test fun refusedImageFallsBackToBrowser() = runBlocking {
        val d = dest()
        val http = BrowserFallbackImageHttp(inner(403), { url, _ -> assertEquals(req.url, url); WebBytes(200, "image/jpeg", jpeg) })
        assertEquals(200, withContext(BrowserImageMode()) { http.fetch(req, d, 1000) }.status)
        assertArrayEquals(jpeg, d.readBytes())
    }

    @Test fun htmlWith200FallsBack() = runBlocking {
        val d = dest()
        val http = BrowserFallbackImageHttp(inner(200, html), { _, _ -> WebBytes(200, "image/jpeg", jpeg) })
        assertEquals(200, withContext(BrowserImageMode()) { http.fetch(req, d, 1000) }.status)
        assertArrayEquals(jpeg, d.readBytes())
    }

    @Test fun persistentChallengeRaisesBrowserCheck() = runBlocking {
        var host: String? = null
        val http = BrowserFallbackImageHttp(inner(403), { _, _ -> WebBytes(403, "text/html", html) }, { host = it })
        try {
            withContext(BrowserImageMode()) { http.fetch(req, dest(), 1000) }
            fail("expected browser check")
        } catch (e: BrowserCheckRequiredException) {
            assertEquals("cdn.example", host)
        }
    }

    @Test fun browserHttpErrorIsReportedAsStatus() = runBlocking {
        val http = BrowserFallbackImageHttp(inner(403), { _, _ -> WebBytes(404, "text/plain", "no".toByteArray()) })
        assertEquals(404, withContext(BrowserImageMode()) { http.fetch(req, dest(), 1000) }.status)
    }

    @Test fun browserIoErrorKeepsTheOriginalAnswer() = runBlocking {
        val d = dest()
        val http = BrowserFallbackImageHttp(inner(403), { _, _ -> throw java.io.IOException("Browser request timed out") })
        // The 403 must come back so the session can refresh the page links.
        assertEquals(403, withContext(BrowserImageMode()) { http.fetch(req, d, 1000) }.status)
    }

    @Test fun cancellationAndBrowserCheckAreNotSwallowed() = runBlocking {
        val interrupted = BrowserFallbackImageHttp(inner(403), { _, _ -> throw java.io.InterruptedIOException("Canceled") })
        try { withContext(BrowserImageMode()) { interrupted.fetch(req, dest(), 1000) }; fail("expected") } catch (e: java.io.InterruptedIOException) {}
        val check = BrowserFallbackImageHttp(inner(403), { _, _ -> throw BrowserCheckRequiredException() })
        try { withContext(BrowserImageMode()) { check.fetch(req, dest(), 1000) }; fail("expected") } catch (e: BrowserCheckRequiredException) {}
    }

    @Test fun browserReadIsCappedAtTenMegabytes() = runBlocking {
        var asked = 0L
        val http = BrowserFallbackImageHttp(inner(403), { _, max -> asked = max; WebBytes(200, "image/jpeg", jpeg) })
        withContext(BrowserImageMode()) { http.fetch(req, dest(), 25L * 1024 * 1024) }
        assertEquals(10L * 1024 * 1024, asked)
        withContext(BrowserImageMode()) { http.fetch(req, dest(), 4096) }
        assertEquals(4096L, asked)
    }

    @Test fun sniffsBmpHeicAndAvifBrands() {
        fun ftyp(brand: String) = byteArrayOf(0, 0, 0, 24) + "ftyp".toByteArray() + brand.toByteArray() + byteArrayOf(0, 0)
        assertEquals("avif", BrowserImageLogic.imageExtension(ftyp("avif")))
        assertEquals("avif", BrowserImageLogic.imageExtension(ftyp("mif1")))
        assertEquals("heic", BrowserImageLogic.imageExtension(ftyp("heic")))
        assertNull(BrowserImageLogic.imageExtension(ftyp("mp42")))
        val bmp = "BM".toByteArray() + byteArrayOf(10, 0, 0, 0, 0, 0, 0, 0, 54, 0, 0, 0)
        assertEquals("bmp", BrowserImageLogic.imageExtension(bmp))
        assertNull(BrowserImageLogic.imageExtension("BMxxxxxxxxxxxx".toByteArray()))
        // the app's own file sniff agrees
        val f = File.createTempFile("sniff", ".part").also { it.deleteOnExit(); it.writeBytes(ftyp("mif1")) }
        assertEquals("avif", RemoteChapterDownloader.sniffExtension(f))
        f.writeBytes(bmp)
        assertEquals("bmp", RemoteChapterDownloader.sniffExtension(f))
    }
}
