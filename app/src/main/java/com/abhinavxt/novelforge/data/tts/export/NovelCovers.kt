package com.abhinavxt.novelforge.data.tts.export

import android.content.Context
import android.graphics.Bitmap
import coil.request.ImageRequest
import com.abhinavxt.novelforge.util.Logger
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Turns a novel's cover location into export-ready JPEG bytes. A cover problem never fails a job: it means no cover. */
object NovelCovers {
    /**
     * A local path or file:// URI is read from disk; an http(s) URL goes through [fetch] (the app's image loader, so the
     * library's cache is reused). Anything that fails gives null.
     */
    suspend fun resolve(path: String?, fetch: suspend (String) -> ByteArray?): ByteArray? {
        if (path.isNullOrBlank()) return null
        return try {
            val isRemote = path.startsWith("http://", ignoreCase = true) || path.startsWith("https://", ignoreCase = true)
            if (isRemote) CoverArt.fromBytes(fetch(path)) else CoverArt.fromPath(path)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}

/** Loads a cover through the app's global Coil loader (memory/disk cache first, referer/plugin headers on a miss). */
object CoilCoverFetcher {
    private const val TAG = "CoilCoverFetcher"
    private const val TIMEOUT_MS = 15_000L

    suspend fun fetch(context: Context, url: String): ByteArray? = try {
        withTimeoutOrNull(TIMEOUT_MS) {
            val request = ImageRequest.Builder(context)
                .data(url)
                .size(CoverArt.MAX_SIDE)
                .allowHardware(false)
                .build()
            val drawable = coil.Coil.imageLoader(context).execute(request).drawable
            (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { bmp ->
                ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "cover load failed: ${e.message}")
        null
    }
}
