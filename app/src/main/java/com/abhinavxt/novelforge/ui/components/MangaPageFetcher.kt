package com.abhinavxt.novelforge.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.Options
import coil.size.Dimension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import com.abhinavxt.novelforge.data.manga.decodeSampleSize
import kotlin.math.max

/**
 * A horizontal band [top, bottom) of a manga page image, in source pixels. Very tall webtoon pages
 * are requested as several of these so no single decode is larger than about 1.5 screens.
 */
data class PageSlice(val file: File, val top: Int, val bottom: Int, val left: Int = 0, val right: Int = -1)

/** Memory-cache key. Page files are immutable once imported, so path, bounds and size are enough (no disk access). */
class PageSliceKeyer : Keyer<PageSlice> {
    override fun key(data: PageSlice, options: Options): String {
        val w = (options.size.width as? Dimension.Pixels)?.px ?: -1
        val h = (options.size.height as? Dimension.Pixels)?.px ?: -1
        return "manga:${data.file.path}:${data.left}:${data.right}:${data.top}:${data.bottom}:${w}x$h"
    }
}

/**
 * Decodes one [PageSlice] with BitmapRegionDecoder and a power-of-two inSampleSize chosen from the
 * requested width (falling back to the screen width when the request has no width). JPEGs use
 * RGB_565 to halve the memory of a decoded strip.
 */
class MangaPageFetcher(
    private val data: PageSlice,
    private val options: Options
) : Fetcher {

    override suspend fun fetch(): FetchResult = runInterruptible(Dispatchers.IO) {
        val targetWidth = (options.size.width as? Dimension.Pixels)?.px
            ?: options.context.resources.displayMetrics.widthPixels
        val metrics = options.context.resources.displayMetrics
        val bitmap = decode(data, targetWidth, metrics.widthPixels, metrics.heightPixels)
        DrawableResult(
            drawable = BitmapDrawable(options.context.resources, bitmap),
            isSampled = true,
            dataSource = DataSource.DISK
        )
    }

    class Factory : Fetcher.Factory<PageSlice> {
        override fun create(data: PageSlice, options: Options, imageLoader: ImageLoader): Fetcher =
            MangaPageFetcher(data, options)
    }

    internal companion object {
        private fun isJpeg(file: File): Boolean = file.extension.lowercase().let { it == "jpg" || it == "jpeg" }

        fun decode(slice: PageSlice, targetWidth: Int, screenW: Int, screenH: Int): Bitmap {
            val config = if (isJpeg(slice.file)) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            val decoder = try {
                BitmapRegionDecoder.newInstance(slice.file.path, false)
            } catch (e: Exception) {
                null // GIF/BMP and some odd files: region decoding unsupported.
            }
            if (decoder != null) {
                try {
                    val top = slice.top.coerceIn(0, max(0, decoder.height - 1))
                    val bottom = slice.bottom.coerceIn(top + 1, decoder.height)
                    val left = slice.left.coerceIn(0, max(0, decoder.width - 1))
                    val right = (if (slice.right < 0) decoder.width else slice.right).coerceIn(left + 1, decoder.width)
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = decodeSampleSize(right - left, bottom - top, targetWidth, screenW, screenH)
                        inPreferredConfig = config
                    }
                    return decoder.decodeRegion(Rect(left, top, right, bottom), opts)
                        ?: throw java.io.IOException("Could not decode ${slice.file.name}")
                } finally {
                    decoder.recycle()
                }
            }
            return decodeWholeAndCrop(slice, targetWidth, screenW, screenH, config)
        }

        private fun decodeWholeAndCrop(slice: PageSlice, targetWidth: Int, screenW: Int, screenH: Int, config: Bitmap.Config): Bitmap {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(slice.file.path, bounds)
            // The whole image is decoded here, so the cap applies to its full size.
            val regionW = (if (slice.right < 0) bounds.outWidth else slice.right) - slice.left
            val sample = decodeSampleSize(regionW, bounds.outHeight, targetWidth, screenW, screenH)
            val full = BitmapFactory.decodeFile(
                slice.file.path,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = config
                }
            ) ?: throw java.io.IOException("Could not decode ${slice.file.name}")
            val top = (slice.top / sample).coerceIn(0, full.height - 1)
            val bottom = (slice.bottom / sample).coerceIn(top + 1, full.height)
            val left = (slice.left / sample).coerceIn(0, full.width - 1)
            val right = ((if (slice.right < 0) bounds.outWidth else slice.right) / sample).coerceIn(left + 1, full.width)
            if (top == 0 && bottom == full.height && left == 0 && right == full.width) return full
            val cropped = Bitmap.createBitmap(full, left, top, right - left, bottom - top)
            if (cropped !== full) full.recycle()
            return cropped
        }
    }
}
