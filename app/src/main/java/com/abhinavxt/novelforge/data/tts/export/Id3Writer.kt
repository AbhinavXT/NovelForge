package com.abhinavxt.novelforge.data.tts.export

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** ID3v2.4 tag builder for MP3 chapter files / books: TIT2 TPE1 TALB TCOM(narrator) TCON TDRC TRCK APIC, CTOC + CHAP. */
object Id3Writer {
    /** [startMs] is the chapter start; [endMs] its end. */
    data class Chap(val title: String, val startMs: Long, val endMs: Long)

    const val MAX_CHAPTERS = 255

    /** Complete tag (10-byte header + frames), to be placed before the MP3 frames. No padding. */
    fun build(tags: AudioTags, chapters: List<Chap> = emptyList()): ByteArray {
        val frames = ByteArrayOutputStream()
        fun text(id: String, v: String?) { if (!v.isNullOrBlank()) frames.write(frame(id, byteArrayOf(3) + v.toByteArray(Charsets.UTF_8))) }
        text("TIT2", tags.title); text("TPE1", tags.artist); text("TALB", tags.album); text("TCOM", tags.narrator)
        text("TCON", tags.genre); text("TDRC", tags.year?.toString()); text("TRCK", tags.trackNumber?.toString())
        tags.coverJpeg?.takeIf { it.isNotEmpty() }?.let {
            // encoding 0, mime, NUL, picture type 3 (front cover), empty description, NUL
            frames.write(frame("APIC", byteArrayOf(0) + "image/jpeg".toByteArray() + byteArrayOf(0, 3, 0) + it))
        }
        require(chapters.size <= MAX_CHAPTERS) { "ID3 CTOC holds at most $MAX_CHAPTERS chapters; split into volumes" }
        if (chapters.isNotEmpty()) {
            val ids = chapters.indices.map { "chp$it" }
            // CTOC: id, flags (top-level|ordered = 3), entry count, child ids
            val ctoc = ByteArrayOutputStream().apply {
                write("toc".toByteArray()); write(0); write(3); write(ids.size)
                ids.forEach { write(it.toByteArray()); write(0) }
            }.toByteArray()
            frames.write(frame("CTOC", ctoc))
            chapters.forEachIndexed { i, c ->
                val sub = frame("TIT2", byteArrayOf(3) + c.title.toByteArray(Charsets.UTF_8))
                val b = ByteBuffer.allocate(ids[i].length + 1 + 16 + sub.size)
                b.put(ids[i].toByteArray()).put(0).putInt(c.startMs.toInt()).putInt(c.endMs.toInt())
                    .putInt(-1).putInt(-1).put(sub) // unknown byte offsets = 0xFFFFFFFF
                frames.write(frame("CHAP", b.array()))
            }
        }
        val body = frames.toByteArray()
        return byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0) + syncsafe(body.size) + body
    }

    private fun frame(id: String, payload: ByteArray): ByteArray =
        id.toByteArray() + syncsafe(payload.size) + byteArrayOf(0, 0) + payload

    internal fun syncsafe(n: Int): ByteArray =
        byteArrayOf(((n shr 21) and 0x7F).toByte(), ((n shr 14) and 0x7F).toByte(), ((n shr 7) and 0x7F).toByte(), (n and 0x7F).toByte())
}
