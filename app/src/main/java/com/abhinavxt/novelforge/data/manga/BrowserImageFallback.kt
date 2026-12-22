package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.net.BrowserCheckRequiredException
import com.abhinavxt.novelforge.data.source.net.WebBytes
import com.abhinavxt.novelforge.data.source.net.WebViewPluginHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException

/**
 * Coroutine-context marker: the page being fetched belongs to a plugin source with "Load through browser" on,
 * so an image the app's own client cannot get may be fetched through the browser instead.
 */
class BrowserImageMode : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<BrowserImageMode>
}

/** Reads one image through the browser (blocking, off the main thread). */
fun interface BrowserImageSource {
    @Throws(IOException::class)
    fun fetch(url: String, maxBytes: Long): WebBytes
}

/** What the browser's answer for an image amounts to. */
sealed interface BrowserImageVerdict {
    data object Image : BrowserImageVerdict
    data object Challenge : BrowserImageVerdict
    data class HttpError(val status: Int) : BrowserImageVerdict
    data object NotImage : BrowserImageVerdict
}

internal object BrowserImageLogic {
    /** Largest image taken through the browser: the whole body is held in the page and copied out, so it is kept small. */
    const val MAX_BROWSER_BYTES = 10L * 1024 * 1024

    // mif1/msf1 are the generic HEIF brands that AVIF files use; real HEIC files name heic/heix/... first.
    private val AVIF_BRANDS = listOf("avif", "avis", "mif1", "msf1")
    private val HEIC_BRANDS = listOf("heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs")

    /** The file extension for the image whose first bytes are [h] (at least 12), or null when it is not a supported image. */
    fun imageExtension(h: ByteArray): String? {
        if (h.size < 12) return null
        fun at(off: Int, s: String) = s.indices.all { h[off + it] == s[it].code.toByte() }
        return when {
            h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte() && h[2] == 0xFF.toByte() -> "jpg"
            h[0] == 0x89.toByte() && at(1, "PNG") -> "png"
            at(0, "GIF8") -> "gif"
            at(0, "RIFF") && at(8, "WEBP") -> "webp"
            at(0, "BM") && h[6] == 0.toByte() && h[7] == 0.toByte() && h[8] == 0.toByte() && h[9] == 0.toByte() -> "bmp"
            at(4, "ftyp") && AVIF_BRANDS.any { at(8, it) } -> "avif"
            at(4, "ftyp") && HEIC_BRANDS.any { at(8, it) } -> "heic"
            else -> null
        }
    }

    /**
     * Whether the app's own answer for an image should be retried through the browser: the server refused it
     * (403/503, typically a challenge), or said 2xx but sent something that is not an image (a challenge page).
     * [head] is the start of the body when the status was 2xx.
     */
    fun needsBrowser(status: Int, head: ByteArray?): Boolean = when (status) {
        403, 503 -> true
        in 200..299 -> head == null || imageExtension(head) == null
        else -> false
    }

    fun classify(status: Int, bytes: ByteArray): BrowserImageVerdict {
        if (status in 200..299 && imageExtension(bytes.copyOf(minOf(bytes.size, 16))) != null) return BrowserImageVerdict.Image
        val text = String(bytes, 0, minOf(bytes.size, 64 * 1024), Charsets.ISO_8859_1)
        if (WebViewPluginHttp.isStillChallenged(status, text)) return BrowserImageVerdict.Challenge
        return if (status in 200..299) BrowserImageVerdict.NotImage else BrowserImageVerdict.HttpError(status)
    }
}

/**
 * For pages marked [BrowserImageMode] only: tries [inner] first (most image CDNs are not challenged), and
 * if that is refused or does not return an image, fetches the image through the browser from a page on the
 * image's own origin (so the read is same-origin; fetch() cannot set a cross-origin Referer, so a CDN that
 * insists on the source site as Referer may still refuse). A challenge the browser cannot pass raises
 * [BrowserCheckRequiredException]. Everything else passes straight to [inner].
 */
class BrowserFallbackImageHttp(
    private val inner: ImageHttp,
    private val browser: BrowserImageSource,
    private val onChallenged: (host: String) -> Unit = {},
) : ImageHttp {
    override suspend fun fetch(request: PageRequest, dest: File, maxBytes: Long): ImageResult {
        if (currentCoroutineContext()[BrowserImageMode] == null) return inner.fetch(request, dest, maxBytes)
        val first = inner.fetch(request, dest, maxBytes)
        val head = if (first.status in 200..299) runCatching { dest.inputStream().use { it.readNBytesCompat(16) } }.getOrNull() else null
        if (!BrowserImageLogic.needsBrowser(first.status, head)) return first

        val url = request.url.toHttpUrlOrNull() ?: return first
        val got = try {
            withContext(Dispatchers.IO) {
                runInterruptible { browser.fetch(request.url, minOf(maxBytes, BrowserImageLogic.MAX_BROWSER_BYTES)) }
            }
        } catch (e: java.io.InterruptedIOException) {
            throw e
        } catch (e: BrowserCheckRequiredException) {
            throw e
        } catch (e: IOException) {
            // Timeout, network error, cross-origin redirect: the browser could not help, so keep the app client's own
            // answer (a 403 still reaches the link-refresh path).
            return first
        }
        return when (BrowserImageLogic.classify(got.status, got.bytes)) {
            BrowserImageVerdict.Image -> {
                withContext(Dispatchers.IO) { dest.writeBytes(got.bytes) }
                ImageResult(got.status)
            }
            BrowserImageVerdict.Challenge -> {
                onChallenged(url.host)
                throw BrowserCheckRequiredException()
            }
            is BrowserImageVerdict.HttpError -> ImageResult(got.status)
            // Let the page fail as "not a supported image" rather than keep the app client's stale answer.
            BrowserImageVerdict.NotImage -> { withContext(Dispatchers.IO) { dest.writeBytes(got.bytes) }; ImageResult(got.status) }
        }
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val b = ByteArray(n)
        var off = 0
        while (off < n) { val r = read(b, off, n - off); if (r < 0) break; off += r }
        return b.copyOf(off)
    }
}
