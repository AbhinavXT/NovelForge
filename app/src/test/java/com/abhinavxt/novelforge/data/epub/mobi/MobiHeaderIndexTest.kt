package com.abhinavxt.novelforge.data.epub.mobi

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private fun ByteArrayOutputStream.u32(v: Long) {
    write(((v shr 24) and 0xFF).toInt()); write(((v shr 16) and 0xFF).toInt())
    write(((v shr 8) and 0xFF).toInt()); write((v and 0xFF).toInt())
}

private fun ByteArrayOutputStream.u16(v: Int) { write((v shr 8) and 0xFF); write(v and 0xFF) }

private fun fwd(v: Long): ByteArray {
    val parts = ArrayList<Int>()
    var x = v
    do { parts.add(0, (x and 0x7F).toInt()); x = x shr 7 } while (x > 0)
    parts[parts.size - 1] = parts.last() or 0x80
    return ByteArray(parts.size) { parts[it].toByte() }
}

private fun setU32(b: ByteArray, off: Int, v: Long) {
    for (i in 0 until 4) b[off + i] = ((v shr (24 - 8 * i)) and 0xFF).toByte()
}

private fun buildRecord0(
    encryption: Int = 0,
    exth: List<Pair<Int, ByteArray>> = emptyList(),
    fullName: String = "Full Name",
    headerLength: Int = 264,
    encoding: Long = 65001,
): ByteArray {
    val head = ByteArray(16 + maxOf(headerLength, 264))
    head[1] = 2 // PalmDOC compression
    setU32(head, 4, 1000); head[9] = 3; head[10] = 0x10; head[11] = 0
    head[12] = (encryption shr 8).toByte(); head[13] = encryption.toByte()
    "MOBI".forEachIndexed { i, c -> head[16 + i] = c.code.toByte() }
    setU32(head, 20, headerLength.toLong())
    setU32(head, 24, 2); setU32(head, 28, encoding); setU32(head, 36, 8)
    setU32(head, 108, 10)
    setU32(head, 128, if (exth.isNotEmpty()) 0x40 else 0)
    setU32(head, 192, 0xFFFFFFFFL); setU32(head, 244, 7)
    if (headerLength >= 264) { setU32(head, 248, 20); setU32(head, 252, 21); setU32(head, 260, 0xFFFFFFFFL) }
    setU32(head, 240, 3)
    val trimmed = head.copyOf(16 + headerLength)
    val out = ByteArrayOutputStream()
    out.write(trimmed)
    if (exth.isNotEmpty()) {
        val body = ByteArrayOutputStream()
        exth.forEach { (t, d) -> body.u32(t.toLong()); body.u32(d.size + 8L); body.write(d) }
        out.write("EXTH".toByteArray()); out.u32(12L + body.size()); out.u32(exth.size.toLong())
        out.write(body.toByteArray())
        while (out.size() % 4 != 0) out.write(0)
    }
    val nameBytes = fullName.toByteArray()
    val bytes = out.toByteArray() + nameBytes + ByteArray(4)
    setU32(bytes, 84, out.size().toLong()); setU32(bytes, 88, nameBytes.size.toLong())
    return bytes
}

private fun int4(v: Long) = ByteArrayOutputStream().also { it.u32(v) }.toByteArray()

class MobiHeaderTest {
    @Test fun readsMetadata() {
        val r0 = buildRecord0(
            exth = listOf(
                100 to "Ann Author".toByteArray(), 100 to "Bo Co".toByteArray(),
                103 to "A <b>tale</b>".toByteArray(), 524 to "en".toByteArray(),
                201 to int4(3), 202 to int4(4), 121 to int4(55), 125 to int4(9),
                503 to "Updated Title".toByteArray(),
            ),
        )
        val h = MobiHeader.parse(r0, "pdbname")
        assertEquals("Updated Title", h.title)
        assertEquals(listOf("Ann Author", "Bo Co"), h.authors)
        assertEquals("A <b>tale</b>", h.description)
        assertEquals("en", h.language)
        assertEquals(3, h.coverOffset); assertEquals(4, h.thumbOffset)
        assertEquals(55, h.kf8Boundary); assertEquals(9, h.resourceCount)
        assertEquals("Full Name", h.fullName)
        assertEquals(8L, h.version); assertEquals(10, h.firstImageIndex)
        assertEquals(7, h.ncxIndex); assertEquals(20, h.fragmentIndex); assertEquals(21, h.skeletonIndex)
        assertNull(h.fdstIndex); assertNull(h.guideIndex)
        assertEquals(3, h.extraRecordFlags); assertEquals(2, h.compression)
    }

