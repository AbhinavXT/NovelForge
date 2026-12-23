package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.audiobook.ChapterMark
import com.abhinavxt.novelforge.data.tts.M4BAudiobookBuilder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Writes Nero `chpl` chapter markers and iTunes-style `ilst` metadata into an existing MP4/M4A/M4B in one pass.
 *
 * Tags written: ©nam title, ©alb album, ©ART artist, aART album artist (= artist), narrator, ©day year, ©gen genre,
 * trkn track, stik=2 (audiobook, only when [asAudiobook]), covr JPEG.
 *
 * Narrator convention: the narrator goes in **©wrt** (composer), which Apple Books, Audiobookshelf, BookPlayer and
 * most players read as "narrator", and also in the freeform atom `----:com.apple.iTunes:NARRATOR` (read by
 * mp4v2/Mp4tag-based tools). Both carry the same text.
 *
 * Layout: `moov/udta` is rebuilt as [existing children except chpl/meta] + chpl + meta(hdlr, ilst). Old chpl/meta are
 * replaced, so calling this twice is idempotent. If `moov` precedes `mdat` its growth shifts the media data, so every
 * `stco`/`co64` entry pointing past the old moov is adjusted. Fragmented files (`moof`) are not supported.
 */
object Mp4Tags {

    /**
     * Writes [chapters] (may be empty: then no chpl) and [tags] into [file].
     *
     * Runs on the app's staged LOCAL copy (never on a MediaStore/SAF stream; see DECISIONS "M24 contracts"). The new
     * file is always written to a sibling temp and renamed over [file], so a crash leaves the original intact.
     */
    fun write(file: File, tags: AudioTags, chapters: List<ChapterMark>, asAudiobook: Boolean = true) {
        val chplAtom = if (chapters.isEmpty()) null else M4BAudiobookBuilder.buildChplAtom(
            chapters.map { M4BAudiobookBuilder.ChapterMark(it.title, it.startMs * 1000L) },
        )
        val meta = buildMeta(tags, asAudiobook)
        val tmp = File(file.parentFile, file.name + ".tagtmp")
        try {
            RandomAccessFile(file, "r").use { raf ->
                val boxes = topLevel(raf)
                val moov = boxes.firstOrNull { it.type == "moov" } ?: throw java.io.IOException("No moov atom")
                require(boxes.none { it.type == "moof" }) { "Fragmented MP4 is not supported" }
                if (moov.size > Int.MAX_VALUE) throw java.io.IOException("moov too large")
                val oldMoov = ByteArray(moov.size.toInt()).also { raf.seek(moov.start); raf.readFully(it) }
                val moovEnd = moov.start + moov.size
                val newBody = rebuildMoovBody(oldMoov.copyOfRange(moov.headerSize, oldMoov.size), chplAtom, meta)
                val newMoov = box("moov", newBody)
                // Offsets move only when something follows moov and moov changes size.
                val shifted = if (moovEnd < raf.length() && newMoov.size != oldMoov.size) {
                    shiftChunkOffsets(newMoov, moovEnd, oldMoov.size)
                } else newMoov
                tmp.outputStream().buffered().use { out ->
                    copyRange(raf, 0, moov.start, out)
                    out.write(shifted)
                    copyRange(raf, moovEnd, raf.length(), out)
                }
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
            }
        } finally {
            tmp.delete()
        }
    }

    // ── building ────────────────────────────────────────────────────────────────

