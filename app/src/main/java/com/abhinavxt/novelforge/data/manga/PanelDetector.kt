package com.abhinavxt.novelforge.data.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/** A panel as fractions (0..1) of the page it was found on. */
data class PanelRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

private const val GUTTER_TOLERANCE = 24
private const val GUTTER_FRACTION = 0.97
private const val MIN_PANEL_FRACTION = 0.08
private const val MAX_DEPTH = 4
private const val MAX_PANELS = 12

/**
 * Finds panels on a luma grid (w*h values 0..255, row-major) with a recursive XY-cut: the background is the
 * median of the border pixels, a row or column is gutter when at least 97 % of its pixels are within 24 of it,
 * and a region splits where content is separated by gutter. Returned in reading order: top to bottom, and
 * within a row right to left when [rtl]. Fewer than 2 or more than 12 panels gives an empty list, meaning
 * "treat the page as one panel".
 */
fun detectPanels(luma: IntArray, w: Int, h: Int, rtl: Boolean): List<PanelRect> {
    if (w < 16 || h < 16 || luma.size < w * h) return emptyList()
    val bg = borderMedian(luma, w, h)
    val minW = max(2, (w * MIN_PANEL_FRACTION).toInt())
    val minH = max(2, (h * MIN_PANEL_FRACTION).toInt())
    val minGutterX = max(2, (w * 0.01).toInt())
    val minGutterY = max(2, (h * 0.01).toInt())
    val out = ArrayList<IntArray>()

    // Content runs along one axis of the box [x0,x1) x [y0,y1): gutter lines are skipped, runs below [minLen] dropped,
    // and a gutter shorter than [minGutter] does not separate two runs.
    fun runs(x0: Int, y0: Int, x1: Int, y1: Int, byRows: Boolean, minLen: Int, minGutter: Int): List<IntArray> {
        val from = if (byRows) y0 else x0
        val to = if (byRows) y1 else x1
        val lineLen = if (byRows) x1 - x0 else y1 - y0
        val n = to - from
        val gutter = BooleanArray(n)
        for (i in from until to) {
            var ok = 0
            if (byRows) for (x in x0 until x1) { if (abs(luma[i * w + x] - bg) <= GUTTER_TOLERANCE) ok++ }
            else for (y in y0 until y1) { if (abs(luma[y * w + i] - bg) <= GUTTER_TOLERANCE) ok++ }
            gutter[i - from] = ok >= lineLen * GUTTER_FRACTION
        }
        // Separators: gutter runs of at least minGutter lines, or any gutter run touching an edge.
        val sep = BooleanArray(n)
        var i = 0
        while (i < n) {
            if (!gutter[i]) { i++; continue }
            var j = i
            while (j < n && gutter[j]) j++
            if (j - i >= minGutter || i == 0 || j == n) for (k in i until j) sep[k] = true
            i = j
        }
        val found = ArrayList<IntArray>()
        i = 0
        while (i < n) {
            if (sep[i]) { i++; continue }
            var j = i
            while (j < n && !sep[j]) j++
            if (j - i >= minLen) found.add(intArrayOf(from + i, from + j))
            i = j
        }
        return found
    }

    fun cut(x0: Int, y0: Int, x1: Int, y1: Int, depth: Int) {
        if (depth >= MAX_DEPTH) { out.add(intArrayOf(x0, y0, x1, y1)); return }
        // Trim the box to its content first (outer margins are gutter too).
        val rowRuns = runs(x0, y0, x1, y1, true, minH, minGutterY)
        if (rowRuns.isEmpty()) return
        if (rowRuns.size > 1) {
            for (r in rowRuns) cut(x0, r[0], x1, r[1], depth + 1)
            return
        }
        val ty0 = rowRuns[0][0]
        val ty1 = rowRuns[0][1]
        val colRuns = runs(x0, ty0, x1, ty1, false, minW, minGutterX)
        if (colRuns.isEmpty()) return
        if (colRuns.size > 1) {
            for (c in (if (rtl) colRuns.reversed() else colRuns)) cut(c[0], ty0, c[1], ty1, depth + 1)
            return
        }
        out.add(intArrayOf(colRuns[0][0], ty0, colRuns[0][1], ty1))
    }

    cut(0, 0, w, h, 0)
    if (out.size < 2 || out.size > MAX_PANELS) return emptyList()
    return out.map { PanelRect(it[0].toFloat() / w, it[1].toFloat() / h, it[2].toFloat() / w, it[3].toFloat() / h) }
}

