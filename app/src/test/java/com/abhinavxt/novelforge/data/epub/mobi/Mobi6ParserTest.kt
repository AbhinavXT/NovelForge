package com.abhinavxt.novelforge.data.epub.mobi

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.epub.EpubBook
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Builds small MOBI6 files in memory from the format description. */
private object TestMobi6 {
    class Ncx(val label: String, val depth: Int, val pos: Int)

    private fun u32(o: ByteArrayOutputStream, v: Long) {
        o.write(((v shr 24) and 0xFF).toInt()); o.write(((v shr 16) and 0xFF).toInt())
        o.write(((v shr 8) and 0xFF).toInt()); o.write((v and 0xFF).toInt())
    }

    private fun setU32(b: ByteArray, off: Int, v: Long) {
        for (i in 0 until 4) b[off + i] = ((v shr (24 - 8 * i)) and 0xFF).toByte()
    }

    private fun fwd(v: Long): ByteArray {
        val parts = ArrayList<Int>()
        var x = v
        do { parts.add(0, (x and 0x7F).toInt()); x = x shr 7 } while (x > 0)
        parts[parts.size - 1] = parts.last() or 0x80
        return ByteArray(parts.size) { parts[it].toByte() }
    }

    private fun indx(headerLen: Int, idxt: Int, count: Int, indexRecords: Int, cncx: Int): ByteArray {
        val h = ByteArray(headerLen)
        "INDX".forEachIndexed { i, c -> h[i] = c.code.toByte() }
        setU32(h, 4, headerLen.toLong()); setU32(h, 20, idxt.toLong()); setU32(h, 24, count.toLong())
        setU32(h, 28, 65001); setU32(h, 36, count.toLong()); setU32(h, 52, cncx.toLong())
        return h
    }

    /** NCX index: header record, one data record, one CNCX record. Tags 1 filepos, 3 label, 4 depth. */
    private fun ncxRecords(ncx: List<Ncx>): List<ByteArray> {
        val tagx = listOf(
            intArrayOf(1, 1, 0x01, 0), intArrayOf(2, 1, 0x02, 0), intArrayOf(3, 1, 0x04, 0),
            intArrayOf(4, 1, 0x08, 0), intArrayOf(0, 0, 0, 1),
        )
        val t = ByteArrayOutputStream()
        t.write("TAGX".toByteArray()); u32(t, 12L + tagx.size * 4); u32(t, 1)
        tagx.forEach { r -> r.forEach { t.write(it) } }
        val header = indx(192, 0, 1, 1, 1) + t.toByteArray()

        val cncx = ByteArrayOutputStream()
        val labelOffsets = ncx.map { n ->
            val off = cncx.size()
            val b = n.label.toByteArray()
            cncx.write(fwd(b.size.toLong())); cncx.write(b)
            off
        }
        val body = ByteArrayOutputStream()
        body.write(ByteArray(192))
        val offs = ArrayList<Int>()
        ncx.forEachIndexed { i, n ->
            offs.add(body.size())
            val name = i.toString()
            body.write(name.length); body.write(name.toByteArray())
            body.write(0x0D)
            body.write(fwd(n.pos.toLong())); body.write(fwd(labelOffsets[i].toLong())); body.write(fwd(n.depth.toLong()))
        }
        val idxtAt = body.size()
        body.write("IDXT".toByteArray())
        offs.forEach { body.write(it shr 8); body.write(it and 0xFF) }
        val data = body.toByteArray()
        indx(192, idxtAt, ncx.size, 1, 0).copyInto(data, 0, 0, 192)
        return listOf(header, data, cncx.toByteArray())
    }

