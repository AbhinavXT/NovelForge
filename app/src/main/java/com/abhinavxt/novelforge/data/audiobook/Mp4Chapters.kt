package com.abhinavxt.novelforge.data.audiobook

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel

data class ChapterMark(val startMs: Long, val title: String)

/** Pure reader for MP4/M4B chapter metadata. */
object Mp4Chapters {
    private const val MAX_CHPL_BYTES = 8L * 1024 * 1024

    private const val MAX_SAMPLES = 10_000
    private const val MAX_TABLE_BYTES = 1L shl 20

    /** Reads Nero chpl (preferred), else the QuickTime chapter track; empty if neither. Never throws. */
    fun read(ch: SeekableByteChannel): List<ChapterMark> = try {
        val moov = find(ch, 0, ch.size(), "moov")
        val udta = moov?.let { find(ch, it.first, it.second, "udta") }
        val chpl = udta?.let { find(ch, it.first, it.second, "chpl") }
        val fromChpl = if (chpl == null) emptyList() else parseChpl(ch, chpl.first, chpl.second)
        if (fromChpl.isNotEmpty() || moov == null) fromChpl else readChapterTrack(ch, moov)
    } catch (e: Exception) {
        emptyList()
    }

    /** Returns the payload range (start, end) of the first box of [type] inside [start, end). */
    private fun find(ch: SeekableByteChannel, start: Long, end: Long, type: String): Pair<Long, Long>? {
        var pos = start
        while (end - pos >= 8) {
            val h = readAt(ch, pos, 8) ?: return null
            var size = h.int.toLong() and 0xFFFFFFFFL
            val name = String(ByteArray(4).also { h.get(it) }, Charsets.ISO_8859_1)
            var header = 8L
            if (size == 1L) {
                val ext = readAt(ch, pos + 8, 8) ?: return null
                size = ext.long
                header = 16
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < header || size > end - pos) return null
            if (name == type) return (pos + header) to (pos + size)
            pos += size
        }
        return null
    }

    private fun parseChpl(ch: SeekableByteChannel, start: Long, end: Long): List<ChapterMark> {
        val len = end - start
        if (len < 8 || len > MAX_CHPL_BYTES) return emptyList()
        val b = readAt(ch, start, len.toInt()) ?: return emptyList()
        val version = b.get().toInt() and 0xFF
        if (version > 1) return emptyList()
        b.position(b.position() + 3) // flags
        if (version == 1) b.position(b.position() + 4) // reserved
        if (b.remaining() < 1) return emptyList()
        val count = b.get().toInt() and 0xFF // one byte, as ffmpeg reads it
        val out = ArrayList<ChapterMark>()
        var i = 0
        while (i < count && b.remaining() >= 9) {
            val t100ns = b.long
            val tl = b.get().toInt() and 0xFF
            if (b.remaining() < tl) break
            val bytes = ByteArray(tl).also { b.get(it) }
            out += ChapterMark(t100ns / 10_000, String(bytes, Charsets.UTF_8))
            i++
        }
        return out
    }

