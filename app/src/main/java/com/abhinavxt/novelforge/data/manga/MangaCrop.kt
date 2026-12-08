package com.abhinavxt.novelforge.data.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import kotlin.math.abs

/**
 * Detects uniform white or black page margins on a luma array (w*h values 0..255, row-major).
 * Returns [left, top, right, bottom] in sample pixels (right/bottom exclusive), or null for "no crop".
 * With [horizontalOnly] only the left and right margins are trimmed (webtoons).
 */
fun detectContentBounds(luma: IntArray, w: Int, h: Int, horizontalOnly: Boolean = false): IntArray? {
    if (w < 8 || h < 8 || luma.size < w * h) return null
    val tolerance = 12
    val minBorderFraction = 0.995

    fun lineIsBorder(index: Int, vertical: Boolean, bg: Int): Boolean {
        val len = if (vertical) h else w
        var ok = 0
        for (k in 0 until len) {
            val v = if (vertical) luma[k * w + index] else luma[index * w + k]
            if (abs(v - bg) <= tolerance) ok++
        }
        return ok >= len * minBorderFraction
    }

    fun edgeBackground(index: Int, vertical: Boolean): Int? {
        val len = if (vertical) h else w
        var sum = 0L
        for (k in 0 until len) sum += if (vertical) luma[k * w + index] else luma[index * w + k]
        val avg = (sum / len).toInt()
        return when {
            avg >= 235 -> 255
            avg <= 25 -> 0
            else -> null
        }
    }

    // Scans inward from one side while lines are border; returns how many lines were trimmed.
    fun trim(from: Int, step: Int, count: Int, vertical: Boolean): Int {
        val bg = edgeBackground(from, vertical) ?: return 0
        var n = 0
        var i = from
        while (n < count && lineIsBorder(i, vertical, bg)) {
            n++
            i += step
        }
        return n
    }

    val l = trim(0, 1, w, vertical = true)
    if (l >= w) return null
    val r = trim(w - 1, -1, w - l, vertical = true)
    var t = 0
    var b = 0
    if (!horizontalOnly) {
        t = trim(0, 1, h, vertical = false)
        if (t >= h) return null
        b = trim(h - 1, -1, h - t, vertical = false)
    }
    if (l == 0 && r == 0 && t == 0 && b == 0) return null

    var left = l
    var right = w - r
    var top = t
    var bottom = h - b
    if ((right - left) < w * 0.4 || (bottom - top) < h * 0.4) return null

    // Add back a 1% margin so content never touches the new edge.
    val mx = maxOf(1, (w * 0.01).toInt())
    val my = maxOf(1, (h * 0.01).toInt())
    if (l > 0) left = maxOf(0, left - mx)
    if (r > 0) right = minOf(w, right + mx)
    if (t > 0) top = maxOf(0, top - my)
    if (b > 0) bottom = minOf(h, bottom + my)
    if (left == 0 && top == 0 && right == w && bottom == h) return null
    return intArrayOf(left, top, right, bottom)
}

private const val SAMPLE_WIDTH = 360
private const val SAMPLE_MAX_PIXELS = 3_000_000L

/**
 * Power-of-two decode sample for crop detection: keeps at least [SAMPLE_WIDTH] columns when the page is wide
 * enough, but never more than [SAMPLE_MAX_PIXELS] pixels (a tall webtoon strip must not decode to tens of MB).
 */
fun cropSampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (width / (sample * 2) >= SAMPLE_WIDTH) sample *= 2
    while ((width.toLong() / sample) * (height.toLong() / sample) > SAMPLE_MAX_PIXELS) sample *= 2
    return sample
}

/** Memory-only cache of crop results per page file; "no crop" is cached too. */
object MangaCropCache {
    private class Entry(val bounds: IntArray?)

    private val cache = LruCache<String, Entry>(1500)

    internal fun key(file: File) = "${file.path}|${file.length()}|${file.lastModified()}"

    /**
     * Crop rectangle [left, top, right, bottom] in source pixels for [file] whose size is
     * [width] x [height], or null for no crop. Blocking: call from an IO dispatcher.
     */
    fun cropFor(file: File, width: Int, height: Int, horizontalOnly: Boolean = false): IntArray? {
        if (!file.isFile || width <= 0 || height <= 0) return null
        val k = key(file) + if (horizontalOnly) "|h" else ""
        cache.get(k)?.let { return it.bounds?.copyOf() }
        val bounds = detect(file, width, height, horizontalOnly)
        cache.put(k, Entry(bounds))
        return bounds?.copyOf()
    }

    private fun detect(file: File, width: Int, height: Int, horizontalOnly: Boolean): IntArray? {
        val sample = cropSampleSize(width, height)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeFile(file.path, opts) ?: return null
        try {
            val w = bmp.width
            val h = bmp.height
            // Luma row by row: no second full-size pixel copy.
            val luma = IntArray(w * h)
            val row = IntArray(w)
            for (y in 0 until h) {
                bmp.getPixels(row, 0, w, 0, y, w, 1)
                val base = y * w
                for (x in 0 until w) {
                    val c = row[x]
                    luma[base + x] = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
                }
            }
            val r = detectContentBounds(luma, w, h, horizontalOnly) ?: return null
            val sx = width.toDouble() / w
            val sy = height.toDouble() / h
            val out = intArrayOf(
                (r[0] * sx).toInt().coerceIn(0, width),
                (r[1] * sy).toInt().coerceIn(0, height),
                (r[2] * sx).toInt().coerceIn(0, width),
                (r[3] * sy).toInt().coerceIn(0, height)
            )
            return if (out[2] > out[0] && out[3] > out[1]) out else null
        } finally {
            bmp.recycle()
        }
    }

    fun clear() = cache.evictAll()
}