    /**
     * [text] is the raw text bytes. [images] become the records after the NCX; recindex n is images[n-1].
     * [coverOffset] is EXTH 201 (0-based into the images).
     */
    fun build(
        text: ByteArray,
        encoding: Long = 65001,
        ncx: List<Ncx> = emptyList(),
        images: List<ByteArray> = emptyList(),
        coverOffset: Int? = null,
        title: String = "Test Title",
        author: String = "Test Author",
    ): ByteArray {
        val chunks = text.toList().chunked(4096).map { it.toByteArray() }
        val textRecords = chunks.map { TestMobiCodecs.palmDocEncode(it) }
        val ncxRecs = if (ncx.isEmpty()) emptyList() else ncxRecords(ncx)
        val firstImage = 1 + textRecords.size + ncxRecs.size

        val exth = ArrayList<Pair<Int, ByteArray>>()
        exth.add(100 to author.toByteArray())
        exth.add(503 to title.toByteArray())
        coverOffset?.let { c -> exth.add(201 to ByteArrayOutputStream().also { u32(it, c.toLong()) }.toByteArray()) }

        val hl = 264
        val head = ByteArray(16 + hl)
        head[1] = 2
        setU32(head, 4, text.size.toLong()); head[9] = textRecords.size.toByte(); head[10] = 0x10
        "MOBI".forEachIndexed { i, c -> head[16 + i] = c.code.toByte() }
        setU32(head, 20, hl.toLong()); setU32(head, 24, 2); setU32(head, 28, encoding); setU32(head, 36, 6)
        setU32(head, 108, if (images.isEmpty()) 0xFFFFFFFFL else firstImage.toLong())
        setU32(head, 112, 0xFFFFFFFFL); setU32(head, 128, 0x40)
        setU32(head, 192, 0xFFFFFFFFL); setU32(head, 240, 0)
        setU32(head, 244, if (ncxRecs.isEmpty()) 0xFFFFFFFFL else (1 + textRecords.size).toLong())
        setU32(head, 248, 0xFFFFFFFFL); setU32(head, 252, 0xFFFFFFFFL); setU32(head, 260, 0xFFFFFFFFL)
        val out = ByteArrayOutputStream()
        out.write(head)
        val body = ByteArrayOutputStream()
        exth.forEach { (t, d) -> u32(body, t.toLong()); u32(body, d.size + 8L); body.write(d) }
        out.write("EXTH".toByteArray()); u32(out, 12L + body.size()); u32(out, exth.size.toLong())
        out.write(body.toByteArray())
        while (out.size() % 4 != 0) out.write(0)
        val nameBytes = title.toByteArray()
        val record0 = out.toByteArray() + nameBytes + ByteArray(4)
        setU32(record0, 84, out.size().toLong()); setU32(record0, 88, nameBytes.size.toLong())

        return TestMobiCodecs.pdb(listOf(record0) + textRecords + ncxRecs + images)
    }

    /** Text with `{N}` markers replaced by the 10-digit byte offset of the matching `<#N>` marker. */
    class Doc(template: String, private val charset: java.nio.charset.Charset = Charsets.UTF_8) {
        val bytes: ByteArray
        private val positions = HashMap<Int, Int>()

        init {
            // Pass 1: find marker offsets with the references at their final (fixed) width.
            var withRefs = template.replace(Regex("\\{(\\d+)}")) { "0".repeat(10) }
            val sb = StringBuilder()
            var i = 0
            val marker = Regex("<#(\\d+)>")
            for (m in marker.findAll(withRefs)) {
                sb.append(withRefs, i, m.range.first)
                positions[m.groupValues[1].toInt()] = sb.toString().toByteArray(charset).size
                i = m.range.last + 1
            }
            sb.append(withRefs, i, withRefs.length)
            // Pass 2: same text with real numbers.
            val noMarkers = template.replace(marker, "")
            bytes = noMarkers.replace(Regex("\\{(\\d+)}")) { "%010d".format(positions.getValue(it.groupValues[1].toInt())) }
                .toByteArray(charset)
        }

        fun pos(n: Int) = positions.getValue(n)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Mobi6ParserTest {
    @get:Rule val tmp = TemporaryFolder()

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)
    private val png2 = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 9, 9, 9)

    private fun parse(bytes: ByteArray): EpubBook {
        val f = File(tmp.root, "book${System.nanoTime()}.mobi").apply { writeBytes(bytes) }
        return MobiParser(ApplicationProvider.getApplicationContext()).parse(f, f.name)
    }

    private fun assertNoMarkup(book: EpubBook) {
        book.chapters.forEach { c ->
            assertFalse("markup in ${c.title}: ${c.content}", c.content.contains('<') || c.content.contains('>'))
            assertFalse(c.content.contains("&nbsp;") || c.content.contains("&amp;"))
            assertFalse(c.content.contains("filepos") || c.content.contains("recindex"))
        }
    }

    private val filler = " The quick brown fox jumps over the lazy dog again and again."

    private fun threeChapterTemplate(sep: String) =
        "<html><head><guide><reference type=\"toc\" filepos=\"0000000001\"/></guide></head><body>" +
            "<#1><h2>One</h2><p>First chapter text.$filler</p>$sep" +
            "<#2><h2>Two</h2><p>Second chapter text.$filler</p>$sep" +
            "<#3><h2>Three</h2><p>Third chapter text.$filler</p></body></html>"

