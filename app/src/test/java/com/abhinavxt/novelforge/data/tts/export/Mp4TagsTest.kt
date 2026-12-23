package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.audiobook.ChapterMark
import com.abhinavxt.novelforge.data.audiobook.Mp4Chapters
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Mp4TagsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun box(type: String, body: ByteArray) =
        ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray(Charsets.ISO_8859_1)).put(body).array()

    private val sample = ByteArray(40) { (it + 1).toByte() }

    /** moov(mvhd, trak(mdia(minf(stbl(stco -> sample)))) [, udta(free)]) + mdat; offset of mdat payload computed. */
    private fun fixture(moovFirst: Boolean, wide: Boolean = false, withUdta: Boolean = false): File {
        val ftyp = box("ftyp", "M4B ".toByteArray() + ByteArray(4))
        fun moov(off: Long): ByteArray {
            val co = if (wide) box("co64", ByteBuffer.allocate(16).putInt(0).putInt(1).putLong(off).array())
            else box("stco", ByteBuffer.allocate(12).putInt(0).putInt(1).putInt(off.toInt()).array())
            val trak = box("trak", box("mdia", box("minf", box("stbl", co))))
            val udta = if (withUdta) box("udta", box("free", "keep".toByteArray())) else ByteArray(0)
            return box("moov", box("mvhd", ByteArray(8)) + trak + udta)
        }
        val mdat = box("mdat", sample)
        val bytes = if (moovFirst) {
            val m = moov(0).size
            ftyp + moov((ftyp.size + m + 8).toLong()) + mdat
        } else ftyp + mdat + moov((ftyp.size + 8).toLong())
        return tmp.newFile().also { it.writeBytes(bytes) }
    }

    /** Reads the single sample through the first stco/co64 entry. */
    private fun readSample(f: File): ByteArray {
        val b = f.readBytes()
        val bb = ByteBuffer.wrap(b)
        fun find(s: Int, e: Int, name: String): Int {
            var p = s
            while (p + 8 <= e) {
                val size = bb.getInt(p); val t = String(b, p + 4, 4, Charsets.ISO_8859_1)
                if (t == name) return p
                p += size
            }
            return -1
        }
        var p = find(0, b.size, "moov")
        var end = p + bb.getInt(p)
        p += 8
        for (n in listOf("trak", "mdia", "minf", "stbl")) {
            p = find(p, end, n); end = p + bb.getInt(p); p += 8
        }
        val st = find(p, end, "stco")
        val off = if (st >= 0) bb.getInt(st + 16).toLong() else bb.getLong(find(p, end, "co64") + 16)
        return b.copyOfRange(off.toInt(), off.toInt() + sample.size)
    }

    // Minimal ilst parser: key -> (dataType, payload)
    private fun ilst(f: File): Map<String, Pair<Int, ByteArray>> {
        val b = f.readBytes(); val bb = ByteBuffer.wrap(b)
        fun path(vararg names: String): Pair<Int, Int> {
            var s = 0; var e = b.size
            for (n in names) {
                var p = s; var found = false
                while (p + 8 <= e) {
                    val size = bb.getInt(p)
                    if (String(b, p + 4, 4, Charsets.ISO_8859_1) == n) {
                        s = p + 8 + (if (n == "meta") 4 else 0); e = p + size; found = true; break
                    }
                    p += size
                }
                assertTrue("missing $n", found)
            }
            return s to e
        }
        val (s, e) = path("moov", "udta", "meta", "ilst")
        val out = LinkedHashMap<String, Pair<Int, ByteArray>>()
        var p = s
        while (p < e) {
            val size = bb.getInt(p); val key = String(b, p + 4, 4, Charsets.ISO_8859_1)
            var q = p + 8
            while (q < p + size) {
                val ds = bb.getInt(q); val t = String(b, q + 4, 4, Charsets.ISO_8859_1)
                if (t == "data") {
                    out[key] = bb.getInt(q + 8) to b.copyOfRange(q + 16, q + ds)
                } else if (key == "----" && t == "name") {
                    out["----name"] = 1 to b.copyOfRange(q + 12, q + ds)
                }
                q += ds
            }
            p += size
        }
        return out
    }

    private val tags = AudioTags(
        title = "Chapter é 1", album = "My Book", artist = "An Author", narrator = "Ryan", trackNumber = 3,
        year = 2024, genre = "Fantasy", coverJpeg = ByteArray(300) { (it * 7).toByte() },
    )
    private val marks = listOf(ChapterMark(0, "Intro"), ChapterMark(61_500, "Chapter é 2"), ChapterMark(90_000, "End"))

    private fun str(m: Map<String, Pair<Int, ByteArray>>, k: String) = String(m.getValue(k).second, Charsets.UTF_8)

    @Test fun ilstTagsRoundTrip() {
        val f = fixture(moovFirst = false)
        Mp4Tags.write(f, tags, marks)
        val m = ilst(f)
        assertEquals("Chapter é 1", str(m, "\u00A9nam"))
        assertEquals("My Book", str(m, "\u00A9alb"))
        assertEquals("An Author", str(m, "\u00A9ART"))
        assertEquals("An Author", str(m, "aART"))
        assertEquals("Ryan", str(m, "\u00A9wrt"))
        assertEquals("NARRATOR", str(m, "----name"))
        assertEquals("2024", str(m, "\u00A9day"))
        assertEquals("Fantasy", str(m, "\u00A9gen"))
        assertEquals(21, m.getValue("stik").first); assertEquals(2, m.getValue("stik").second[0].toInt())
        assertEquals(3, ByteBuffer.wrap(m.getValue("trkn").second).getShort(2).toInt())
        assertEquals(13, m.getValue("covr").first)
        assertArrayEquals(tags.coverJpeg, m.getValue("covr").second)
    }

    @Test fun chaptersReadableByAppParser() {
        val f = fixture(moovFirst = true)
        Mp4Tags.write(f, tags, marks)
        val read = Files.newByteChannel(f.toPath(), StandardOpenOption.READ).use { Mp4Chapters.read(it) }
        assertEquals(marks, read)
    }

    @Test fun moovFirstOffsetsShifted() {
        for (wide in listOf(false, true)) {
            val f = fixture(moovFirst = true, wide = wide)
            assertArrayEquals(sample, readSample(f))
            val before = f.length()
            Mp4Tags.write(f, tags, marks)
            assertTrue(f.length() > before + 300)
            assertArrayEquals("wide=$wide", sample, readSample(f))
        }
    }

    @Test fun moovLastKeepsMediaAndOffsets() {
        val f = fixture(moovFirst = false)
        Mp4Tags.write(f, tags, marks)
        assertArrayEquals(sample, readSample(f))
    }

    @Test fun secondWriteReplacesNotDuplicates() {
        val f = fixture(moovFirst = true, withUdta = true)
        Mp4Tags.write(f, tags, marks)
        Mp4Tags.write(f, tags.copy(title = "New"), marks.take(2))
        assertArrayEquals(sample, readSample(f))
        assertEquals("New", str(ilst(f), "\u00A9nam"))
        val bytes = String(f.readBytes(), Charsets.ISO_8859_1)
        assertEquals(1, Regex("chpl").findAll(bytes).count())
        assertEquals(1, Regex("ilst").findAll(bytes).count())
        assertTrue("foreign udta child kept", bytes.contains("keep"))
        val read = Files.newByteChannel(f.toPath(), StandardOpenOption.READ).use { Mp4Chapters.read(it) }
        assertEquals(marks.take(2), read)
    }

    @Test fun noCoverNoChaptersOmitsAtoms() {
        val f = fixture(moovFirst = true)
        Mp4Tags.write(f, AudioTags(title = "T"), emptyList(), asAudiobook = false)
        val m = ilst(f)
        assertNull(m["covr"]); assertNull(m["stik"]); assertNull(m["\u00A9wrt"])
        assertTrue(!String(f.readBytes(), Charsets.ISO_8859_1).contains("chpl"))
        assertArrayEquals(sample, readSample(f))
    }

    @Test fun moovLastWithExistingUdta() {
        val f = fixture(moovFirst = false, withUdta = true)
        Mp4Tags.write(f, tags, marks)
        assertArrayEquals(sample, readSample(f))
        assertTrue(String(f.readBytes(), Charsets.ISO_8859_1).contains("keep"))
        assertEquals("Ryan", str(ilst(f), "\u00A9wrt"))
        assertTrue(!File(f.parentFile, f.name + ".tagtmp").exists())
    }

    @Test fun largeSizeAndSizeZeroMdatAfterMoov() {
        for (zero in listOf(false, true)) {
            val ftyp = box("ftyp", "M4B ".toByteArray() + ByteArray(4))
            fun moov(off: Int) = box("moov", box("mvhd", ByteArray(8)) +
                box("trak", box("mdia", box("minf", box("stbl",
                    box("stco", ByteBuffer.allocate(12).putInt(0).putInt(1).putInt(off).array()))))))
            val hdr = if (zero) ByteBuffer.allocate(8).putInt(0).put("mdat".toByteArray()).array()
            else ByteBuffer.allocate(16).putInt(1).put("mdat".toByteArray()).putLong(16L + sample.size).array()
            val off = ftyp.size + moov(0).size + hdr.size
            val f = tmp.newFile().also { it.writeBytes(ftyp + moov(off) + hdr + sample) }
            Mp4Tags.write(f, tags, marks)
            assertArrayEquals("zero=$zero", sample, readSample(f))
        }
    }

    @Test fun stcoUpgradedToCo64WhenOffsetsExceed32Bits() {
        val old = box("moov", box("trak", box("mdia", box("minf", box("stbl",
            box("stco", ByteBuffer.allocate(16).putInt(0).putInt(2).putInt(100).putInt(-16).array()))))))
        val grown = old + ByteArray(0)
        val r = Mp4Tags.shiftChunkOffsets(grown, 50L, old.size - 100) // pretend moov grew by 100
        val s = String(r, Charsets.ISO_8859_1)
        assertTrue(s.contains("co64") && !s.contains("stco"))
        val i = s.indexOf("co64")
        val bb = ByteBuffer.wrap(r)
        assertEquals(2, bb.getInt(i + 8))
        val delta = r.size - (old.size - 100)
        assertEquals(100L + delta, bb.getLong(i + 12))
        assertEquals(0xFFFFFFF0L + delta, bb.getLong(i + 20))
    }

    @Test(expected = IllegalArgumentException::class) fun tooManyChaptersThrows() {
        Mp4Tags.write(fixture(true), tags, List(256) { ChapterMark(it * 1000L, "c$it") })
    }
}
