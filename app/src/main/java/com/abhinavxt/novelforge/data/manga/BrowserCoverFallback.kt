package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.source.net.BrowserCheckRequiredException
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * Cover loads (Coil's OkHttp client) for plugin sources with "Load through browser" on. The direct request goes
 * first; when it is refused (403/503) or does not return an image, the cover is read through the browser, the
 * same rule and the same browser path as chapter images ([BrowserImageLogic.needsBrowser], [BrowserImageSource]).
 * The browser's image is handed back as an ordinary 200 response so Coil caches it on disk like any cover.
 * Nothing is solved in the background: a challenge the browser cannot pass just leaves the original response.
 * Covers of sources that are not in browser mode never reach the browser.
 */
class BrowserCoverInterceptor(
    private val isBrowserCover: (url: String) -> Boolean,
    private val browser: BrowserImageSource,
    private val onChallenged: (host: String) -> Unit = {},
    private val permitsPerHost: Int = MAX_PER_HOST,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (request.method != "GET") return response
        val url = request.url.toString()
        val head = if (response.code in 200..299) {
            runCatching { response.peekBody(16).bytes() }.getOrNull()
        } else null
        if (!BrowserImageLogic.needsBrowser(response.code, head)) return response
        if (!isBrowserCover(url)) return response

        val sem = semaphores.getOrPut("$permitsPerHost@${request.url.host}") { Semaphore(permitsPerHost) }
        sem.acquire()
        val got = try {
            browser.fetch(url, BrowserImageLogic.MAX_BROWSER_BYTES)
        } catch (e: BrowserCheckRequiredException) {
            onChallenged(request.url.host)
            return response
        } catch (e: java.io.InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            return response
        } finally {
            sem.release()
        }
        val ext = BrowserImageLogic.imageExtension(got.bytes.copyOf(minOf(got.bytes.size, 16)))
        if (got.status !in 200..299 || ext == null) {
            if (BrowserImageLogic.classify(got.status, got.bytes) == BrowserImageVerdict.Challenge) onChallenged(request.url.host)
            return response
        }
        response.close()
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", mimeFor(ext))
            .body(got.bytes.toResponseBody(mimeFor(ext).toMediaTypeOrNull()))
            .build()
    }

    companion object {
        /** Same cap as the chapter image host limit; the browser pool keeps one view free for pages. */
        const val MAX_PER_HOST = 2
        private val semaphores = ConcurrentHashMap<String, Semaphore>()

        fun mimeFor(ext: String): String = when (ext) {
            "jpg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "avif" -> "image/avif"
            "heic" -> "image/heic"
            else -> "application/octet-stream"
        }
    }
}
