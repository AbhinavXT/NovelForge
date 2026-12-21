package com.abhinavxt.novelforge.data.tts

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure helpers for building large audiobooks: chapter order, WAV header parsing and writing,
 * splitting into parts/volumes and disk-space estimates. No Android or file dependencies so they
 * can be unit tested directly.
 */

/** Reading order of exported chapter files: by chapter number (decimals included), then natural name. */
object ChapterFileOrder : Comparator<String> {
    private val NUMBER = Regex("(\\d+)(?:\\.(\\d+))?")

    private class Key(val whole: String, val frac: String)

    private val EXTENSION = Regex("\\.(?:wav|m4a|m4b|mp3|mp4|aac|ogg|opus|flac)$", RegexOption.IGNORE_CASE)

    private fun keyOf(name: String): Key? {
        val m = NUMBER.find(name) ?: return null
        return Key(m.groupValues[1].trimStart('0'), m.groupValues[2].trimEnd('0'))
    }

    /** Compares two file names (extension optional). Names without a number sort first. */
    override fun compare(a0: String, b0: String): Int {
        val a = a0.replace(EXTENSION, "")
        val b = b0.replace(EXTENSION, "")
        val ka = keyOf(a)
        val kb = keyOf(b)
        if (ka == null || kb == null) {
            if (ka != null) return 1
            if (kb != null) return -1
        } else {
            if (ka.whole.length != kb.whole.length) return ka.whole.length.compareTo(kb.whole.length)
            var c = ka.whole.compareTo(kb.whole)
            if (c != 0) return c
            c = ka.frac.compareTo(kb.frac)
            if (c != 0) return c
        }
        return com.abhinavxt.novelforge.data.manga.NaturalOrder.compare(a0, b0)
    }
}

/** Recognises the files this app writes as finished audiobooks, so they are never read back as chapters. */
object MergedAudiobook {
    private val PATTERN = Regex("_audiobook(?: - Part \\d+)?\\.(?:wav|m4b|m4a)$", RegexOption.IGNORE_CASE)
    fun isOutputName(fileName: String): Boolean = PATTERN.containsMatchIn(fileName)
}

/** Format of a PCM WAV chapter and where its sample data sits. */
data class WavInfo(
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val dataOffset: Long,
    val dataSize: Long
) {
    val blockAlign: Int get() = channels * bitsPerSample / 8
    fun sameFormatAs(o: WavInfo) =
        sampleRate == o.sampleRate && channels == o.channels && bitsPerSample == o.bitsPerSample
}

object WavFormat {
    const val HEADER_SIZE = 44
    /** Largest data payload per output file; RIFF sizes are unsigned 32-bit, keep headroom below 4 GiB. */
    const val MAX_PART_DATA_BYTES = 3_800_000_000L
    private const val U32_MAX = 0xFFFFFFFFL

    /** Random-access view over a file's bytes. */
    interface Source {
        val length: Long
        /** Up to [n] bytes at [pos]; shorter at end of file. */
        fun read(pos: Long, n: Int): ByteArray
    }

    class BytesSource(private val bytes: ByteArray) : Source {
        override val length: Long get() = bytes.size.toLong()
        override fun read(pos: Long, n: Int): ByteArray {
            if (pos >= bytes.size) return ByteArray(0)
            return bytes.copyOfRange(pos.toInt(), minOf(bytes.size.toLong(), pos + n).toInt())
        }
    }

