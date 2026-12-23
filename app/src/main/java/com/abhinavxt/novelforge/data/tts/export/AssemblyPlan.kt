package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.audiobook.ChapterMark
import com.abhinavxt.novelforge.data.tts.M4bPlan
import com.abhinavxt.novelforge.data.tts.SpaceCheck
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Pure planning for [BookAssembler]: volume split, append, marker math, space preflight. No Android types. */
object AssemblyPlan {

    /** The last M4B volume of a book already on disk: its number and how many chapters its `chpl` lists. */
    data class Existing(val volume: Int, val chapters: Int)

    /**
     * One M4B volume to write. [first]..[last] index into the job's chapter list (reading order).
     * [append] = remux the existing volume's samples first, then these chapters.
     */
    data class Volume(val volume: Int, val first: Int, val last: Int, val append: Boolean) {
        val count: Int get() = last - first + 1
    }

    /**
     * Splits [count] new chapters into volumes of at most [max] chapters. With [existing] that still has room, the first
     * volume is that one (append) and takes as many chapters as fit; the rest go to new volumes numbered after it.
     * Without [existing], volumes are numbered from [startVolume].
     */
    fun planM4b(
        count: Int,
        existing: Existing? = null,
        startVolume: Int = 1,
        max: Int = M4bPlan.MAX_CHAPTERS_PER_VOLUME,
    ): List<Volume> {
        if (count <= 0) return emptyList()
        val out = ArrayList<Volume>()
        var next = 0
        var volume = existing?.let { it.volume + 1 } ?: startVolume
        if (existing != null && existing.chapters in 0 until max) {
            val take = minOf(count, max - existing.chapters)
            out += Volume(existing.volume, 0, take - 1, append = true)
            next = take
        }
        while (next < count) {
            val last = minOf(count, next + max) - 1
            out += Volume(volume++, next, last, append = false)
            next = last + 1
        }
        return out
    }

    /** Length one segment occupies in the book: its gap-free duration plus the chapter gap (see DECISIONS "M24 contracts"). */
    fun segmentLengthMs(durationMs: Long, gapMs: Long = ExportEstimator.CHAPTER_GAP_MS): Long = durationMs + gapMs

    /**
     * Chapter markers for [titles] whose segments are [lengthsMs] long, back to back, starting at [offsetMs].
     * [lengthsMs] already include the gap; a non-positive entry is replaced by [fallbackMs] for that chapter.
     */
    fun markers(
        titles: List<String>,
        lengthsMs: List<Long>,
        offsetMs: Long = 0,
        fallbackMs: List<Long> = emptyList(),
    ): List<ChapterMark> {
        require(titles.size == lengthsMs.size) { "titles and lengths differ" }
        var at = offsetMs
        return titles.mapIndexed { i, t ->
            val m = ChapterMark(at, t)
            at += lengthsMs[i].takeIf { it > 0 } ?: fallbackMs.getOrElse(i) { 0L }
            m
        }
    }

    /** Bytes one volume is expected to take: its segments (and the old file when appending) plus 2 % container overhead. */
    fun volumeBytes(segmentBytes: List<Long>, oldBytes: Long = 0): Long = (segmentBytes.sum() + oldBytes) * 102 / 100

    /**
     * Space preflight. Local staging holds the remuxed volume AND the tag-rewrite copy (2 x the biggest volume; the old
     * volume's copy of an append is already on disk when this runs). The destination needs every volume once.
     * [extraDestBytes] = further files for the destination only (kept chapter files).
     * Null free figures mean "unknown": that side is not blocked. Returns a user message or null.
     */
    fun preflight(volumeBytes: List<Long>, localFree: Long?, destFree: Long?, extraDestBytes: Long = 0): String? {
        if (volumeBytes.isEmpty()) return null
        if (localFree != null) {
            SpaceCheck.shortfallMessage(SpaceCheck.needed(volumeBytes.max() * 2), localFree, "this device's app storage")?.let { return it }
        }
        if (destFree != null) {
            SpaceCheck.shortfallMessage(SpaceCheck.needed(volumeBytes.sum() + extraDestBytes), destFree, "the folder you chose")?.let { return it }
        }
        return null
    }
}

/** Reads the Nero `chpl` chapter list of an existing M4B (append keeps those timestamps). */
object Mp4Chpl {
    /** Chapters of [file]; empty when it has no `chpl`. Throws IOException on a corrupt file. */
    fun read(file: File): List<ChapterMark> {
        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            val len = raf.length()
            while (len - pos >= 8) {
                raf.seek(pos)
                var size = raf.readInt().toLong() and 0xFFFFFFFFL
                val type = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.ISO_8859_1)
                var hdr = 8
                if (size == 1L) { size = raf.readLong(); hdr = 16 } else if (size == 0L) size = len - pos
                if (size < hdr || pos + size > len) throw java.io.IOException("Corrupt top-level box $type")
                if (type == "moov") {
                    if (size > 64L * 1024 * 1024) throw java.io.IOException("moov too large")
                    val body = ByteArray((size - hdr).toInt())
                    raf.seek(pos + hdr)
                    raf.readFully(body)
                    return parseMoovBody(body)
                }
                pos += size
            }
        }
        return emptyList()
    }

    /** [body] = the contents of `moov` (without its header). */
    fun parseMoovBody(body: ByteArray): List<ChapterMark> {
        val udta = child(body, 0, body.size, "udta") ?: return emptyList()
        val chpl = child(body, udta.first, udta.second, "chpl") ?: return emptyList()
        return parseChpl(body, chpl.first, chpl.second)
    }

    /** Range (start, end) of the first child [type] of the box list in [from, to), exclusive of its 8-byte header. */
    private fun child(b: ByteArray, from: Int, to: Int, type: String): Pair<Int, Int>? {
        var p = from
        while (to - p >= 8) {
            val size = ByteBuffer.wrap(b, p, 4).int.toLong() and 0xFFFFFFFFL
            val t = String(b, p + 4, 4, Charsets.ISO_8859_1)
            if (size < 8 || p + size > to) throw java.io.IOException("Corrupt box $t")
            if (t == type) return (p + 8) to (p + size.toInt())
            p += size.toInt()
        }
        return null
    }

    private fun parseChpl(b: ByteArray, from: Int, to: Int): List<ChapterMark> {
        // version(1) flags(3) reserved(4) count(1)
        var p = from + 8
        if (p >= to) return emptyList()
        val count = b[p++].toInt() and 0xFF
        val out = ArrayList<ChapterMark>(count)
        repeat(count) {
            if (to - p < 9) throw java.io.IOException("Corrupt chpl")
            val ts100ns = ByteBuffer.wrap(b, p, 8).long
            val n = b[p + 8].toInt() and 0xFF
            if (p + 9 + n > to) throw java.io.IOException("Corrupt chpl")
            out += ChapterMark(ts100ns / 10_000L, String(b, p + 9, n, Charsets.UTF_8))
            p += 9 + n
        }
        return out
    }
}
