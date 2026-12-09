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

/**
 * Builds small KF8 books in memory. The layout follows what real Calibre output looks like:
 * flow 0 = skeleton, its fragments' bytes, next skeleton ...; then the CSS flow. Fragment insert
 * positions are in assembled coordinates.
 */
private object TestKf8 {
    const val FILLER = " The quick brown fox jumps over the lazy dog again and again."

    class Fixture(
        val raw: ByteArray,
        val flows: List<IntRange>,
        val skeletons: List<Kf8Skeleton>,
        val fragments: List<Kf8Fragment>,
    )

    /** A file is a skeleton (must contain "</body>", fragments go there) and its fragment texts. */
    class FileSpec(val skeleton: String, val fragments: List<String>)

    private fun u32(o: ByteArrayOutputStream, v: Long) {
        o.write(((v shr 24) and 0xFF).toInt()); o.write(((v shr 16) and 0xFF).toInt())
        o.write(((v shr 8) and 0xFF).toInt()); o.write((v and 0xFF).toInt())
    }

    private fun setU32(b: ByteArray, off: Int, v: Long) {
        for (i in 0 until 4) b[off + i] = ((v shr (24 - 8 * i)) and 0xFF).toByte()
    }

    fun fwd(v: Long): ByteArray {
        val parts = ArrayList<Int>()
        var x = v
        do { parts.add(0, (x and 0x7F).toInt()); x = x shr 7 } while (x > 0)
        parts[parts.size - 1] = parts.last() or 0x80
        return ByteArray(parts.size) { parts[it].toByte() }
    }

    fun fixture(files: List<FileSpec>, css: String = "p { margin: 0 }"): Fixture {
        val flow0 = ByteArrayOutputStream()
        val skeletons = ArrayList<Kf8Skeleton>()
        val fragments = ArrayList<Kf8Fragment>()
        for (f in files) {
            val start = flow0.size()
            val skel = f.skeleton.toByteArray()
            flow0.write(skel)
            var rel = 0
            var at = start + f.skeleton.indexOf("</body>")
            for (frag in f.fragments) {
                val b = frag.toByteArray()
                flow0.write(b)
                fragments.add(Kf8Fragment(at.toLong(), rel, b.size))
                rel += b.size
                at += b.size
            }
            skeletons.add(Kf8Skeleton(start, skel.size, f.fragments.size))
        }
        val end0 = flow0.size()
        val cssBytes = css.toByteArray()
        flow0.write(cssBytes)
        return Fixture(flow0.toByteArray(), listOf(0 until end0, end0 until end0 + cssBytes.size), skeletons, fragments)
    }

    private fun indxHeader(headerLen: Int, idxt: Int, entries: Int, indexRecords: Int, cncx: Int): ByteArray {
        val h = ByteArray(headerLen)
        "INDX".forEachIndexed { i, c -> h[i] = c.code.toByte() }
        setU32(h, 4, headerLen.toLong()); setU32(h, 20, idxt.toLong()); setU32(h, 24, entries.toLong())
        setU32(h, 28, 65001); setU32(h, 36, entries.toLong()); setU32(h, 52, cncx.toLong())
        return h
    }

    class Entry(val name: String, val control: Int, val values: List<Long>)

    /** header record, one data record and (if [cncx] is not null) one CNCX record. */
    fun index(tagx: List<IntArray>, entries: List<Entry>, cncx: ByteArray? = null): List<ByteArray> {
        val t = ByteArrayOutputStream()
        t.write("TAGX".toByteArray()); u32(t, 12L + tagx.size * 4); u32(t, 1)
        tagx.forEach { r -> r.forEach { t.write(it) } }
        val header = indxHeader(192, 0, 1, 1, if (cncx == null) 0 else 1) + t.toByteArray()
        val body = ByteArrayOutputStream()
        body.write(ByteArray(192))
        val offs = ArrayList<Int>()
        for (e in entries) {
            offs.add(body.size())
            body.write(e.name.length); body.write(e.name.toByteArray())
            body.write(e.control)
            e.values.forEach { body.write(fwd(it)) }
        }
        val idxtAt = body.size()
        body.write("IDXT".toByteArray())
        offs.forEach { body.write(it shr 8); body.write(it and 0xFF) }
        val data = body.toByteArray()
        indxHeader(192, idxtAt, entries.size, 1, 0).copyInto(data, 0, 0, 192)
        return listOfNotNull(header, data, cncx)
    }

