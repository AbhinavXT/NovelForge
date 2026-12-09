package com.abhinavxt.novelforge.data.epub.mobi

import java.io.ByteArrayOutputStream

/** Trailing-entry stripping, PalmDOC LZ77 and HUFF/CDIC decompression of MOBI text records. */
object MobiCompression {
    const val NONE = 1
    const val PALMDOC = 2
    const val HUFF_CDIC = 0x4448

    const val MAX_TEXT_BYTES = 40 * 1024 * 1024
    private const val MAX_HUFF_DEPTH = 32
    private const val MAX_MEMO_BYTES = 16L * 1024 * 1024

    /** Everything needed to turn text records 1..[textRecordCount] into the raw text. */
    class TextParams(
        val compression: Int,
        val textLength: Long,
        val textRecordCount: Int,
        val recordSize: Int,
        val extraFlags: Int,
        val huffRecordIndex: Int,
        val huffRecordCount: Int,
    )

    /**
     * Reads, strips, decompresses and concatenates all text records. [base] is the record index of
     * the header record 0 (non-zero for the KF8 half of a combo file).
     */
    fun decompressText(pdb: PdbFile, p: TextParams, base: Int = 0): ByteArray {
        if (p.textLength > MAX_TEXT_BYTES) throw MobiParseException.tooLarge()
        val total = minOf(p.textLength + 4096, MAX_TEXT_BYTES.toLong()).toInt()
        if (p.textRecordCount < 0 || base + p.textRecordCount >= pdb.recordCount) throw MobiParseException.damaged()
        val perRecord = 2 * maxOf(p.recordSize, 4096)
        val huff = if (p.compression == HUFF_CDIC) {
            if (p.huffRecordCount < 2 || p.huffRecordIndex < 1) throw MobiParseException.damaged()
            val cdics = (1 until p.huffRecordCount).map { pdb.record(base + p.huffRecordIndex + it) }
            HuffCdic(pdb.record(base + p.huffRecordIndex), cdics)
        } else {
            null
        }
        if (p.compression != NONE && p.compression != PALMDOC && p.compression != HUFF_CDIC) {
            throw MobiParseException.damaged()
        }
        val out = ByteArrayOutputStream(minOf(total, 1 shl 20))
        for (i in 1..p.textRecordCount) {
            val raw = pdb.record(base + i)
            val end = strippedLength(raw, p.extraFlags)
            val chunk = when (p.compression) {
                NONE -> {
                    if (end > perRecord) throw MobiParseException.damaged()
                    raw.copyOf(end)
                }
                PALMDOC -> palmDocDecompress(raw, end, perRecord)
                else -> huff!!.decompress(raw, end, perRecord)
            }
            if (out.size() + chunk.size > total) throw MobiParseException.damaged()
            out.write(chunk)
        }
        return out.toByteArray()
    }

    /**
     * Length of the record text after dropping trailing entries. Entries are laid out in bit
     * order from the text: bit 1 (multibyte overlap) nearest the text, the highest bit at the
     * very end of the record, so they are peeled off from the highest bit down and bit 0 last.
     * Bits 1..15 carry a backward varint holding the whole entry size (size field included).
     */
    fun strippedLength(rec: ByteArray, flags: Int): Int {
        var end = rec.size
        for (bit in 15 downTo 1) {
            if (flags and (1 shl bit) == 0) continue
            var value = 0
            var shift = 0
            var n = 0
            while (true) {
                if (end - 1 - n < 0 || n >= 4) throw MobiParseException.damaged()
                val b = rec[end - 1 - n].toInt() and 0xFF
                value = value or ((b and 0x7F) shl shift)
                shift += 7
                n++
                if (b and 0x80 != 0) break
            }
            if (value < n || value > end) throw MobiParseException.damaged()
            end -= value
        }
        if (flags and 1 != 0) {
            if (end < 1) throw MobiParseException.damaged()
            val n = (rec[end - 1].toInt() and 3) + 1
            if (n > end) throw MobiParseException.damaged()
            end -= n
        }
        return end
    }

    /** PalmDOC LZ77 over data[0, length). Output beyond [maxOut] or malformed input throws. */
    fun palmDocDecompress(data: ByteArray, length: Int, maxOut: Int): ByteArray {
        val out = ByteArray(maxOut)
        var o = 0
        var i = 0
        while (i < length) {
            val b = data[i++].toInt() and 0xFF
            when {
                b == 0 || b in 0x09..0x7F -> {
                    if (o >= maxOut) throw MobiParseException.damaged()
                    out[o++] = b.toByte()
                }
                b in 0x01..0x08 -> {
                    if (i + b > length || o + b > maxOut) throw MobiParseException.damaged()
                    System.arraycopy(data, i, out, o, b)
                    i += b
                    o += b
                }
                b >= 0xC0 -> {
                    if (o + 2 > maxOut) throw MobiParseException.damaged()
                    out[o++] = ' '.code.toByte()
                    out[o++] = (b xor 0x80).toByte()
                }
                else -> {
                    if (i >= length) throw MobiParseException.damaged()
                    val n = data[i++].toInt() and 0xFF
                    val pair = (b shl 8) or n
                    val dist = (pair shr 3) and 0x7FF
                    val len = (n and 7) + 3
                    if (dist == 0 || dist > o || o + len > maxOut) throw MobiParseException.damaged()
                    for (k in 0 until len) {
                        out[o] = out[o - dist]
                        o++
                    }
                }
            }
        }
        return out.copyOf(o)
    }

