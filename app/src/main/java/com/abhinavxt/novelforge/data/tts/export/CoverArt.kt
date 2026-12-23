package com.abhinavxt.novelforge.data.tts.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** Scales a cover to a JPEG (longest side <= [MAX_SIDE], quality [QUALITY]) for embedding. No network access. */
object CoverArt {
    const val MAX_SIDE = 1000
    const val QUALITY = 85

    /** Source file (local path), or null if unreadable/not an image. */
    fun fromFile(file: File): ByteArray? = if (file.isFile) fromBytes(runCatching { file.readBytes() }.getOrNull()) else null

    /** Local path ("/..." or file://) only; other schemes (http, content) return null: callers pass bytes from a stream. */
    fun fromPath(path: String?): ByteArray? = try {
        when {
            path.isNullOrBlank() -> null
            path.startsWith("/") -> fromFile(File(path))
            path.startsWith("file://") -> fromFile(File(java.net.URI(path)))
            else -> null
        }
    } catch (_: Exception) { null }

    fun fromBytes(bytes: ByteArray?): ByteArray? {
        if (bytes == null || bytes.isEmpty()) return null
        val made = ArrayList<Bitmap>()
        fun <T : Bitmap> T.track(): T = also { made += it }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
            var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.track() ?: return null
            // Orientation first, so the "longest side" is of the upright image.
            exifMatrix(bytes)?.let { m ->
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).track()
            }
            val longest = maxOf(bmp.width, bmp.height)
            if (longest > MAX_SIDE) {
                val f = MAX_SIDE.toFloat() / longest
                bmp = Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * f).toInt()), maxOf(1, (bmp.height * f).toInt()), true).track()
            }
            // JPEG has no alpha: composite on white.
            if (bmp.hasAlpha()) {
                val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888).track()
                Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(bmp, 0f, 0f, null) }
                bmp = flat
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
            out.toByteArray()
        } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null } finally {
            made.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun exifMatrix(bytes: ByteArray): Matrix? {
    return try {
        val o = ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val m = Matrix()
        when (o) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return null
        }
        m
    } catch (_: Exception) { null }
    }
}
