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

    /** Appends the INFO chunk to a finished WAV [file] and patches the RIFF size. No-op without tags. */
    fun append(file: File, tags: AudioTags) {
        val chunk = buildChunk(tags)
        if (chunk.isEmpty()) return
        RandomAccessFile(file, "rw").use { raf ->
            require(raf.length() >= 12) { "Not a WAV file" }
            raf.seek(raf.length())
            if (raf.length() % 2L == 1L) raf.write(0)
            raf.write(chunk)
            raf.seek(4)
            raf.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt((raf.length() - 8).toInt()).array())
        }
    }
}
