package com.abhinavxt.novelforge.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * Cover bitmaps for Glance widgets. A widget update is rendered into RemoteViews, which Android caps at
 * a small total bitmap memory (about 15 MB here), and responsive widgets compose every size variant, so a
 * full-size cover decoded once per variant blows the cap ("Can't show content"). Covers are therefore
 * decoded no larger than [MAX_SIDE_PX] on the long side.
 */
internal object WidgetBitmaps {
    const val MAX_SIDE_PX = 300

    /** Power-of-two inSampleSize so the decoded long side is at least [maxSide] but less than twice it. */
    fun sampleSize(width: Int, height: Int, maxSide: Int = MAX_SIDE_PX): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        val longSide = maxOf(width, height)
        while (longSide / (sample * 2) >= maxSide) sample *= 2
        return sample
    }

    /** Size after an exact scale so the long side is at most [maxSide] (never enlarges). */
    fun scaledSize(width: Int, height: Int, maxSide: Int = MAX_SIDE_PX): Pair<Int, Int> {
        val longSide = maxOf(width, height)
        if (longSide <= maxSide || width <= 0 || height <= 0) return width to height
        val f = maxSide.toFloat() / longSide
        return maxOf(1, Math.round(width * f)) to maxOf(1, Math.round(height * f))
    }

    /** Bytes the bitmap would occupy once decoded at ARGB_8888 after scaling. */
    fun estimatedBytes(width: Int, height: Int, maxSide: Int = MAX_SIDE_PX): Long {
        val (w, h) = scaledSize(width, height, maxSide)
        return w.toLong() * h * 4
    }

    /** Decodes [file] downscaled for a widget, or null when it is missing or unreadable. */
    fun decodeCover(file: File, maxSide: Int = MAX_SIDE_PX): Bitmap? = try {
        if (!file.exists()) null else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxSide) }
            val decoded = BitmapFactory.decodeFile(file.path, opts)
            if (decoded == null) null else {
                val (w, h) = scaledSize(decoded.width, decoded.height, maxSide)
                if (w == decoded.width && h == decoded.height) decoded
                else Bitmap.createScaledBitmap(decoded, w, h, true).also { if (it !== decoded) decoded.recycle() }
            }
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}