    /**
     * HUFF/CDIC decoder. HUFF record: "HUFF", cache table offset u32 @8 (256 u32), base table
     * offset u32 @12 (64 u32: min/max code pairs for lengths 1..32). CDIC records: "CDIC",
     * entry count u32 @8, code bits u32 @12, then u16 entry offsets from @16; each entry is a
     * u16 header (0x8000 = literal bytes, else the low 15 bits give the length of a nested
     * HUFF-coded string) followed by data. Implemented from the MobileRead wiki format description.
     */
    class HuffCdic(huff: ByteArray, private val cdics: List<ByteArray>) {
        private val cache = LongArray(256)
        private val minCode = LongArray(33)
        private val maxCode = LongArray(33)
        private val codeBits: Int
        private val entryCount: Long
        private val memo = HashMap<Long, ByteArray>()
        private var memoBytes = 0L

        init {
            if (huff.size < 16 || String(huff, 0, 4, Charsets.ISO_8859_1) != "HUFF") {
                throw MobiParseException.damaged()
            }
            val cacheOff = PdbFile.u32(huff, 8).toInt()
            val baseOff = PdbFile.u32(huff, 12).toInt()
            for (i in 0 until 256) cache[i] = PdbFile.u32(huff, cacheOff + i * 4)
            // lengths 1..32 map to pairs 0..31; slot 0 is unused
            for (l in 1..32) {
                val mn = PdbFile.u32(huff, baseOff + (l - 1) * 8)
                val mx = PdbFile.u32(huff, baseOff + (l - 1) * 8 + 4)
                minCode[l] = mn shl (32 - l)
                maxCode[l] = (((mx + 1) shl (32 - l)) - 1)
            }
            if (cdics.isEmpty()) throw MobiParseException.damaged()
            var bits = -1
            for (c in cdics) {
                if (c.size < 16 || String(c, 0, 4, Charsets.ISO_8859_1) != "CDIC") throw MobiParseException.damaged()
                val b = PdbFile.u32(c, 12).toInt()
                if (bits != -1 && b != bits) throw MobiParseException.damaged()
                bits = b
            }
            if (bits !in 1..16) throw MobiParseException.damaged()
            codeBits = bits
            entryCount = cdics.sumOf { PdbFile.u32(it, 8) }
        }

        fun decompress(data: ByteArray, length: Int, maxOut: Int): ByteArray {
            val out = ByteArrayOutputStream()
            decodeInto(data, length, 0, out, maxOut)
            return out.toByteArray()
        }

        private fun decodeInto(data: ByteArray, length: Int, depth: Int, out: ByteArrayOutputStream, maxOut: Int) {
            if (depth > MAX_HUFF_DEPTH) throw MobiParseException.damaged()
            val totalBits = length.toLong() * 8
            var pos = 0L
            while (pos < totalBits) {
                val x = peek32(data, length, pos)
                val v = cache[(x ushr 24).toInt()]
                var len = (v and 0x1F).toInt()
                if (len == 0) throw MobiParseException.damaged()
                var max = (((v ushr 8) + 1) shl (32 - len)) - 1
                if (v and 0x80 == 0L) {
                    while (len < 32 && x < minCode[len]) len++
                    if (len > 32 || x < minCode[len]) throw MobiParseException.damaged()
                    max = maxCode[len]
                }
                val index = (max - x) ushr (32 - len)
                pos += len
                if (pos > totalBits) break // trailing padding decoded as a partial code
                if (index < 0 || index >= entryCount) throw MobiParseException.damaged()
                val bytes = entry(index, depth)
                if (out.size() + bytes.size > maxOut) throw MobiParseException.damaged()
                out.write(bytes)
            }
        }

        private fun entry(index: Long, depth: Int): ByteArray {
            memo[index]?.let { return it }
            val rec = cdics[(index shr codeBits).toInt().also {
                if (it >= cdics.size) throw MobiParseException.damaged()
            }]
            val slot = (index and ((1L shl codeBits) - 1)).toInt()
            val off = PdbFile.u16(rec, 16 + slot * 2) + 16
            val header = PdbFile.u16(rec, off)
            val len = header and 0x7FFF
            if (off + 2 + len > rec.size) throw MobiParseException.damaged()
            val result = if (header and 0x8000 != 0) {
                rec.copyOfRange(off + 2, off + 2 + len)
            } else {
                val sub = ByteArrayOutputStream()
                decodeInto(rec.copyOfRange(off + 2, off + 2 + len), len, depth + 1, sub, MAX_TEXT_BYTES)
                sub.toByteArray()
            }
            if (memoBytes + result.size <= MAX_MEMO_BYTES) {
                memo[index] = result
                memoBytes += result.size
            }
            return result
        }

        /** 32 bits starting at bit [pos], zero padded past the end. */
        private fun peek32(d: ByteArray, length: Int, pos: Long): Long {
            val byteIdx = (pos ushr 3).toInt()
            var w = 0L
            for (k in 0 until 5) {
                val b = if (byteIdx + k < length) d[byteIdx + k].toLong() and 0xFF else 0L
                w = (w shl 8) or b
            }
            return (w ushr (8 - (pos and 7).toInt())) and 0xFFFFFFFFL
        }
    }
}