    @Test fun titleFallsBackToFullNameThenPdbName() {
        assertEquals("Full Name", MobiHeader.parse(buildRecord0(), "pdb").title)
        assertEquals("pdb", MobiHeader.parse(buildRecord0(fullName = ""), "pdb").title)
    }

    @Test fun cp1252AndFieldsBeyondHeaderAreAbsent() {
        val r0 = buildRecord0(headerLength = 228, encoding = 1252, exth = listOf(100 to byteArrayOf(0xE9.toByte())))
        val h = MobiHeader.parse(r0)
        assertEquals(listOf("é"), h.authors)
        assertNull(h.ncxIndex) // offset 244 is past a 228-byte header
    }

    private fun message(block: () -> Unit): String? =
        try { block(); null } catch (e: MobiParseException) { e.message }

    @Test fun drmIsRefused() {
        assertEquals(MobiParseException.DRM, message { MobiHeader.parse(buildRecord0(encryption = 2)) })
        assertEquals(MobiParseException.DRM, message { MobiHeader.parse(buildRecord0(encryption = 1)) })
    }

    @Test fun notMobiAndDamaged() {
        assertEquals(MobiParseException.NOT_MOBI, message { MobiHeader.parse(ByteArray(100)) })
        val bad = buildRecord0(); setU32(bad, 20, 5000)
        assertEquals(MobiParseException.DAMAGED, message { MobiHeader.parse(bad) })
    }

    @Test fun truncatedExthDoesNotCrash() {
        val r0 = buildRecord0(exth = listOf(100 to "Ann".toByteArray()))
        val cut = r0.copyOf(16 + 264 + 14)
        assertTrue(MobiHeader.parse(cut).authors.isEmpty())
    }

    private fun head(magic: ByteArray, type: String = "BOOKMOBI"): ByteArray {
        val b = ByteArray(80)
        magic.copyInto(b)
        if (magic.isEmpty()) type.toByteArray().copyInto(b, 60)
        return b
    }

    @Test fun sniffing() {
        assertEquals(MobiParseException.TOPAZ, message { MobiHeader.sniffFile(head("TPZ0".toByteArray())) })
        assertEquals(MobiParseException.KFX, message { MobiHeader.sniffFile(head("CONT".toByteArray())) })
        assertEquals(MobiParseException.KFX, message {
            MobiHeader.sniffFile(head(byteArrayOf(0xEA.toByte()) + "DRMION".toByteArray() + byteArrayOf(0xEE.toByte())))
        })
        assertEquals(MobiParseException.NOT_MOBI, message { MobiHeader.sniffFile(head(ByteArray(0), "SOMETHNG")) })
        assertEquals(MobiParseException.NOT_MOBI, message { MobiHeader.sniffFile(ByteArray(10)) })
        MobiHeader.sniffFile(head(ByteArray(0)))
        MobiHeader.sniffFile(head(ByteArray(0), "TEXtREAd"))
    }
}

class MobiIndexTest {
    // TAGX: 1 filepos, 2 length, 3 label, 4 depth (single-bit masks, control byte 0);
    // 6 = two values per group with mask 0xC0 (1..3 groups, or all bits = byte-length varint).
    private val tagx = listOf(
        intArrayOf(1, 1, 0x01, 0), intArrayOf(2, 1, 0x02, 0), intArrayOf(3, 1, 0x04, 0),
        intArrayOf(4, 1, 0x08, 0), intArrayOf(6, 2, 0xC0, 0), intArrayOf(0, 0, 0, 1),
    )

    private fun indx(headerLen: Int, idxt: Int, count: Int, indexRecords: Int, cncx: Int): ByteArray {
        val h = ByteArray(headerLen)
        "INDX".forEachIndexed { i, c -> h[i] = c.code.toByte() }
        setU32(h, 4, headerLen.toLong()); setU32(h, 20, idxt.toLong()); setU32(h, 24, count.toLong())
        setU32(h, 28, 65001); setU32(h, 36, count.toLong()); setU32(h, 52, cncx.toLong())
        return h
    }

