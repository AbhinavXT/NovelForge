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

    /** Writes [chapters] (may be empty: then no chpl) and [tags] into [file]. Atomic when moov is not last. */
    fun write(file: File, tags: AudioTags, chapters: List<ChapterMark>, asAudiobook: Boolean = true) {
        val chplAtom = if (chapters.isEmpty()) null else M4BAudiobookBuilder.buildChplAtom(
            chapters.map { M4BAudiobookBuilder.ChapterMark(it.title, it.startMs * 1000L) },
        )
        val meta = buildMeta(tags, asAudiobook)
        RandomAccessFile(file, "r").use { raf ->
            val boxes = topLevel(raf)
            val moov = boxes.firstOrNull { it.type == "moov" } ?: throw java.io.IOException("No moov atom")
            require(boxes.none { it.type == "moof" }) { "Fragmented MP4 is not supported" }
            val oldMoov = ByteArray(moov.size.toInt()).also { raf.seek(moov.start); raf.readFully(it) }
            val moovEnd = moov.start + moov.size
            val moovIsLast = moovEnd == raf.length()
            // Offsets move only when something follows moov and moov changes size.
            val newBody = rebuildMoovBody(oldMoov.copyOfRange(moov.headerSize, oldMoov.size), chplAtom, meta)
            val newMoov = box("moov", newBody)
            val delta = newMoov.size - oldMoov.size
            val shifted = if (!moovIsLast && delta != 0) shiftOffsets(newMoov, moovEnd, delta.toLong()) else newMoov
            if (moovIsLast) {
                raf.close()
                RandomAccessFile(file, "rw").use { w ->
                    w.setLength(moov.start)
                    w.seek(moov.start)
                    w.write(shifted)
                }
            } else {
                val tmp = File(file.parentFile, file.name + ".tagtmp")
                try {
                    tmp.outputStream().buffered().use { out ->
                        copyRange(raf, 0, moov.start, out)
                        out.write(shifted)
                        copyRange(raf, moovEnd, raf.length(), out)
                    }
                    raf.close()
                    if (!tmp.renameTo(file)) {
                        tmp.copyTo(file, overwrite = true)
                        tmp.delete()
                    }
                } finally {
                    tmp.delete()
                }
            }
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
        tags.trackNumber?.let {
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
                forEachChild(oldBody.copyOfRange(start + hdr, end)) { t2, _, s2, e2 ->
                    if (t2 != "chpl" && t2 != "meta") {
                        udtaKept.write(oldBody, start + hdr + s2, e2 - s2)
                    }
                }
            } else out.write(oldBody, start, end - start)
        }
        out.write(box("udta", udtaKept.toByteArray() + (chpl ?: ByteArray(0)) + meta))
        return out.toByteArray()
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

    /** Adds [delta] to every stco/co64 entry >= [oldMoovEnd], in a copy of [moov]. */
    private fun shiftOffsets(moov: ByteArray, oldMoovEnd: Long, delta: Long): ByteArray {
        val m = moov.copyOf()
        fun walk(start: Int, end: Int) {
            var p = start
            while (end - p >= 8) {
                val size = ByteBuffer.wrap(m, p, 4).int.toLong() and 0xFFFFFFFFL
                val type = String(m, p + 4, 4, Charsets.ISO_8859_1)
                if (size < 8 || p + size > end) return
                val e = p + size.toInt()
                when (type) {
                    "trak", "mdia", "minf", "stbl" -> walk(p + 8, e)
                    "stco" -> {
                        val n = ByteBuffer.wrap(m, p + 12, 4).int
                        for (i in 0 until n) {
                            val o = p + 16 + 4 * i
                            val v = ByteBuffer.wrap(m, o, 4).int.toLong() and 0xFFFFFFFFL
                            if (v >= oldMoovEnd) ByteBuffer.wrap(m, o, 4).putInt((v + delta).also {
                                check(it <= 0xFFFFFFFFL) { "stco overflow" }
                            }.toInt())
                        }
                    }
                    "co64" -> {
                        val n = ByteBuffer.wrap(m, p + 12, 4).int
                        for (i in 0 until n) {
                            val o = p + 16 + 8 * i
                            val v = ByteBuffer.wrap(m, o, 8).long
                            if (v >= oldMoovEnd) ByteBuffer.wrap(m, o, 8).putLong(v + delta)
                        }
                    }
                }
                p = e
            }
        }
        walk(8, m.size)
        return m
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