    internal fun buildMeta(tags: AudioTags, asAudiobook: Boolean): ByteArray {
        val items = ByteArrayOutputStream()
        fun text(key: ByteArray, v: String) { if (v.isNotBlank()) items.write(item(key, dataBox(1, v.toByteArray(Charsets.UTF_8)))) }
        fun key(s: String) = ByteArray(4) { i -> s[i].code.toByte() } // ISO-8859-1 so (c) = 0xA9
        text(key("\u00A9nam"), tags.title)
        text(key("\u00A9alb"), tags.album)
        text(key("\u00A9ART"), tags.artist)
        text(key("aART"), tags.artist)
        text(key("\u00A9wrt"), tags.narrator)
        if (tags.narrator.isNotBlank()) items.write(freeform("com.apple.iTunes", "NARRATOR", tags.narrator))
        tags.year?.let { text(key("\u00A9day"), it.toString()) }
        tags.genre?.let { text(key("\u00A9gen"), it) }
        tags.trackNumber?.takeIf { it in 0..65535 }?.let {
            val b = ByteBuffer.allocate(8).putShort(0).putShort(it.toShort()).putShort(0).putShort(0).array()
            items.write(item(key("trkn"), dataBox(0, b)))
        }
        if (asAudiobook) items.write(item(key("stik"), dataBox(21, byteArrayOf(2))))
        tags.coverJpeg?.takeIf { it.isNotEmpty() }?.let { items.write(item(key("covr"), dataBox(13, it))) }

        val hdlr = box("hdlr", ByteBuffer.allocate(25).apply {
            putInt(0); putInt(0); put("mdir".toByteArray()); put("appl".toByteArray()); putInt(0); putInt(0); put(0)
        }.array().let { it.copyOf(it.size) })
        val ilst = box("ilst", items.toByteArray())
        return box("meta", ByteArray(4) + hdlr + ilst)
    }

    private fun box(type: String, body: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray(Charsets.ISO_8859_1)).put(body).array()

    private fun item(key: ByteArray, data: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + data.size).putInt(8 + data.size).put(key).put(data).array()