    private fun children(ch: SeekableByteChannel, start: Long, end: Long, type: String): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        var pos = start
        while (end - pos >= 8 && out.size < MAX_SAMPLES) {
            val r = find(ch, pos, end, type) ?: break
            out += r
            pos = r.second
        }
        return out
    }

    private fun path(ch: SeekableByteChannel, from: Pair<Long, Long>, vararg names: String): Pair<Long, Long>? {
        var cur = from
        for (n in names) cur = find(ch, cur.first, cur.second, n) ?: return null
        return cur
    }

    /** Whole payload of a small box (starting at its version/flags word), or null. */
    private fun table(ch: SeekableByteChannel, r: Pair<Long, Long>?): ByteBuffer? {
        if (r == null || r.second - r.first !in 4..MAX_TABLE_BYTES) return null
        return readAt(ch, r.first, (r.second - r.first).toInt())
    }

    private fun readChapterTrack(ch: SeekableByteChannel, moov: Pair<Long, Long>): List<ChapterMark> {
        val traks = children(ch, moov.first, moov.second, "trak")
        fun trackId(t: Pair<Long, Long>): Int? {
            val b = table(ch, path(ch, t, "tkhd")) ?: return null
            val off = if (b.get(0).toInt() == 1) 20 else 12
            return if (b.limit() >= off + 4) b.getInt(off) else null
        }
        val chapId = traks.firstNotNullOfOrNull { t ->
            val b = table(ch, path(ch, t, "tref", "chap"))
            if (b != null && b.limit() >= 4) b.getInt(0) else null
        } ?: return emptyList()
        val trak = traks.firstOrNull { trackId(it) == chapId } ?: return emptyList()

        val mdhd = table(ch, path(ch, trak, "mdia", "mdhd")) ?: return emptyList()
        val tsOff = if (mdhd.get(0).toInt() == 1) 20 else 12
        if (mdhd.limit() < tsOff + 4) return emptyList()
        val timescale = mdhd.getInt(tsOff).toLong() and 0xFFFFFFFFL
        if (timescale == 0L) return emptyList()

        val stbl = path(ch, trak, "mdia", "minf", "stbl") ?: return emptyList()
        val stts = table(ch, find(ch, stbl.first, stbl.second, "stts")) ?: return emptyList()
        val stsc = table(ch, find(ch, stbl.first, stbl.second, "stsc")) ?: return emptyList()
        val stsz = table(ch, find(ch, stbl.first, stbl.second, "stsz")) ?: return emptyList()
        val co64 = find(ch, stbl.first, stbl.second, "co64")
        val stco = table(ch, co64 ?: find(ch, stbl.first, stbl.second, "stco")) ?: return emptyList()
        val wide = co64 != null
        if (stsz.limit() < 12 || stco.limit() < 8 || stsc.limit() < 8 || stts.limit() < 8) return emptyList()

        val fixed = stsz.getInt(4)
        val n = stsz.getInt(8)
        if (n <= 0 || n > MAX_SAMPLES) return emptyList()
        if (fixed == 0 && stsz.limit() < 12 + 4L * n) return emptyList()
        fun size(i: Int): Long = (if (fixed != 0) fixed else stsz.getInt(12 + 4 * i)).toLong() and 0xFFFFFFFFL

        val chunkCount = stco.getInt(4)
        val coSize = if (wide) 8 else 4
        if (chunkCount < 0 || chunkCount > MAX_SAMPLES || stco.limit() < 8L + coSize * chunkCount) return emptyList()
        val runs = stsc.getInt(4)
        if (runs <= 0 || runs > MAX_SAMPLES || stsc.limit() < 8L + 12L * runs) return emptyList()
        val entries = stts.getInt(4)
        if (entries < 0 || entries > MAX_SAMPLES || stts.limit() < 8L + 8L * entries) return emptyList()

        // Sample file offsets: walk chunks, applying the stsc run that covers each.
        val offsets = LongArray(n)
        var s = 0
        var run = 0
        for (c in 1..chunkCount) {
            while (run + 1 < runs && stsc.getInt(8 + 12 * (run + 1)) <= c) run++
            val perChunk = stsc.getInt(8 + 12 * run + 4)
            if (perChunk < 0) return emptyList()
            var o = if (wide) stco.getLong(8 + 8 * (c - 1)) else stco.getInt(8 + 4 * (c - 1)).toLong() and 0xFFFFFFFFL
            var k = 0
            while (k < perChunk && s < n) {
                offsets[s] = o
                o += size(s)
                s++; k++
            }
            if (s >= n) break
        }
        if (s < n) return emptyList()

        val out = ArrayList<ChapterMark>()
        var time = 0L
        var e = 0
        var left = if (entries > 0) stts.getInt(8).toLong() and 0xFFFFFFFFL else 0L
        for (i in 0 until n) {
            while (left == 0L && e + 1 < entries) { e++; left = stts.getInt(8 + 8 * e).toLong() and 0xFFFFFFFFL }
            val sz = size(i)
            if (sz > Int.MAX_VALUE) return emptyList() // malformed: no sample is that big
            if (sz >= 2) {
                val len = minOf(readAt(ch, offsets[i], 2)?.short?.toInt()?.and(0xFFFF) ?: return emptyList(), (sz - 2).toInt())
                val t = readAt(ch, offsets[i] + 2, len) ?: return emptyList()
                out += ChapterMark(time * 1000 / timescale, String(ByteArray(len).also { t.get(it) }, Charsets.UTF_8))
            }
            if (e < entries) {
                time += stts.getInt(8 + 8 * e + 4).toLong() and 0xFFFFFFFFL
                if (left > 0) left--
            }
        }
        return out
    }

    private fun readAt(ch: SeekableByteChannel, pos: Long, n: Int): ByteBuffer? {
        if (pos < 0 || n < 0 || pos + n > ch.size()) return null
        val buf = ByteBuffer.allocate(n).order(ByteOrder.BIG_ENDIAN)
        ch.position(pos)
        while (buf.hasRemaining()) if (ch.read(buf) < 0) return null
        buf.flip()
        return buf
    }
}
