package com.abhinavxt.novelforge.data.epub.mobi

import java.io.ByteArrayOutputStream

/** Test-only encoders written from the format descriptions. */
object TestMobiCodecs {

    /** Minimal PDB file: records[0] is record 0. */
    fun pdb(records: List<ByteArray>, typeCreator: String = "BOOKMOBI", name: String = "Test Book"): ByteArray {
        val out = ByteArrayOutputStream()
        val h = ByteArray(78)
        name.toByteArray().copyInto(h)
        typeCreator.toByteArray(Charsets.ISO_8859_1).copyInto(h, 60)
        h[76] = (records.size shr 8).toByte()
        h[77] = records.size.toByte()
        out.write(h)
        var off = 78 + records.size * 8 + 2
        for ((i, r) in records.withIndex()) {
            out.write(byteArrayOf((off ushr 24).toByte(), (off ushr 16).toByte(), (off ushr 8).toByte(), off.toByte()))
            out.write(byteArrayOf(0, 0, 0, i.toByte()))
            off += r.size
        }
        out.write(byteArrayOf(0, 0))
        records.forEach { out.write(it) }
        return out.toByteArray()
    }

    /** Greedy PalmDOC LZ77 encoder using all four code forms. */
    fun palmDocEncode(src: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < src.size) {
            // back reference
            var bestLen = 0
            var bestDist = 0
            for (d in 1..minOf(i, 2047)) {
                var l = 0
                while (l < 10 && i + l < src.size && src[i + l - d] == src[i + l]) l++
                if (l > bestLen) { bestLen = l; bestDist = d }
            }
            val b = src[i].toInt() and 0xFF
            if (bestLen >= 3) {
                val code = (bestDist shl 3) or (bestLen - 3)
                out.write(0x80 or (code shr 8))
                out.write(code and 0xFF)
                i += bestLen
            } else if (b == 0x20 && i + 1 < src.size && (src[i + 1].toInt() and 0xFF) in 0x40..0x7F) {
                out.write((src[i + 1].toInt() and 0xFF) xor 0x80)
                i += 2
            } else if (b == 0 || b in 0x09..0x7F) {
                out.write(b)
                i++
            } else {
                var n = 0
                while (n < 8 && i + n < src.size) {
                    val c = src[i + n].toInt() and 0xFF
                    if (c == 0 || c in 0x09..0x7F) break
                    n++
                }
                out.write(n)
                out.write(src, i, n)
                i += n
            }
        }
        return out.toByteArray()
    }

    private fun u32(v: Long) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun u16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())

    /**
     * Test HUFF/CDIC scheme. Bytes 0x00..0xEF use an 8-bit terminal code equal to the byte
     * (dictionary entry 256 + 0xEF - byte). Bytes 0xF0..0xFF use a 12-bit non-terminal code
     * 0xFFF - (byte - 0xF0) (entry byte - 0xF0). Entry 16 is a nested entry that expands to "ab"
     * through further HUFF coding; [encode] emits it for every "ab" when useNested is set.
     * Entries 0..255 live in CDIC record 1, 256..495 in record 2 (8 code bits).
     */
    object HuffScheme {
        const val NESTED_ENTRY = 16

        fun encode(src: ByteArray, useNested: Boolean = false): ByteArray {
            val bits = StringBuilder()
            fun put(v: Int, n: Int) { for (k in n - 1 downTo 0) bits.append(if ((v shr k) and 1 == 1) '1' else '0') }
            var i = 0
            while (i < src.size) {
                val b = src[i].toInt() and 0xFF
                if (useNested && b == 'a'.code && i + 1 < src.size && src[i + 1] == 'b'.code.toByte()) {
                    put(0xFFF - NESTED_ENTRY, 12)
                    i += 2
                    continue
                }
                if (b < 0xF0) put(b, 8) else put(0xFFF - (b - 0xF0), 12)
                i++
            }
            while (bits.length % 8 != 0) bits.append('0')
            return ByteArray(bits.length / 8) { bits.substring(it * 8, it * 8 + 8).toInt(2).toByte() }
        }

        fun huffRecord(): ByteArray {
            val cacheOff = 24
            val baseOff = cacheOff + 1024
            val out = ByteArrayOutputStream()
            out.write("HUFF".toByteArray())
            out.write(u32(24)); out.write(u32(cacheOff.toLong())); out.write(u32(baseOff.toLong()))
            out.write(ByteArray(8))
            for (top in 0 until 256) {
                if (top < 0xF0) {
                    val m = 0x1EFL // index = 0x1EF - code => 256 + 0xEF - code
                    out.write(u32((m shl 8) or 0x80L or 8L))
                } else {
                    out.write(u32(8L)) // non-terminal, minimum length 8
                }
            }
            for (l in 1..32) {
                when {
                    l == 12 -> { out.write(u32(0xF00)); out.write(u32(0xFFF)) }
                    l < 32 -> { out.write(u32(1L shl l)); out.write(u32(0)) }
                    else -> { out.write(u32(0xFFFFFFFFL)); out.write(u32(0)) }
                }
            }
            return out.toByteArray()
        }

        fun cdicRecords(): List<ByteArray> {
            fun literal(b: Int) = u16(0x8001) + byteArrayOf(b.toByte())
            val entries = ArrayList<ByteArray>()
            for (j in 0 until 256) {
                entries += if (j == NESTED_ENTRY) {
                    val nested = encode("ab".toByteArray())
                    u16(nested.size) + nested
                } else {
                    literal(j + 0xF0)
                }
            }
            for (k in 0 until 240) entries += literal(0xEF - k) // entry 256 + k  => byte 0xEF - k
            return listOf(entries.subList(0, 256), entries.subList(256, entries.size)).map { chunk ->
                val body = ByteArrayOutputStream()
                val offsets = ByteArrayOutputStream()
                val tableSize = chunk.size * 2
                var off = tableSize
                for (e in chunk) { offsets.write(u16(off)); off += e.size; body.write(e) }
                "CDIC".toByteArray() + u32(16) + u32(chunk.size.toLong()) + u32(8) + offsets.toByteArray() + body.toByteArray()
            }
        }
    }
}
