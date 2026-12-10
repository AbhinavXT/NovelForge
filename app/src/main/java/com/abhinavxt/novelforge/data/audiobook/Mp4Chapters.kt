package com.abhinavxt.novelforge.data.audiobook

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel

data class ChapterMark(val startMs: Long, val title: String)

/** Pure reader for MP4/M4B chapter metadata. */
object Mp4Chapters {
    private const val MAX_CHPL_BYTES = 8L * 1024 * 1024

    /** Reads Nero chpl from moov/udta; empty list if absent. Never throws on malformed input. */
    fun read(ch: SeekableByteChannel): List<ChapterMark> = try {
        val moov = find(ch, 0, ch.size(), "moov")
        val udta = moov?.let { find(ch, it.first, it.second, "udta") }
        val chpl = udta?.let { find(ch, it.first, it.second, "chpl") }
        if (chpl == null) emptyList() else parseChpl(ch, chpl.first, chpl.second)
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
        if (version == 1) b.get()    // reserved
        if (b.remaining() < 4) return emptyList()
        val count = b.int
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

    private fun readAt(ch: SeekableByteChannel, pos: Long, n: Int): ByteBuffer? {
        if (pos < 0 || n < 0 || pos + n > ch.size()) return null
        val buf = ByteBuffer.allocate(n).order(ByteOrder.BIG_ENDIAN)
        ch.position(pos)
        while (buf.hasRemaining()) if (ch.read(buf) < 0) return null
        buf.flip()
        return buf
    }
}
