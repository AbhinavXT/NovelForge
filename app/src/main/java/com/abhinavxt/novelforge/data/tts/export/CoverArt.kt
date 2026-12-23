package com.abhinavxt.novelforge.data.tts.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File

/** Scales a cover to a JPEG (longest side <= [MAX_SIDE], quality [QUALITY]) for embedding. No network access. */
object CoverArt {
    const val MAX_SIDE = 1000
    const val QUALITY = 85

    /** Source file (local path), or null if unreadable/not an image. */
    fun fromFile(file: File): ByteArray? = if (file.isFile) fromBytes(runCatching { file.readBytes() }.getOrNull()) else null

    /** Local path ("/..." or file://) only; other schemes (http, content) return null: callers pass bytes from a stream. */
    fun fromPath(path: String?): ByteArray? = when {
        path.isNullOrBlank() -> null
        path.startsWith("/") -> fromFile(File(path))
        path.startsWith("file://") -> fromFile(File(java.net.URI(path)))
        else -> null
    }

    fun fromBytes(bytes: ByteArray?): ByteArray? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            val longest = maxOf(bmp.width, bmp.height)
            val scaled = if (longest > MAX_SIDE) {
                val f = MAX_SIDE.toFloat() / longest
                Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * f).toInt()), maxOf(1, (bmp.height * f).toInt()), true)
            } else bmp
            val out = ByteArrayOutputStream()
            // JPEG has no alpha; flatten onto white.
            val flat = if (scaled.hasAlpha()) Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888).also {
                android.graphics.Canvas(it).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(scaled, 0f, 0f, null) }
            } else scaled
            flat.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
            out.toByteArray()
        } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
    }
}