    /** Walks the RIFF chunks to find "fmt " and "data"; null when this is not a 16-bit-style PCM WAV. */
    fun parse(src: Source): WavInfo? {
        val head = src.read(0, 12)
        if (head.size < 12 || String(head, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(head, 8, 4, Charsets.US_ASCII) != "WAVE"
        ) return null
        var pos = 12L
        var rate = 0
        var channels = 0
        var bits = 0
        var haveFmt = false
        while (pos + 8 <= src.length) {
            val h = ByteBuffer.wrap(src.read(pos, 8)).order(ByteOrder.LITTLE_ENDIAN)
            if (h.remaining() < 8) return null
            val id = String(ByteArray(4).also { h.get(it) }, Charsets.US_ASCII)
            val size = h.int.toLong() and U32_MAX
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    val f = ByteBuffer.wrap(src.read(body, 16)).order(ByteOrder.LITTLE_ENDIAN)
                    if (f.remaining() < 16) return null
                    val tag = f.short.toInt() and 0xFFFF
                    channels = f.short.toInt() and 0xFFFF
                    rate = f.int
                    f.int; f.short
                    bits = f.short.toInt() and 0xFFFF
                    if (tag == 0xFFFE) {
                        // WAVE_FORMAT_EXTENSIBLE: the real format is the first 2 bytes of the sub-format GUID
                        if (size < 40) return null
                        val ext = src.read(body + 24, 2)
                        if (ext.size < 2 || ext[0].toInt() != 1 || ext[1].toInt() != 0) return null
                    }
                    if ((tag != 1 && tag != 0xFFFE) || channels <= 0 || rate <= 0 || bits <= 0 || bits % 8 != 0) return null
                    haveFmt = true
                }
                "data" -> {
                    if (!haveFmt) return null
                    val avail = src.length - body
                    val n = when {
                        size == U32_MAX -> avail                  // streaming writer: runs to EOF
                        size == 0L -> if (avail > 0 && !looksLikeChunk(src, body)) avail else return null
                        size > avail -> avail                     // truncated file
                        else -> size
                    }
                    return WavInfo(rate, channels, bits, body, n)
                }
            }
            pos = body + size + (size and 1L)
        }
        return null
    }

    /** True when a RIFF chunk header (4 printable ASCII id + a size that fits the file) sits at [pos]. */
    private fun looksLikeChunk(src: Source, pos: Long): Boolean {
        val h = src.read(pos, 8)
        if (h.size < 8) return false
        if (h.take(4).any { it < 0x20 || it > 0x7E }) return false
        val size = ByteBuffer.wrap(h, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and U32_MAX
        return pos + 8 + size <= src.length
    }

    /** 44-byte canonical header for [dataSize] bytes of PCM; sizes are written as unsigned 32-bit. */
    fun header(dataSize: Long, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        require(dataSize in 0..(U32_MAX - 36)) { "WAV data too large: $dataSize" }
        val blockAlign = channels * bitsPerSample / 8
        val b = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII))
        b.putInt((36 + dataSize).toInt())
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)
        b.putShort(1)
        b.putShort(channels.toShort())
        b.putInt(sampleRate)
        b.putInt(sampleRate * blockAlign)
        b.putShort(blockAlign.toShort())
        b.putShort(bitsPerSample.toShort())
        b.put("data".toByteArray(Charsets.US_ASCII))
        b.putInt(dataSize.toInt())
        return b.array()
    }

    /** Silence between chapters: half a second, whole sample frames. */
    fun gapBytes(info: WavInfo): Int = (info.sampleRate / 2) * info.blockAlign

    /**
     * Groups consecutive chapters (by data size) so each part's data, including gaps between its own
     * chapters, stays within [maxData]. A chapter bigger than [maxData] gets a part to itself.
     */
    fun splitParts(sizes: List<Long>, gapBytes: Long, maxData: Long = MAX_PART_DATA_BYTES): List<IntRange> {
        if (sizes.isEmpty()) return emptyList()
        val parts = ArrayList<IntRange>()
        var start = 0
        var used = 0L
        for (i in sizes.indices) {
            val add = if (i == start) sizes[i] else gapBytes + sizes[i]
            if (i > start && used + add > maxData) {
                parts.add(start until i)
                start = i
                used = sizes[i]
            } else {
                used += add
            }
        }
        parts.add(start until sizes.size)
        return parts
    }

    fun partDataSize(sizes: List<Long>, range: IntRange, gapBytes: Long): Long =
        range.sumOf { sizes[it] } + gapBytes * (range.count() - 1)
}

/** M4B volume splitting and the Nero chapter atom. */
object M4bPlan {
    /** The Nero chpl chapter count is a single byte. */
    const val MAX_CHAPTERS_PER_VOLUME = 255

    fun splitVolumes(chapterCount: Int, max: Int = MAX_CHAPTERS_PER_VOLUME): List<IntRange> {
        if (chapterCount <= 0) return emptyList()
        return (0 until chapterCount step max).map { it until minOf(chapterCount, it + max) }
    }

    /** AAC at 128 kbps is 16,000 bytes a second. */
    const val AAC_BYTES_PER_SECOND = 16_000L

    /** Rough AAC size for [pcmBytes] of 16-bit PCM at [sampleRate] mono, with 5 % container overhead. */
    fun estimateAacBytes(pcmBytes: Long, sampleRate: Int): Long {
        if (sampleRate <= 0) return 0
        val seconds = pcmBytes / (sampleRate * 2L)
        return seconds * AAC_BYTES_PER_SECOND * 105 / 100
    }
}

/** Free-space preflight. */
object SpaceCheck {
    /** Slack for headers, rounding and other writers. */
    const val MARGIN_BYTES = 32L * 1024 * 1024

    fun needed(bytes: Long): Long = bytes + MARGIN_BYTES

    /** User-facing message when [needed] does not fit in [free], else null. */
    fun shortfallMessage(needed: Long, free: Long, where: String): String? {
        if (free >= needed) return null
        return "Not enough free space on $where: this needs about ${format(needed)} but only ${format(free)} is free. " +
            "Free up ${format(needed - free)} and try again."
    }

    fun format(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1L shl 20 -> String.format(java.util.Locale.US, "%.0f MB", bytes / (1024.0 * 1024))
        else -> "${bytes / 1024} KB"
    }
}