    private val SKEL_TAGX = listOf(intArrayOf(1, 1, 3, 0), intArrayOf(6, 2, 12, 0), intArrayOf(0, 0, 0, 1))
    private val FRAG_TAGX = listOf(
        intArrayOf(2, 1, 1, 0), intArrayOf(3, 1, 2, 0), intArrayOf(4, 1, 4, 0), intArrayOf(6, 2, 8, 0),
        intArrayOf(0, 0, 0, 1),
    )
    private val NCX_TAGX = listOf(
        intArrayOf(1, 1, 1, 0), intArrayOf(2, 1, 2, 0), intArrayOf(3, 1, 4, 0), intArrayOf(4, 1, 8, 0),
        intArrayOf(21, 1, 16, 0), intArrayOf(22, 1, 32, 0), intArrayOf(23, 1, 64, 0), intArrayOf(6, 2, 128, 0),
        intArrayOf(0, 0, 0, 1),
    )

    fun skeletonIndex(fx: Fixture): List<ByteArray> = index(
        SKEL_TAGX,
        fx.skeletons.mapIndexed { i, s ->
            Entry("SKEL%010d".format(i), 0x05, listOf(s.fragmentCount.toLong(), s.start.toLong(), s.length.toLong()))
        },
    )

    fun fragmentIndex(fx: Fixture): List<ByteArray> {
        var file = -1
        var consumed = 0
        val entries = fx.fragments.mapIndexed { i, f ->
            while (file < 0 || consumed >= fx.skeletons[file].fragmentCount) { file++; consumed = 0 }
            val e = Entry("%010d".format(f.insertPos), 0x0F, listOf(0L, file.toLong(), consumed.toLong(), f.start.toLong(), f.length.toLong()))
            consumed++
            e
        }
        return index(FRAG_TAGX, entries, fwd(3) + "x".repeat(3).toByteArray())
    }

    class Toc(val label: String, val depth: Int, val fid: Long, val off: Long)

    fun ncxIndex(toc: List<Toc>): List<ByteArray> {
        val cncx = ByteArrayOutputStream()
        val entries = toc.mapIndexed { i, t ->
            val at = cncx.size()
            val b = t.label.toByteArray()
            cncx.write(fwd(b.size.toLong())); cncx.write(b)
            Entry("%02d".format(i), 0x8D, listOf(0L, at.toLong(), t.depth.toLong(), t.fid, t.off))
        }
        return index(NCX_TAGX, entries, cncx.toByteArray())
    }