    private fun entry(name: String, control: Int, values: List<ByteArray>): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(name.length); o.write(name.toByteArray()); o.write(control)
        values.forEach { o.write(it) }
        return o.toByteArray()
    }

    private fun buildIndex(entries: List<ByteArray>, cncxRecord: ByteArray): List<ByteArray> {
        val t = ByteArrayOutputStream()
        t.write("TAGX".toByteArray()); t.u32(12L + tagx.size * 4); t.u32(1)
        tagx.forEach { r -> r.forEach { t.write(it) } }
        val header = indx(192, 0, 1, 1, 1) + t.toByteArray()

        val body = ByteArrayOutputStream()
        val offs = ArrayList<Int>()
        val headLen = 192
        body.write(ByteArray(headLen))
        entries.forEach { offs.add(body.size()); body.write(it) }
        val idxtAt = body.size()
        body.write("IDXT".toByteArray()); offs.forEach { body.u16(it) }
        val data = body.toByteArray()
        val h = indx(headLen, idxtAt, entries.size, 1, 0)
        h.copyInto(data, 0, 0, headLen)
        return listOf(header, data, cncxRecord)
    }

    private fun cncxRecord(vararg labels: String): Pair<ByteArray, List<Int>> {
        val o = ByteArrayOutputStream(); val offs = ArrayList<Int>()
        labels.forEach { offs.add(o.size()); val b = it.toByteArray(); o.write(fwd(b.size.toLong())); o.write(b) }
        return o.toByteArray() to offs
    }

    @Test fun decodesNcxWithLabelsDepthAndMultiValueTags() {
        val (cncx, offs) = cncxRecord("Chapter One", "Sec é 1.1", "Part Two")
        val entries = listOf(
            entry("0", 0x0F, listOf(fwd(0), fwd(5000), fwd(offs[0].toLong()), fwd(0))),
            // depth 1, tag 6 with one group (2 values)
            entry("1", 0x0F or 0x40, listOf(fwd(100), fwd(200), fwd(offs[1].toLong()), fwd(1), fwd(7), fwd(300))),
            // tag 6 byte-length form: its varint (3 bytes) precedes all values
            entry("2", 0x05 or 0xC0, listOf(fwd(3), fwd(9000), fwd(offs[2].toLong()), fwd(1), fwd(2), fwd(3))),
        )
        val recs = buildIndex(entries, cncx)
        val ncx = MobiIndex.readNcx(0, 65001) { recs[it] }
        assertEquals(3, ncx.size)
        assertEquals("Chapter One", ncx[0].label); assertEquals(0, ncx[0].depth)
        assertEquals(0L, ncx[0].filePos); assertEquals(5000L, ncx[0].length)
        assertEquals("Sec é 1.1", ncx[1].label); assertEquals(1, ncx[1].depth)
        assertEquals(7L to 300L, ncx[1].position)
        assertEquals("Part Two", ncx[2].label)
        assertEquals(listOf(1L, 2L, 3L), MobiIndex.read(0) { recs[it] }.first[2].tags[6])
        assertEquals("2", MobiIndex.read(0) { recs[it] }.first[2].name)
    }

    @Test fun twoGroupsGiveFourValues() {
        val (cncx, _) = cncxRecord("x")
        val recs = buildIndex(listOf(entry("a", 0x80, listOf(fwd(1), fwd(2), fwd(3), fwd(4)))), cncx)
        assertEquals(listOf(1L, 2L, 3L, 4L), MobiIndex.read(0) { recs[it] }.first[0].tags[6])
    }

    @Test fun malformedIndexThrowsFormatException() {
        val (cncx, _) = cncxRecord("x")
        val recs = buildIndex(listOf(entry("a", 0x01, listOf(fwd(1)))), cncx).toMutableList()
        recs[1] = recs[1].copyOf(60) // IDXT now out of bounds
        try { MobiIndex.read(0) { recs[it] }; fail() } catch (e: MobiParseException) {
            assertEquals(MobiParseException.DAMAGED, e.message)
        }
        try { MobiIndex.read(0) { ByteArray(4) }; fail() } catch (e: MobiParseException) { }
    }
}
