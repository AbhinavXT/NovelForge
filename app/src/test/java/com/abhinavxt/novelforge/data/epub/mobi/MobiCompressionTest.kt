package com.abhinavxt.novelforge.data.epub.mobi

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import kotlin.random.Random

class MobiCompressionTest {

    private fun assertDamaged(block: () -> Unit) {
        try {
            block()
            fail("expected MobiParseException")
        } catch (e: MobiParseException) {
            assertEquals(MobiParseException.DAMAGED, e.userMessage)
        }
    }

    // ---- PDB ----

    @Test fun pdbReadsRecords() {
        val recs = listOf(byteArrayOf(1, 2), byteArrayOf(), byteArrayOf(3, 4, 5))
        PdbFile.fromBytes(TestMobiCodecs.pdb(recs)).use { p ->
            assertEquals(3, p.recordCount)
            assertEquals("BOOKMOBI", p.typeAndCreator)
            assertEquals("Test Book", p.name)
            assertTrue(p.isMobiOrPalmDoc)
            assertArrayEquals(recs[0], p.record(0))
            assertEquals(0, p.record(1).size)
            assertArrayEquals(recs[2], p.record(2))
        }
    }

    @Test fun pdbOutOfRangeRecordThrows() {
        PdbFile.fromBytes(TestMobiCodecs.pdb(listOf(byteArrayOf(1)))).use { p ->
            assertDamaged { p.record(1) }
            assertDamaged { p.record(-1) }
        }
    }

    @Test fun pdbBadOffsetsThrow() {
        val bytes = TestMobiCodecs.pdb(listOf(byteArrayOf(1, 2), byteArrayOf(3)))
        val bad = bytes.copyOf()
        bad[78 + 8] = 0x7F // second record offset far beyond end of file
        assertDamaged { PdbFile.fromBytes(bad) }
        val decreasing = bytes.copyOf()
        decreasing[78 + 8 + 3] = 10 // offset below the record table
        decreasing[78 + 8 + 2] = 0
        assertDamaged { PdbFile.fromBytes(decreasing) }
    }

    @Test fun pdbTooShortOrZeroRecords() {
        try {
            PdbFile.fromBytes(ByteArray(10))
            fail()
        } catch (e: MobiParseException) {
            assertEquals(MobiParseException.NOT_MOBI, e.userMessage)
        }
        assertDamaged { PdbFile.fromBytes(TestMobiCodecs.pdb(emptyList())) }
    }

    @Test fun pdbOpensFromFileAndRejectsHugeFile() {
        val f = File.createTempFile("pdbtest", ".mobi")
        try {
            f.writeBytes(TestMobiCodecs.pdb(listOf(byteArrayOf(9, 8)), typeCreator = "TEXtREAd"))
            PdbFile.open(f).use { p ->
                assertEquals("TEXtREAd", p.typeAndCreator)
                assertArrayEquals(byteArrayOf(9, 8), p.record(0))
            }
            java.io.RandomAccessFile(f, "rw").use { it.setLength(PdbFile.MAX_FILE_BYTES + 1) }
            try {
                PdbFile.open(f)
                fail()
            } catch (e: MobiParseException) {
                assertEquals(MobiParseException.TOO_LARGE, e.userMessage)
            }
        } finally {
            f.delete()
        }
    }

    // ---- PalmDOC ----

    @Test fun palmDocHandAssembled() {
        // literal 'A', copy-run of 2 raw bytes, space+'b' pair, back-reference dist 4 len 3
        val data = byteArrayOf(0x41, 0x02, 0xE9.toByte(), 0xFF.toByte(), 0xE2.toByte(), 0x80.toByte(), 0x20)
        // 0x80 0x20: pair = 0x8020, dist = (0x8020>>3)&0x7FF = 4, len = (0x20 & 7)+3 = 3
        val out = MobiCompression.palmDocDecompress(data, data.size, 100)
        // output so far: 41 E9 FF 20 62 then copy 3 from 4 back: E9 FF 20
        assertArrayEquals(
            byteArrayOf(0x41, 0xE9.toByte(), 0xFF.toByte(), 0x20, 0x62, 0xE9.toByte(), 0xFF.toByte(), 0x20),
            out,
        )
    }