    fun fdst(flows: List<IntRange>): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("FDST".toByteArray()); u32(o, 12); u32(o, flows.size.toLong())
        flows.forEach { u32(o, it.first.toLong()); u32(o, it.last + 1L) }
        return o.toByteArray()
    }

    /** Record 0 for a header (version 8, or 6 for the MOBI6 half) with indices as given (-1 = absent). */
    fun record0(
        textLen: Int,
        textRecords: Int,
        version: Int,
        encryption: Int = 0,
        firstImage: Int = -1,
        fdst: Int = -1,
        fdstCount: Int = 0,
        frag: Int = -1,
        skel: Int = -1,
        ncx: Int = -1,
        title: String = "KF8 Test",
        exth121: Int? = null,
        coverOffset: Int? = null,
    ): ByteArray {
        val exth = ArrayList<Pair<Int, ByteArray>>()
        exth.add(100 to "Test Author".toByteArray())
        exth.add(503 to title.toByteArray())
        exth.add(524 to "en".toByteArray())
        fun int(v: Int) = ByteArrayOutputStream().also { u32(it, v.toLong()) }.toByteArray()
        coverOffset?.let { exth.add(201 to int(it)) }
        exth121?.let { exth.add(121 to int(it)) }
        val hl = 264
        val head = ByteArray(16 + hl)
        head[1] = 1 // no compression
        head[13] = encryption.toByte()
        setU32(head, 4, textLen.toLong()); head[9] = textRecords.toByte(); head[10] = 0x10
        "MOBI".forEachIndexed { i, c -> head[16 + i] = c.code.toByte() }
        setU32(head, 20, hl.toLong()); setU32(head, 24, 2); setU32(head, 28, 65001); setU32(head, 36, version.toLong())
        fun idx(o: Int, v: Int) = setU32(head, o, if (v < 0) 0xFFFFFFFFL else v.toLong())
        idx(108, firstImage); idx(112, -1); setU32(head, 128, 0x40)
        idx(192, fdst); setU32(head, 196, fdstCount.toLong()); setU32(head, 240, 0)
        idx(244, ncx); idx(248, frag); idx(252, skel); idx(260, -1)
        val out = ByteArrayOutputStream()
        out.write(head)
        val body = ByteArrayOutputStream()
        exth.forEach { (t, d) -> u32(body, t.toLong()); u32(body, d.size + 8L); body.write(d) }
        out.write("EXTH".toByteArray()); u32(out, 12L + body.size()); u32(out, exth.size.toLong())
        out.write(body.toByteArray())
        while (out.size() % 4 != 0) out.write(0)
        return out.toByteArray() + ByteArray(4)
    }

    /** The records of a KF8 half (record 0 first); every index in its header is relative to record 0. */
    fun kf8Records(
        fx: Fixture,
        toc: List<Toc>,
        images: List<ByteArray>,
        encryption: Int = 0,
        coverOffset: Int? = null,
        firstImageOverride: Int? = null,
        exth121: Int? = null,
    ): List<ByteArray> {
        val text = fx.raw
        val chunks = text.toList().chunked(4096).map { it.toByteArray() }
        var next = 1 + chunks.size
        val fdstAt = next++
        val frag = fragmentIndex(fx)
        val fragAt = next; next += frag.size
        val skel = skeletonIndex(fx)
        val skelAt = next; next += skel.size
        val ncx = ncxIndex(toc)
        val ncxAt = next; next += ncx.size
        val firstImage = firstImageOverride ?: next
        val r0 = record0(
            text.size, chunks.size, 8, encryption, if (images.isEmpty() && firstImageOverride == null) -1 else firstImage,
            fdstAt, fx.flows.size, fragAt, skelAt, ncxAt, exth121 = exth121, coverOffset = coverOffset,
        )
        return listOf(r0) + chunks + listOf(fdst(fx.flows)) + frag + skel + ncx + images
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Kf8ParserTest {
    @get:Rule val tmp = TemporaryFolder()

    private val F = TestKf8.FILLER
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)
    private val png2 = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 9, 9, 9)

    private fun skeleton(title: String) =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>$title</title>" +
            "<link rel=\"stylesheet\" href=\"kindle:flow:0001?mime=text/css\"/></head><body aid=\"0\"></body></html>"

    /**
     * File 0: a footnote link (fid 3), a link into the middle of file 1 (fid 2, off = distance to the
     * second paragraph), an inline image and a cover image. File 1 has two fragments. File 2 is the notes.
     */
    private fun files(): List<TestKf8.FileSpec> {
        val frag2a = "<p>Second chapter, first fragment.$F</p>"
        val frag2b = "<p id=\"mid\">Second chapter, second fragment.$F</p>"
        return listOf(
            TestKf8.FileSpec(
                skeleton("One"),
                listOf(
                    "<h1>Chapter One</h1><p>Hello there<a href=\"kindle:pos:fid:0003:off:0000000000\">1</a> and on.$F</p>" +
                        "<p><img src=\"kindle:embed:0002?mime=image/png\" alt=\"pic\"/></p>" +
                        "<p><a href=\"kindle:pos:fid:0002:off:0000000000\">go</a> and a <i>slanted</i> word.$F</p>",
                ),
            ),
            TestKf8.FileSpec(skeleton("Two"), listOf(frag2a, frag2b)),
            TestKf8.FileSpec(skeleton("Notes"), listOf("<p>1. This is the text of the footnote itself, long enough.$F</p>")),
        )
    }

    private val toc = listOf(
        TestKf8.Toc("Alpha", 0, 0, 0),
        TestKf8.Toc("Beta", 0, 1, 0),
        TestKf8.Toc("Beta two", 1, 2, 0),
        TestKf8.Toc("Notes page", 0, 3, 0),
    )

    private fun parse(bytes: ByteArray): EpubBook {
        val f = File(tmp.root, "book${System.nanoTime()}.azw3").apply { writeBytes(bytes) }
        return MobiParser(ApplicationProvider.getApplicationContext()).parse(f, f.name)
    }

    private fun assertNoMarkup(book: EpubBook) {
        book.chapters.forEach { c ->
            assertFalse("markup in ${c.title}: ${c.content}", c.content.contains('<') || c.content.contains('>'))
            assertFalse(c.content.contains("kindle:") || c.content.contains("aid="))
        }
    }

    private fun azw3(images: List<ByteArray> = listOf(png2, png), cover: Int? = 0, encryption: Int = 0): ByteArray =
        TestMobiCodecs.pdb(TestKf8.kf8Records(TestKf8.fixture(files()), toc, images, encryption, cover))

    /** Record index (within a KF8 half) of the skeleton index header. */
    private fun skeletonHeaderAt(): Int {
        val fx = TestKf8.fixture(files())
        return 1 + (fx.raw.size + 4095) / 4096 + 1 + 3
    }

    private fun corrupt(records: MutableList<ByteArray>, at: Int) {
        assertEquals("INDX", String(records[at], 0, 4, Charsets.ISO_8859_1))
        records[at] = records[at].copyOf().also { it[0] = 'X'.code.toByte() }
    }

    /** MOBI6 half (one chapter of text "OLD HALF"), BOUNDARY, then the KF8 half. Images live in the MOBI6 half. */
    private fun combo(corruptSkeleton: Boolean = false, kf8Encryption: Int = 0): ByteArray {
        val old = ("<html><body><p>OLD HALF of the combo file.$F</p></body></html>").toByteArray()
        val r0 = TestKf8.record0(old.size, 1, 6, firstImage = 2, exth121 = 5, coverOffset = 0)
        val fx = TestKf8.fixture(files())
        // the KF8 half has no images of its own; its first-image field points at an index record
        val kf8 = TestKf8.kf8Records(fx, toc, emptyList(), kf8Encryption, 0, firstImageOverride = 5).toMutableList()
        if (corruptSkeleton) corrupt(kf8, skeletonHeaderAt())
        return TestMobiCodecs.pdb(listOf(r0, old, png2, png, "BOUNDARY".toByteArray()) + kf8)
    }

    @Test
    fun `an azw3 is assembled into chapters with toc titles`() {
        val book = parse(azw3())
        assertEquals("KF8 Test", book.title)
        assertEquals("Test Author", book.author)
        assertEquals(3, book.chapters.size)
        assertTrue(book.chapters[0].content.contains("Hello there"))
        assertTrue(book.chapters[1].content.contains("first fragment"))
        assertTrue("both fragments in file two", book.chapters[1].content.contains("second fragment"))
        assertEquals(listOf("Alpha", "Beta", "Notes page"), book.chapters.map { it.tocTitle })
        assertTrue(book.toc.any { it.title == "Beta two" && it.depth == 1 })
        assertNoMarkup(book)
    }

    @Test
    fun `kindle pos footnote link becomes a footnote`() {
        val notes = parse(azw3()).chapters[0].formatting?.notes.orEmpty()
        assertEquals(1, notes.size)
        assertTrue(notes[0].text, notes[0].text.contains("text of the footnote itself"))
    }

    @Test
    fun `kindle embed images are resolved and the cover is not repeated`() {
        // resource 1 = png2 (cover, offset 0), resource 2 = png (inline)
        val book = parse(azw3())
        assertArrayEquals(png2, book.coverImage)
        val imgs = book.chapters[0].formatting?.images.orEmpty()
        assertEquals(listOf("images/00002.png"), imgs.map { it.path })
        assertArrayEquals(png, book.images.getValue("images/00002.png"))
    }

    @Test
    fun `a CRES wrapped image is unwrapped`() {
        val cres = "CRES".toByteArray() + ByteArray(8) + png
        val book = parse(azw3(images = listOf(png2, cres)))
        assertArrayEquals(png, book.images.getValue("images/00002.png"))
    }

    @Test
    fun `converter rewrites pos flow and embed links and inserts anchors`() {
        val fx = TestKf8.fixture(files())
        val ncx = listOf(
            MobiNcxEntry("Beta two", 1, null, null, null, null, null, 2L to 0L),
            MobiNcxEntry("Beta", 0, null, null, null, null, null, 1L to 0L),
        )
        val v = Kf8Converter.convert(fx.raw, Charsets.UTF_8, fx.flows, fx.skeletons, fx.fragments, ncx, null) { n ->
            if (n == 2) png else null
        }
        assertEquals(3, v.parts.size)
        val p0 = String(v.parts[0])
        assertFalse(p0, p0.contains("kindle:"))
        assertTrue(p0, p0.contains("href=\"part0003.html#kp"))
        assertTrue(p0, p0.contains("href=\"part0002.html#kp"))
        assertTrue(p0, p0.contains("src=\"images/00002.png\""))
        assertTrue(p0, p0.contains("href=\"styles/flow1.css\""))
        assertFalse("xml declaration dropped", p0.contains("<?xml"))
        val p1 = String(v.parts[1])
        assertTrue(p1.indexOf("first fragment") < p1.indexOf("second fragment"))
        assertTrue(p1.endsWith("</body></html>"))
        assertEquals("part0002.html", v.toc[1].href)
        assertTrue(v.toc[0].href, v.toc[0].href.startsWith("part0002.html#kp"))
        assertEquals("p { margin: 0 }", String(v.styles.getValue("styles/flow1.css")))
    }

    @Test
    fun `a fragment inserted before an earlier one is still placed`() {
        val skel = "<html><body></body></html>"
        val raw = (skel + "<p>XX</p>" + "<p>YY</p>").toByteArray()
        val bodyAt = skel.indexOf("</body>").toLong()
        val sk = listOf(Kf8Skeleton(0, skel.length, 2))
        val fr = listOf(Kf8Fragment(bodyAt, 0, 9), Kf8Fragment(bodyAt, 9, 9))
        val v = Kf8Converter.convert(raw, Charsets.UTF_8, listOf(raw.indices), sk, fr, emptyList(), null) { null }
        assertTrue(String(v.parts[0]), String(v.parts[0]).contains("<body><p>YY</p><p>XX</p></body>"))
    }

    @Test
    fun `a combo file uses the kf8 half and its shared images`() {
        val book = parse(combo())
        assertEquals(3, book.chapters.size)
        assertFalse(book.chapters.any { it.content.contains("OLD HALF") })
        assertEquals(listOf("Alpha", "Beta", "Notes page"), book.chapters.map { it.tocTitle })
        assertArrayEquals(png2, book.coverImage)
        assertEquals(listOf("images/00002.png"), book.chapters[0].formatting?.images.orEmpty().map { it.path })
        assertNoMarkup(book)
    }

    @Test
    fun `a combo falls back to mobi6 when the kf8 index is corrupted`() {
        val book = parse(combo(corruptSkeleton = true))
        assertEquals(1, book.chapters.size)
        assertTrue(book.chapters[0].content.contains("OLD HALF"))
    }

    @Test
    fun `a pure kf8 with a corrupted index is reported as damaged`() {
        val records = TestKf8.kf8Records(TestKf8.fixture(files()), toc, listOf(png2, png), 0, 0).toMutableList()
        corrupt(records, skeletonHeaderAt())
        try {
            parse(TestMobiCodecs.pdb(records))
            fail("expected damaged")
        } catch (e: MobiParseException) {
            assertEquals(MobiParseException.DAMAGED, e.userMessage)
        }
    }

    @Test
    fun `drm in either half is refused`() {
        try {
            parse(azw3(encryption = 2))
            fail("expected drm")
        } catch (e: MobiParseException) {
            assertEquals(MobiParseException.DRM, e.userMessage)
        }
        try {
            parse(combo(kf8Encryption = 2))
            fail("expected drm")
        } catch (e: MobiParseException) {
            assertEquals(MobiParseException.DRM, e.userMessage)
        }
    }

    @Test
    fun `flow table and index decoding reject garbage`() {
        assertNull(runCatching { Kf8Converter.flows(ByteArray(12), 10) }.getOrNull())
        assertNotNull(runCatching { Kf8Converter.flows(TestKf8.fdst(listOf(0 until 5, 5 until 10)), 10) }.getOrNull())
        assertNull(runCatching { Kf8Converter.flows(TestKf8.fdst(listOf(0 until 50)), 10) }.getOrNull())
    }
}
