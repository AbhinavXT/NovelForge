package com.abhinavxt.novelforge.data.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.abhinavxt.novelforge.data.source.PageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Optional re-encode of downloaded comic pages to save space: pages wider than the chosen limit are
 * scaled down and written as lossy WebP, kept only when the result is smaller. Anything that cannot
 * be decoded, animated GIFs and very tall webtoon strips keep their original bytes.
 */
object PageShrink {
    /** Widths offered in settings; 0 is Off. */
    val CHOICES = listOf(0, 1080, 1440)
    const val MAX_DECODE_HEIGHT = 16_384
    const val QUALITY = 80
    /** Largest decoded bitmap (~96 MB as ARGB_8888); [ShrinkingImageHttp] runs at most three at once. */
    const val MAX_DECODE_PIXELS = 24_000_000L

    /** Active limit in px; 0 = off. Set from [ComicStoragePrefs] at startup and when the setting changes. */
    @Volatile var maxWidth: Int = 0

    /** Target size when a [w]x[h] page must shrink to [maxW] wide, or null when it already fits (or shrinking is off). */
    fun shrinkTarget(w: Int, h: Int, maxW: Int): Pair<Int, Int>? {
        if (maxW <= 0 || w <= 0 || h <= 0 || w <= maxW) return null
        val newH = (h.toLong() * maxW / w).toInt().coerceAtLeast(1)
        return maxW to newH
    }

    /** Largest power of two that keeps the decoded width at least [target]. */
    fun sampleSizeFor(w: Int, target: Int): Int {
        var s = 1
        while (target > 0 && w / (s * 2) >= target) s *= 2
        return s
    }

    /** The file name with its extension swapped for [ext]. */
    fun renamedTo(name: String, ext: String): String = name.substringBeforeLast('.', name) + "." + ext

    /** Target size for a page of type [ext], or null when it must keep its bytes (gif, unknown, too tall, fits already). */
    internal fun candidate(ext: String?, w: Int, h: Int, maxW: Int): Pair<Int, Int>? {
        if (ext == null || ext == "gif" || h > MAX_DECODE_HEIGHT) return null
        val target = shrinkTarget(w, h, maxW) ?: return null
        // Over budget at the smallest sample that keeps the target width: keep the original rather than risk an OOM.
        if (decodedPixels(w, h, sampleSizeFor(w, target.first)) > MAX_DECODE_PIXELS) return null
        return target
    }

    /** Pixels of a [w]x[h] image decoded with [sample]. */
    fun decodedPixels(w: Int, h: Int, sample: Int): Long = (w / sample).toLong() * (h / sample)

    /** True for an animated WebP (VP8X animation flag); those keep their bytes like gif. */
    fun isAnimatedWebp(file: File): Boolean = try {
        val b = ByteArray(21)
        val n = file.inputStream().use { it.read(b) }
        n == 21 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && String(b, 8, 4, Charsets.US_ASCII) == "WEBP" &&
            String(b, 12, 4, Charsets.US_ASCII) == "VP8X" && (b[20].toInt() and 0x02) != 0
    } catch (e: Exception) { false }

    /**
     * Rewrites [file] in place as WebP when it is wider than [maxW]. Returns true when the file
     * changed. Never throws; on any problem the original file is left untouched.
     */
    fun shrinkInPlace(file: File, maxW: Int = maxWidth): Boolean {
        if (maxW <= 0) return false
        val tmp = File(file.parentFile, file.name + ".shrink")
        var src: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            val ext = RemoteChapterDownloader.sniffExtension(file)
            val (w, h) = RemoteChapterDownloader.decodeBounds(file) ?: return false
            if (ext == "webp" && isAnimatedWebp(file)) return false
            val target = candidate(ext, w, h, maxW) ?: return false
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSizeFor(w, target.first) }
            src = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return false
            scaled = if (src.width > target.first) Bitmap.createScaledBitmap(src, target.first, target.second, true) else src
            @Suppress("DEPRECATION")
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            val ok = tmp.outputStream().use { scaled.compress(format, QUALITY, it) }
            if (!ok || tmp.length() <= 0 || tmp.length() >= file.length()) return false
            return tmp.renameTo(file) || (file.delete() && tmp.renameTo(file))
        } catch (e: Throwable) {
            return false
        } finally {
            if (scaled != null && scaled !== src) scaled.recycle()
            src?.recycle()
            tmp.delete()
        }
    }
}

/**
 * Wraps a transport so each successfully fetched page is shrunk (when the setting is on) before the
 * session sniffs its type, so the stored extension and recorded size describe the shrunk file.
 */
class ShrinkingImageHttp(private val inner: ImageHttp, private val shrink: (File) -> Unit = { PageShrink.shrinkInPlace(it) }) : ImageHttp {
    override suspend fun fetch(request: PageRequest, dest: File, maxBytes: Long): ImageResult {
        val r = inner.fetch(request, dest, maxBytes)
        // Outside the host permit (inner has returned). Decoding and encoding are CPU work, and bounded to limit memory.
        if (r.status in 200..299 && dest.isFile) lanes.withPermit { withContext(Dispatchers.Default) { shrink(dest) } }
        return r
    }

    private companion object {
        val lanes = Semaphore(3)
    }
}
