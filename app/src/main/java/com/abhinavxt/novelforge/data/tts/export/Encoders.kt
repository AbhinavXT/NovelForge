package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.tts.M4BAudiobookBuilder
import kotlinx.coroutines.runBlocking
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

// Per-chapter encoders (design D8). Both stage into a LOCAL seekable file; the caller streams it to the target.
// TAGS: not written here. T5 (tagging) post-processes the finished staged file (M4A ilst / WAV LIST-INFO), so
// `open(..., tags, ...)` accepts the tags for the contract's sake and the sessions ignore them.
// POLISH: not applied here. The runner calls [PcmPolish] on the chapter PCM before feeding [AudioEncoder.Session.write].

/** WAV (16-bit mono PCM). 44-byte header with placeholder sizes, patched in [Session.finish]. */
class WavEncoder : AudioEncoder {
    override val format = ExportFormat.WAV_CHAPTERS

    override fun open(sampleRate: Int, bitrateKbps: Int, tags: AudioTags, file: File): AudioEncoder.Session =
        WavSession(sampleRate, file)

    companion object {
        /** RIFF size is a u32 holding dataBytes + 36; refuse anything that would not fit (no RF64, DECISIONS 2026-12-21). */
        const val MAX_DATA_BYTES = 0xFFFFFFFFL - 36

        fun header(sampleRate: Int, dataBytes: Long): ByteArray {
            val b = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt((dataBytes + 36).toInt()).put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(sampleRate)
                .putInt(sampleRate * 2).putShort(2).putShort(16)
            b.put("data".toByteArray()).putInt(dataBytes.toInt())
            return b.array()
        }
    }

    private class WavSession(private val sampleRate: Int, private val file: File) : AudioEncoder.Session {
        private val raf = RandomAccessFile(file.apply { parentFile?.mkdirs() }, "rw").also {
            it.setLength(0); it.write(header(sampleRate, 0))
        }
        private val out = BufferedOutputStream(java.io.FileOutputStream(raf.fd), 65536)
        private val bytes = ByteArray(8192)
        private var dataBytes = 0L
        private var finished = false

        override fun write(pcm: ShortArray, offset: Int, length: Int) {
            check(!finished) { "finished" }
            if (dataBytes + length.toLong() * 2 > MAX_DATA_BYTES) throw IOException("WAV chapter exceeds 4 GB")
            var i = offset
            val end = offset + length
            while (i < end) {
                val n = minOf(bytes.size / 2, end - i)
                for (j in 0 until n) { val v = pcm[i + j].toInt(); bytes[2 * j] = v.toByte(); bytes[2 * j + 1] = (v shr 8).toByte() }
                out.write(bytes, 0, n * 2)
                i += n
            }
            dataBytes += length.toLong() * 2
        }

        override fun finish(): Long {
            if (!finished) {
                finished = true
                out.flush()
                raf.seek(0); raf.write(header(sampleRate, dataBytes))
                raf.close()
            }
            return dataBytes / 2 * 1000 / sampleRate
        }

        override fun close() {
            runCatching { if (!finished) out.flush() }
            runCatching { raf.close() }
        }
    }
}

/**
 * AAC-LC in an .m4a container. PCM is spooled to a sibling `.pcm` file (disk, not memory, so an hour of audio is fine)
 * and [finish] encodes it through the existing [M4BAudiobookBuilder.encodePcmFileToM4a] (MediaCodec + MediaMuxer).
 * Device only: MediaCodec is not available in JVM tests. [finish] blocks the calling thread (run it off the main thread).
 */
class AacEncoder : AudioEncoder {
    override val format = ExportFormat.M4A_CHAPTERS

    override fun open(sampleRate: Int, bitrateKbps: Int, tags: AudioTags, file: File): AudioEncoder.Session =
        AacSession(sampleRate, bitrateKbps, file)

    private class AacSession(private val sampleRate: Int, private val kbps: Int, private val file: File) : AudioEncoder.Session {
        private val spool = File(file.path + ".pcm").apply { parentFile?.mkdirs() }
        private val out = BufferedOutputStream(spool.outputStream(), 65536)
        private val bytes = ByteArray(8192)
        private var samples = 0L
        private var finished = false

        override fun write(pcm: ShortArray, offset: Int, length: Int) {
            check(!finished) { "finished" }
            var i = offset
            val end = offset + length
            while (i < end) {
                val n = minOf(bytes.size / 2, end - i)
                for (j in 0 until n) { val v = pcm[i + j].toInt(); bytes[2 * j] = v.toByte(); bytes[2 * j + 1] = (v shr 8).toByte() }
                out.write(bytes, 0, n * 2)
                i += n
            }
            samples += length
        }

        override fun finish(): Long {
            if (finished) return samples * 1000 / sampleRate
            finished = true
            try {
                out.close()
                file.delete()
                runBlocking { M4BAudiobookBuilder.encodePcmFileToM4a(spool, sampleRate, kbps * 1000, file) }
            } finally {
                spool.delete()
            }
            return samples * 1000 / sampleRate
        }

        override fun close() {
            runCatching { out.close() }
            spool.delete()
        }
    }
}

/** Production [EncoderFactory]: M4A and WAV now, MP3 with T14. */
class DefaultEncoderFactory : EncoderFactory {
    override fun forFormat(f: ExportFormat): AudioEncoder = when (f) {
        ExportFormat.M4A_CHAPTERS -> AacEncoder()
        ExportFormat.WAV_CHAPTERS -> WavEncoder()
        ExportFormat.MP3_CHAPTERS -> throw UnsupportedOperationException("MP3 export is not available yet")
        ExportFormat.M4B_BOOK -> throw IllegalArgumentException("M4B books are assembled by the book assembler, not a chapter encoder")
    }
}