    @Test
    fun `ncx entries become chapters with the contents titles`() {
        val doc = TestMobi6.Doc(threeChapterTemplate(""))
        val ncx = listOf(
            TestMobi6.Ncx("The Beginning", 0, doc.pos(1)),
            TestMobi6.Ncx("The Middle", 0, doc.pos(2)),
            TestMobi6.Ncx("The End", 0, doc.pos(3)),
        )
        val book = parse(TestMobi6.build(doc.bytes, ncx = ncx, title = "Tom & Jerry <1>", author = "A. Author"))
        assertEquals("Tom & Jerry <1>", book.title)
        assertEquals("A. Author", book.author)
        assertEquals(3, book.chapters.size)
        assertEquals(listOf("The Beginning", "The Middle", "The End"), book.chapters.map { it.displayTitle })
        assertTrue(book.chapters[1].content.contains("Second chapter text."))
        assertFalse(book.chapters[1].content.contains("Third chapter"))
        assertEquals(3, book.toc.size)
        assertNoMarkup(book)
    }

    @Test
    fun `without an ncx the book splits at page breaks`() {
        val doc = TestMobi6.Doc(threeChapterTemplate("<mbp:pagebreak/>"))
        val book = parse(TestMobi6.build(doc.bytes))
        assertEquals(3, book.chapters.size)
        assertTrue(book.chapters[0].content.contains("First chapter"))
        assertTrue(book.chapters[2].content.contains("Third chapter"))
        assertFalse(book.chapters[0].content.contains("Second chapter"))
        assertNoMarkup(book)
    }

    @Test
    fun `a filepos link to a note becomes a footnote`() {
        val doc = TestMobi6.Doc(
            "<html><head></head><body>" +
                "<p>He said hello<a filepos={1}>1</a> and left.$filler</p><mbp:pagebreak/>" +
                "<#1><p>1 This is the text of the footnote itself.</p><p>Closing words of the book.$filler</p></body></html>",
        )
        val book = parse(TestMobi6.build(doc.bytes))
        assertEquals(2, book.chapters.size)
        val notes = book.chapters[0].formatting?.notes.orEmpty()
        assertEquals(1, notes.size)
        assertTrue(notes[0].text, notes[0].text.contains("text of the footnote itself"))
        assertNoMarkup(book)
    }

    @Test
    fun `a recindex image shows up in the chapter formatting`() {
        val template = "<html><body><p>Before the picture.$filler</p><img recindex=\"00001\" hirecindex=\"00002\"/>" +
            "<p>After the picture.$filler</p></body></html>"
        val book = parse(TestMobi6.build(TestMobi6.Doc(template).bytes, images = listOf(png)))
        val images = book.chapters.single().formatting?.images.orEmpty()
        assertEquals(1, images.size)
        assertEquals("images/00001.png", images[0].path)
        assertArrayEquals(png, book.images.getValue("images/00001.png"))
        assertNoMarkup(book)
    }

    @Test
    fun `the cover is set and not repeated inline`() {
        // image 1 is the cover (EXTH offset 0) and is also used inline; image 2 is a plain figure
        val template = "<html><body><img recindex=\"1\"/><p>Text with a cover picture.$filler</p>" +
            "<img recindex=\"2\"/><p>More text.$filler</p></body></html>"
        val book = parse(TestMobi6.build(TestMobi6.Doc(template).bytes, images = listOf(png, png2), coverOffset = 0))
        assertArrayEquals(png, book.coverImage)
        val paths = book.chapters.single().formatting?.images.orEmpty().map { it.path }
        assertEquals(listOf("images/00002.png"), paths)
    }

    @Test
    fun `cp1252 text is decoded`() {
        val template = "<html><body><p>Un café, “quoted” – déjà vu.$filler</p></body></html>"
        val cp1252 = charset("windows-1252")
        val book = parse(TestMobi6.build(TestMobi6.Doc(template, cp1252).bytes, encoding = 1252))
        val text = book.chapters.single().content
        assertTrue(text, text.contains("Un café, “quoted” – déjà vu."))
        assertNoMarkup(book)
    }

    @Test
    fun `drm and non mobi files give the shared messages`() {
        val doc = TestMobi6.Doc("<html><body><p>Some text.$filler</p></body></html>")
        assertNotNull(parse(TestMobi6.build(doc.bytes)).title)
        try {
            parse(ByteArray(200))
            fail()
        } catch (e: MobiParseException) {
            assertEquals(MobiParseException.NOT_MOBI, e.userMessage)
        }
    }
}