    @Test fun palmDocOverlappingCopy() {
        val data = byteArrayOf(0x61, 0x80.toByte(), 0x0B) // 'a', dist 1, len 6 -> "aaaaaaa"
        assertEquals("aaaaaaa", String(MobiCompression.palmDocDecompress(data, data.size, 64)))
    }

    @Test fun palmDocRoundTrip() {
        val text = ("It was the best of times, it was the worst of times, it was the age of wisdom. " +
            "éè café “quoted” \u0000nul and\ttab ").repeat(20)
        val src = text.toByteArray(Charsets.UTF_8)
        val enc = TestMobiCodecs.palmDocEncode(src)
        assertTrue(enc.size < src.size)
        assertArrayEquals(src, MobiCompression.palmDocDecompress(enc, enc.size, src.size + 100))
    }

    @Test fun palmDocRoundTripRandomBytes() {
        val rnd = Random(7)
        repeat(30) {
            val src = ByteArray(rnd.nextInt(1, 4096)) { (rnd.nextInt(0, 6) * rnd.nextInt(0, 60)).toByte() }
            val enc = TestMobiCodecs.palmDocEncode(src)
            assertArrayEquals(src, MobiCompression.palmDocDecompress(enc, enc.size, 8192))
        }
    }

    @Test fun palmDocMalformedThrows() {
        assertDamaged { MobiCompression.palmDocDecompress(byteArrayOf(0x80.toByte()), 1, 100) } // truncated pair
        assertDamaged { MobiCompression.palmDocDecompress(byteArrayOf(0x80.toByte(), 0x0B), 2, 100) } // distance beyond output
        assertDamaged { MobiCompression.palmDocDecompress(byteArrayOf(0x41, 0x80.toByte(), 0x00), 3, 100) } // distance 0
        assertDamaged { MobiCompression.palmDocDecompress(byteArrayOf(0x05, 1, 2), 3, 100) } // run past end
        assertDamaged { MobiCompression.palmDocDecompress(ByteArray(20) { 0x41 }, 20, 10) } // output cap
    }

    // ---- trailing entries ----

    private val text = "hello".toByteArray()

    @Test fun stripNoFlags() {
        assertEquals(5, MobiCompression.strippedLength(text, 0))
    }

    @Test fun stripFlag1MultibyteOverlap() {
        // last byte low 2 bits = 2 -> drop 3 bytes
        assertEquals(5, MobiCompression.strippedLength(text + byteArrayOf(0x80.toByte(), 0x81.toByte(), 0x02), 1))
    }

    @Test fun stripFlag2() {
        // backward varint 0x83 = size 3 including itself: two data bytes + size byte
        assertEquals(5, MobiCompression.strippedLength(text + byteArrayOf(9, 9, 0x83.toByte()), 2))
    }

    @Test fun stripFlags1And2Combined() {
        // layout: text | bit1 entry (1 overlap byte + size byte 0x01 -> drop 2) | bit2 entry (size 3)
        val rec = text + byteArrayOf(0x41, 0x01) + byteArrayOf(7, 7, 0x83.toByte())
        assertEquals(5, MobiCompression.strippedLength(rec, 3))
    }

    @Test fun stripFlags1_2_4() {
        // text | multibyte [x, 0x01] | 0x2 entry (size 3) | 0x4 entry (size 4); stripped from the end backwards
        val rec = text + byteArrayOf(0x41, 0x01) + byteArrayOf(7, 7, 0x83.toByte()) + byteArrayOf(5, 5, 5, 0x84.toByte())
        assertEquals(5, MobiCompression.strippedLength(rec, 7))
    }

    @Test fun stripMultiByteBackwardVarint() {
        // backward varint: the most significant group comes first in the file and carries the stop bit,
        // so reading from the end gives 0x02 then 0x81 => 2 + (1 shl 7) = 130 = 128 data bytes + 2 size bytes.
        val entry = ByteArray(128) { 9 } + byteArrayOf(0x81.toByte(), 0x02)
        assertEquals(5, MobiCompression.strippedLength(text + entry, 2))
    }

