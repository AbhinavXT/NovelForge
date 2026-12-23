package com.abhinavxt.novelforge.data.tts.export

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * RIFF `LIST`/`INFO` tags for WAV: INAM title, IPRD album, IART artist, IGNR genre, ICRD year, ITRK track,
 * ICMT narrator ("Narrator: x"). Chunks are ASCII/UTF-8, NUL-terminated and padded to even length.
 */
object WavInfoTags {
    /** The LIST/INFO chunk (including its 8-byte header), or empty if there is nothing to write. */
    fun buildChunk(tags: AudioTags): ByteArray {
        val body = ByteArrayOutputStream()
        fun add(id: String, v: String?) {
            if (v.isNullOrBlank()) return
            val data = v.toByteArray(Charsets.UTF_8) + 0
            body.write(id.toByteArray(Charsets.US_ASCII))
            body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array())
            body.write(data)
            if (data.size % 2 == 1) body.write(0)
        }
        add("INAM", tags.title); add("IPRD", tags.album); add("IART", tags.artist); add("IGNR", tags.genre)
        add("ICRD", tags.year?.toString()); add("ITRK", tags.trackNumber?.toString())
        add("ICMT", tags.narrator.takeIf { it.isNotBlank() }?.let { "Narrator: $it" })
        if (body.size() == 0) return ByteArray(0)
        val size = 4 + body.size()
        return ByteBuffer.allocate(8 + size).order(ByteOrder.LITTLE_ENDIAN)
            .put("LIST".toByteArray()).putInt(size).put("INFO".toByteArray()).put(body.toByteArray()).array()
    }

    /** Appends the INFO chunk to a finished WAV [file] (replacing an existing LIST/INFO) and patches the RIFF size. */
    fun append(file: File, tags: AudioTags) {
        val chunk = buildChunk(tags)
        if (chunk.isEmpty()) return
        RandomAccessFile(file, "rw").use { raf ->
            require(raf.length() >= 12) { "Not a WAV file" }
            removeInfo(raf)
            raf.seek(raf.length())
            if (raf.length() % 2L == 1L) raf.write(0)
            raf.write(chunk)
            raf.seek(4)
            raf.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt((raf.length() - 8).toInt()).array())
        }
    }

    /** Removes every top-level LIST/INFO chunk by shifting the following bytes down. */
    private fun removeInfo(raf: RandomAccessFile) {
        var pos = 12L
        while (raf.length() - pos >= 8) {
            raf.seek(pos)
            val h = ByteArray(12).also { raf.readFully(it, 0, minOf(12L, raf.length() - pos).toInt()) }
            val id = String(h, 0, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(h, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            val total = 8 + size + (size and 1L)
            val end = minOf(pos + total, raf.length())
            if (id == "LIST" && String(h, 8, 4, Charsets.US_ASCII) == "INFO") {
                val buf = ByteArray(1 shl 16)
                var rd = end; var wr = pos
                while (rd < raf.length()) {
                    raf.seek(rd)
                    val n = raf.read(buf)
                    if (n <= 0) break
                    raf.seek(wr); raf.write(buf, 0, n)
                    rd += n; wr += n
                }
                raf.setLength(wr)
                continue
            }
            pos = end
        }
    }
}