    private fun dataBox(type: Int, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(16 + payload.size).putInt(16 + payload.size).put("data".toByteArray()).putInt(type).putInt(0)
            .put(payload).array()

    private fun freeform(mean: String, name: String, value: String): ByteArray {
        val m = box("mean", ByteArray(4) + mean.toByteArray())
        val n = box("name", ByteArray(4) + name.toByteArray())
        return item("----".toByteArray(), m + n + dataBox(1, value.toByteArray(Charsets.UTF_8)))
    }

    /** New moov body: old children, with udta rebuilt (old chpl/meta dropped, new ones appended). */
    private fun rebuildMoovBody(oldBody: ByteArray, chpl: ByteArray?, meta: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val udtaKept = ByteArrayOutputStream()
        forEachChild(oldBody) { type, hdr, start, end ->
            if (type == "udta") {
                val inner = oldBody.copyOfRange(start + hdr, end)
                forEachChild(inner) { t2, _, s2, e2 ->
                    if (t2 != "chpl" && t2 != "meta") udtaKept.write(explicitSize(inner, s2, e2))
                }
            } else out.write(explicitSize(oldBody, start, end))
        }
        out.write(box("udta", udtaKept.toByteArray() + (chpl ?: ByteArray(0)) + meta))
        return out.toByteArray()
    }

    /** Child bytes [start,end); a size-0 ("extends to end") header is rewritten with its real size so siblings can follow. */
    private fun explicitSize(b: ByteArray, start: Int, end: Int): ByteArray {
        val c = b.copyOfRange(start, end)
        if (ByteBuffer.wrap(c).int == 0) ByteBuffer.wrap(c).putInt(c.size)
        return c
    }

    /** Iterates 32-bit-size children of [body]: (type, headerSize, startOffset, endOffset). */
    private fun forEachChild(body: ByteArray, f: (String, Int, Int, Int) -> Unit) {
        var p = 0
        while (body.size - p >= 8) {
            val bb = ByteBuffer.wrap(body, p, 8)
            var size = bb.int.toLong() and 0xFFFFFFFFL
            val type = String(body, p + 4, 4, Charsets.ISO_8859_1)
            var hdr = 8
            if (size == 1L && body.size - p >= 16) { size = ByteBuffer.wrap(body, p + 8, 8).long; hdr = 16 }
            else if (size == 0L) size = (body.size - p).toLong()
            if (size < hdr || p + size > body.size) throw java.io.IOException("Corrupt box $type")
            f(type, hdr, p, p + size.toInt())
            p += size.toInt()
        }
    }

    /**
     * Re-emits [moov] (already the NEW moov) with every stco/co64 entry >= [oldMoovEnd] moved by the growth of moov
     * ([oldMoovSize] is the size it replaces). If a shifted stco entry no longer fits 32 bits, every stco becomes co64
     * (which makes moov bigger, so the shift is recomputed).
     */
    internal fun shiftChunkOffsets(moov: ByteArray, oldMoovEnd: Long, oldMoovSize: Int): ByteArray {
        val plain = relocate(moov, oldMoovEnd, (moov.size - oldMoovSize).toLong(), upgrade = false)
        if (plain != null) return plain
        val upgradedSize = relocate(moov, oldMoovEnd, 0, upgrade = true)!!.size
        return relocate(moov, oldMoovEnd, (upgradedSize - oldMoovSize).toLong(), upgrade = true)!!
    }

    /** Null when a 32-bit stco entry would overflow and [upgrade] is false. */
    private fun relocate(moov: ByteArray, oldMoovEnd: Long, delta: Long, upgrade: Boolean): ByteArray? {
        val containers = setOf("trak", "mdia", "minf", "stbl")
        fun rewrite(body: ByteArray): ByteArray? {
            val out = ByteArrayOutputStream()
            var ok = true
            forEachChild(body) { type, hdr, start, end ->
                if (!ok) return@forEachChild
                val payload = body.copyOfRange(start + hdr, end)
                when {
                    type in containers -> {
                        val inner = rewrite(payload)
                        if (inner == null) ok = false else out.write(box(type, inner))
                    }
                    type == "stco" -> {
                        val bb = ByteBuffer.wrap(payload)
                        val n = bb.getInt(4)
                        val vals = LongArray(n) { i ->
                            val v = bb.getInt(8 + 4 * i).toLong() and 0xFFFFFFFFL
                            if (v >= oldMoovEnd) v + delta else v
                        }
                        if (upgrade) {
                            val o = ByteBuffer.allocate(8 + 8 * n).putInt(0).putInt(n)
                            vals.forEach { o.putLong(it) }
                            out.write(box("co64", o.array()))
                        } else if (vals.any { it > 0xFFFFFFFFL }) ok = false
                        else {
                            val o = ByteBuffer.allocate(8 + 4 * n).putInt(0).putInt(n)
                            vals.forEach { o.putInt(it.toInt()) }
                            out.write(box("stco", o.array()))
                        }
                    }
                    type == "co64" -> {
                        val bb = ByteBuffer.wrap(payload)
                        val n = bb.getInt(4)
                        val o = ByteBuffer.allocate(8 + 8 * n).putInt(0).putInt(n)
                        for (i in 0 until n) {
                            val v = bb.getLong(8 + 8 * i)
                            o.putLong(if (v >= oldMoovEnd) v + delta else v)
                        }
                        out.write(box("co64", o.array()))
                    }
                    else -> out.write(explicitSize(body, start, end))
                }
            }
            return if (ok) out.toByteArray() else null
        }
        val inner = rewrite(moov.copyOfRange(8, moov.size)) ?: return null
        return box("moov", inner)
    }

    // ── file helpers ────────────────────────────────────────────────────────────

    private class Top(val type: String, val start: Long, val size: Long, val headerSize: Int)

    private fun topLevel(raf: RandomAccessFile): List<Top> {
        val out = ArrayList<Top>()
        var pos = 0L
        val len = raf.length()
        while (len - pos >= 8) {
            raf.seek(pos)
            var size = raf.readInt().toLong() and 0xFFFFFFFFL
            val b = ByteArray(4).also { raf.readFully(it) }
            val type = String(b, Charsets.ISO_8859_1)
            var hdr = 8
            if (size == 1L) { size = raf.readLong(); hdr = 16 } else if (size == 0L) size = len - pos
            if (size < hdr || pos + size > len) throw java.io.IOException("Corrupt top-level box $type")
            out += Top(type, pos, size, hdr)
            pos += size
        }
        return out
    }

    private fun copyRange(raf: RandomAccessFile, from: Long, to: Long, out: java.io.OutputStream) {
        val buf = ByteArray(1 shl 16)
        raf.seek(from)
        var left = to - from
        while (left > 0) {
            val n = raf.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw java.io.EOFException()
            out.write(buf, 0, n); left -= n
        }
    }
}