    @Test fun stripMalformedThrows() {
        assertDamaged { MobiCompression.strippedLength(byteArrayOf(0x01), 2) } // no stop bit before start
        assertDamaged { MobiCompression.strippedLength(byteArrayOf(1, 2, 0xFF.toByte()), 2) } // size 127 > record
        assertDamaged { MobiCompression.strippedLength(byteArrayOf(0x03), 1) } // overlap 4 > length
        assertDamaged { MobiCompression.strippedLength(ByteArray(0), 1) }
    }

    // ---- full text assembly ----

    private fun params(compression: Int, textLen: Int, count: Int, flags: Int = 0, huffIdx: Int = 0, huffCnt: Int = 0) =
        MobiCompression.TextParams(compression, textLen.toLong(), count, 4096, flags, huffIdx, huffCnt)

    @Test fun decompressTextPalmDocWithTrailingEntries() {
        val a = ("alpha beta gamma delta ".repeat(100)).toByteArray()
        val b = "tail text".toByteArray()
        val trailer = byteArrayOf(9, 9, 0x83.toByte()) // one 0x2 entry, size 3 including its size byte
        val recs = listOf(ByteArray(16), TestMobiCodecs.palmDocEncode(a) + trailer, TestMobiCodecs.palmDocEncode(b) + trailer)
        PdbFile.fromBytes(TestMobiCodecs.pdb(recs)).use { p ->
            val out = MobiCompression.decompressText(p, params(MobiCompression.PALMDOC, a.size + b.size, 2, 2))
            assertArrayEquals(a + b, out)
        }
    }

    @Test fun decompressTextNoneAndCaps() {
        val recs = listOf(ByteArray(16), "abc".toByteArray(), "def".toByteArray())
        PdbFile.fromBytes(TestMobiCodecs.pdb(recs)).use { p ->
            assertEquals("abcdef", String(MobiCompression.decompressText(p, params(MobiCompression.NONE, 6, 2))))
            // output larger than header length + 4 KB slack -> malformed
            val big = listOf(ByteArray(16)) + List(3) { ByteArray(4096) { 0x41 } }
            PdbFile.fromBytes(TestMobiCodecs.pdb(big)).use { q ->
                assertDamaged { MobiCompression.decompressText(q, params(MobiCompression.NONE, 10, 3)) }
            }
            // declared text length over 40 MB
            try {
                MobiCompression.decompressText(p, params(MobiCompression.NONE, 41 * 1024 * 1024, 2))
                fail()
            } catch (e: MobiParseException) {
                assertEquals(MobiParseException.TOO_LARGE, e.userMessage)
            }
            // text record count past the last record, unknown compression
            assertDamaged { MobiCompression.decompressText(p, params(MobiCompression.NONE, 6, 3)) }
            assertDamaged { MobiCompression.decompressText(p, params(7, 6, 2)) }
        }
    }

    @Test fun decompressTextSingleRecordOverPerRecordCapThrows() {
        // a record that expands past 2x record size
        val src = ByteArray(9000) { 0x41 }
        val enc = TestMobiCodecs.palmDocEncode(src)
        PdbFile.fromBytes(TestMobiCodecs.pdb(listOf(ByteArray(16), enc))).use { p ->
            assertDamaged { MobiCompression.decompressText(p, params(MobiCompression.PALMDOC, 9000, 1)) }
        }
    }

    // ---- HUFF/CDIC ----

    private fun huffPdb(compressed: List<ByteArray>): ByteArray {
        val cdics = TestMobiCodecs.HuffScheme.cdicRecords()
        val recs = listOf(ByteArray(16)) + compressed + listOf(TestMobiCodecs.HuffScheme.huffRecord()) + cdics
        return TestMobiCodecs.pdb(recs)
    }

    @Test fun huffCdicRoundTripAllBytes() {
        val src = ByteArray(256 * 3) { it.toByte() } + "The quick brown fox".toByteArray()
        val enc = TestMobiCodecs.HuffScheme.encode(src)
        PdbFile.fromBytes(huffPdb(listOf(enc))).use { p ->
            val out = MobiCompression.decompressText(p, params(MobiCompression.HUFF_CDIC, src.size, 1, 0, 2, 3))
            assertArrayEquals(src, out)
        }
    }

