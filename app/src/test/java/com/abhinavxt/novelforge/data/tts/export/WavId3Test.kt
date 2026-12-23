package com.abhinavxt.novelforge.data.tts.export

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WavId3Test {
    @get:Rule val tmp = TemporaryFolder()
    private val tags = AudioTags(title = "Title é", album = "Alb", artist = "Art", narrator = "Ryan",
        trackNumber = 2, year = 2023, genre = "Sci-Fi", coverJpeg = byteArrayOf(1, 2, 3, 4, 5))

    @Test fun wavInfoRoundTripAndRiffSize() {
        val data = ByteArray(11)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + data.size)
            .put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(22050).putInt(44100).putShort(2)
            .putShort(16).put("data".toByteArray()).putInt(data.size).array()
        val f = tmp.newFile("a.wav").also { it.writeBytes(header + data) }
        WavInfoTags.append(f, tags)
        val b = f.readBytes(); val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(b.size - 8, bb.getInt(4))
        val list = String(b, Charsets.ISO_8859_1).indexOf("LIST")
        assertTrue(list % 2 == 0)
        assertEquals("INFO", String(b, list + 8, 4))
        val found = HashMap<String, String>()
        var p = list + 12; val end = list + 8 + bb.getInt(list + 4)
        while (p < end) {
            val n = bb.getInt(p + 4)
            found[String(b, p, 4)] = String(b, p + 8, n - 1, Charsets.UTF_8)
            p += 8 + n + (n % 2)
        }
        assertEquals(end, p)
        assertEquals("Title é", found["INAM"]); assertEquals("Art", found["IART"]); assertEquals("Sci-Fi", found["IGNR"])
        assertEquals("2023", found["ICRD"]); assertEquals("Alb", found["IPRD"]); assertEquals("Narrator: Ryan", found["ICMT"])
    }

    @Test fun wavNoTagsIsNoop() {
        assertEquals(0, WavInfoTags.buildChunk(AudioTags()).size)
    }

    private fun unsync(b: ByteArray, o: Int) = (b[o].toInt() shl 21) or (b[o + 1].toInt() shl 14) or (b[o + 2].toInt() shl 7) or b[o + 3].toInt()

    @Test fun id3FramesParseBack() {
        val t = Id3Writer.build(tags, listOf(Id3Writer.Chap("One", 0, 1000), Id3Writer.Chap("Two é", 1000, 5000)))
        assertEquals("ID3", String(t, 0, 3)); assertEquals(4, t[3].toInt())
        assertEquals(t.size - 10, unsync(t, 6))
        val frames = LinkedHashMap<String, ByteArray>(); val chaps = ArrayList<ByteArray>()
        var p = 10
        while (p < t.size) {
            val n = unsync(t, p + 4)
            val id = String(t, p, 4); val body = t.copyOfRange(p + 10, p + 10 + n)
            if (id == "CHAP") chaps += body else frames[id] = body
            p += 10 + n
        }
        assertEquals(t.size, p)
        fun txt(id: String) = String(frames.getValue(id), 1, frames.getValue(id).size - 1, Charsets.UTF_8)
        assertEquals("Title é", txt("TIT2")); assertEquals("Art", txt("TPE1")); assertEquals("Alb", txt("TALB"))
        assertEquals("Sci-Fi", txt("TCON")); assertEquals("2023", txt("TDRC")); assertEquals("Ryan", txt("TCOM"))
        assertEquals("2", txt("TRCK"))
        val apic = frames.getValue("APIC")
        assertTrue(String(apic, 1, 10) == "image/jpeg"); assertEquals(3, apic[12].toInt())
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5), apic.takeLast(5))
        val ctoc = frames.getValue("CTOC")
        assertEquals("toc", String(ctoc, 0, 3)); assertEquals(2, ctoc[5].toInt())
        assertEquals(2, chaps.size)
        val chap = chaps[0]
        val bb = ByteBuffer.wrap(chap)
        assertEquals("chp0", String(chap, 0, 4)); bb.position(5)
        assertEquals(0, bb.int); assertEquals(1000, bb.int)
        assertEquals("TIT2", String(chap, 5 + 16, 4))
    }

    @Test fun id3EmptyTagsStillValidHeader() {
        val t = Id3Writer.build(AudioTags())
        assertEquals(10, t.size)
    }

    @Test(expected = IllegalArgumentException::class) fun id3TooManyChaptersThrows() {
        Id3Writer.build(tags, List(256) { Id3Writer.Chap("c$it", it * 1000L, it * 1000L + 999) })
    }

    @Test fun wavInfoReplacedNotDuplicated() {
        val data = ByteArray(10)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + data.size)
            .put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(22050).putInt(44100).putShort(2)
            .putShort(16).put("data".toByteArray()).putInt(data.size).array()
        val f = tmp.newFile("b.wav").also { it.writeBytes(header + data) }
        WavInfoTags.append(f, tags)
        WavInfoTags.append(f, tags.copy(title = "Second"))
        val s = String(f.readBytes(), Charsets.ISO_8859_1)
        assertEquals(1, Regex("LIST").findAll(s).count())
        assertTrue(s.contains("Second") && !s.contains("Title"))
        assertEquals(f.length() - 8, ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).getInt(4).toLong())
    }
}