private fun borderMedian(luma: IntArray, w: Int, h: Int): Int {
    val hist = IntArray(256)
    var n = 0
    fun add(v: Int) { hist[v.coerceIn(0, 255)]++; n++ }
    for (x in 0 until w) { add(luma[x]); add(luma[(h - 1) * w + x]) }
    for (y in 1 until h - 1) { add(luma[y * w]); add(luma[y * w + w - 1]) }
    var seen = 0
    for (v in 0..255) { seen += hist[v]; if (seen * 2 >= n) return v }
    return 255
}

/**
 * Panels of a page restricted to the visible [region] (crop or a half of a split page), as fractions of the
 * region. [pageW] x [pageH] is the page's full size. Panels that fall outside or keep under 30 % of their
 * area are dropped; the others are clipped. Fewer than 2 left gives an empty list.
 */
fun panelsInRegion(panels: List<PanelRect>, pageW: Int, pageH: Int, region: PageRegion): List<PanelRect> {
    if (region.width <= 0 || region.height <= 0) return emptyList()
    val res = panels.mapNotNull { p ->
        val l = max(p.left * pageW, region.left.toFloat())
        val t = max(p.top * pageH, region.top.toFloat())
        val r = minOf(p.right * pageW, region.right.toFloat())
        val b = minOf(p.bottom * pageH, region.bottom.toFloat())
        if (r <= l || b <= t) return@mapNotNull null
        if ((r - l) * (b - t) < 0.3f * p.width * pageW * p.height * pageH) return@mapNotNull null
        PanelRect(
            (l - region.left) / region.width, (t - region.top) / region.height,
            (r - region.left) / region.width, (b - region.top) / region.height
        )
    }
    return if (res.size >= 2) res else emptyList()
}

/**
 * Next panel index after a tap, or null when the tap should fall through to a page turn: [current] is -1 before
 * the first panel is shown. Forward past the last panel and back before the first both return null.
 */
fun nextPanelIndex(current: Int, count: Int, forward: Boolean): Int? {
    val n = if (forward) current + 1 else current - 1
    return if (n in 0 until count) n else null
}

/** Memory-only cache of panel detection per page file (LRU 64); "no panels" is cached as an empty list. */
object PanelCache {
    private val cache = LruCache<String, List<PanelRect>>(64)

    /** Blocking: call from an IO dispatcher. */
    fun panelsFor(file: File, width: Int, height: Int, rtl: Boolean): List<PanelRect> {
        if (!file.isFile || width <= 0 || height <= 0) return emptyList()
        val k = "${file.path}|${file.length()}|${file.lastModified()}|$rtl"
        cache.get(k)?.let { return it }
        // A transient failure (e.g. out of memory) is not cached as "no panels".
        val res = try {
            detect(file, width, height, rtl) ?: return emptyList()
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (_: Throwable) {
            return emptyList()
        }
        cache.put(k, res)
        return res
    }

    /** Null when the bitmap could not be decoded (not cached). */
    private fun detect(file: File, width: Int, height: Int, rtl: Boolean): List<PanelRect>? {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = cropSampleSize(width, height)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = try { BitmapFactory.decodeFile(file.path, opts) } catch (_: OutOfMemoryError) { null } ?: return null
        try {
            val w = bmp.width
            val h = bmp.height
            val luma = IntArray(w * h)
            val row = IntArray(w)
            for (y in 0 until h) {
                bmp.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    val c = row[x]
                    luma[y * w + x] = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
                }
            }
            return detectPanels(luma, w, h, rtl)
        } finally {
            bmp.recycle()
        }
    }
}