    @Test fun huffCdicNestedEntry() {
        val src = "abracadabra, a bab ab".toByteArray()
        val enc = TestMobiCodecs.HuffScheme.encode(src, useNested = true)
        PdbFile.fromBytes(huffPdb(listOf(enc))).use { p ->
            val out = MobiCompression.decompressText(p, params(MobiCompression.HUFF_CDIC, src.size, 1, 0, 2, 3))
            assertEquals(String(src), String(out))
        }
    }

    @Test fun huffCdicMultipleRecordsAndTrailingEntries() {
        val r1 = TestMobiCodecs.HuffScheme.encode("first record ".toByteArray()) + byteArrayOf(0x81.toByte())
        val r2 = TestMobiCodecs.HuffScheme.encode("second".toByteArray()) + byteArrayOf(0x81.toByte())
        // flag 0x2 with size 1 would be invalid (size must cover itself and be >= 1 byte: 0x81 = size 1, ok)
        PdbFile.fromBytes(huffPdb(listOf(r1, r2))).use { p ->
            val out = MobiCompression.decompressText(p, params(MobiCompression.HUFF_CDIC, 19, 2, 2, 3, 3))
            assertEquals("first record second", String(out))
        }
    }

    @Test fun huffCdicMalformedThrows() {
        val enc = TestMobiCodecs.HuffScheme.encode("hello".toByteArray())
        // bad HUFF magic
        val cdics = TestMobiCodecs.HuffScheme.cdicRecords()
        val badHuff = TestMobiCodecs.HuffScheme.huffRecord().also { it[0] = 'X'.code.toByte() }
        PdbFile.fromBytes(TestMobiCodecs.pdb(listOf(ByteArray(16), enc, badHuff) + cdics)).use { p ->
            assertDamaged { MobiCompression.decompressText(p, params(MobiCompression.HUFF_CDIC, 5, 1, 0, 2, 3)) }
        }
        // missing CDIC records / index out of range
        PdbFile.fromBytes(huffPdb(listOf(enc))).use { p ->
            assertDamaged { MobiCompression.decompressText(p, params(MobiCompression.HUFF_CDIC, 5, 1, 0, 2, 1)) }
            assertDamaged { MobiCompression.decompressText(p, params(MobiCompression.HUFF_CDIC, 5, 1, 0, 50, 3)) }
        }
    }

    @Test fun huffCdicDeepRecursionIsCapped() {
        // a nested entry whose coded payload refers to itself: entry 16 -> code for entry 16
        val selfRef = byteArrayOf(0xFE.toByte(), 0xF0.toByte()) // 12-bit code 0xFEF = entry 16, then padding
        val cdics = TestMobiCodecs.HuffScheme.cdicRecords().toMutableList()
        // replace CDIC record 1 with one whose entry 16 refers to itself
        val entries = ArrayList<ByteArray>()
        for (j in 0 until 256) {
            entries += if (j == 16) byteArrayOf((selfRef.size shr 8).toByte(), selfRef.size.toByte()) + selfRef
            else byteArrayOf(0x80.toByte(), 0x01, (j + 0xF0).toByte())
        }
        val offsets = java.io.ByteArrayOutputStream()
        val body = java.io.ByteArrayOutputStream()
        var off = 512
        for (e in entries) { offsets.write(byteArrayOf((off shr 8).toByte(), off.toByte())); off += e.size; body.write(e) }
        val head = "CDIC".toByteArray() + byteArrayOf(0, 0, 0, 16, 0, 0, 1, 0, 0, 0, 0, 8)
        cdics[0] = head + offsets.toByteArray() + body.toByteArray()
        val enc = TestMobiCodecs.HuffScheme.encode("x".toByteArray()) + byteArrayOf(0xFE.toByte(), 0xF0.toByte())
        val recs = listOf(ByteArray(16), enc, TestMobiCodecs.HuffScheme.huffRecord()) + cdics
        PdbFile.fromBytes(TestMobiCodecs.pdb(recs)).use { p ->
            assertDamaged { MobiCompression.decompressText(p, params(MobiCompression.HUFF_CDIC, 10, 1, 0, 2, 3)) }
        }
    }
}
