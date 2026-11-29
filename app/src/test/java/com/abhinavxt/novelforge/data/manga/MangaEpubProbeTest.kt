package com.abhinavxt.novelforge.data.manga

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.epub.EpubParser
import com.abhinavxt.novelforge.data.epub.LocalBookArchive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MangaEpubProbeTest {

    private class Doc(val file: String, val body: String)

    private fun page(body: String) =
        """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>x</title></head><body>$body</body></html>"""

    private fun imgDoc(file: String, image: String, text: String = "") =
        Doc(file, page("""$text<img src="$image" alt=""/>"""))

    private fun svgDoc(file: String, image: String) = Doc(
        file,
        page("""<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 10 10"><image width="10" height="10" xlink:href="$image"/></svg>""")
    )

    /** Builds an EPUB under OEBPS/; images are fake bytes, which is all the probe may need. */
    private fun build(
        docs: List<Doc>,
        images: List<String>,
        metaExtra: String = "",
        spineAttrs: String = "",
        nav: String? = null,
        ncx: String? = null,
        opfTransform: (String) -> String = { it },
        manifestOrder: List<Doc> = docs
    ): ZipFile {
        val items = manifestOrder.joinToString("") { """<item id="${idOf(it)}" href="${it.file}" media-type="application/xhtml+xml"/>""" } +
            images.joinToString("") { """<item id="img${it.hashCode().toUInt()}" href="$it" media-type="image/png"/>""" } +
            (if (nav != null) """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""" else "") +
            (if (ncx != null) """<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""" else "")
        val spine = docs.joinToString("") { """<itemref idref="${idOf(it)}"/>""" }
        val tocAttr = if (ncx != null) """ toc="ncx"""" else ""
        val opf = """<?xml version="1.0"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
<dc:title>Comic Title</dc:title><dc:creator>Artist</dc:creator><dc:language>ja</dc:language>$metaExtra</metadata>
<manifest>$items</manifest><spine$tocAttr $spineAttrs>$spine</spine></package>"""
        val file = File.createTempFile("probe", ".epub").also { it.deleteOnExit() }
        ZipOutputStream(file.outputStream()).use { z ->
            fun put(n: String, b: ByteArray) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
            put("mimetype", "application/epub+zip".toByteArray())
            put("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
            put("OEBPS/content.opf", opfTransform(opf).toByteArray())
            docs.forEach { put("OEBPS/${it.file}", it.body.toByteArray()) }
            images.forEach { put("OEBPS/$it", byteArrayOf(1, 2, 3)) }
            nav?.let { put("OEBPS/nav.xhtml", it.toByteArray()) }
            ncx?.let { put("OEBPS/toc.ncx", it.toByteArray()) }
        }
        return ZipFile(file)
    }

    private fun idOf(d: Doc) = "d" + d.file.hashCode().toUInt()

    private fun comicDocs(n: Int) = (1..n).map { imgDoc("Text/p$it.xhtml", "../Images/$it.png") }
    private fun comicImages(n: Int) = (1..n).map { "Images/$it.png" }
    private fun pages(r: MangaEpubProbe.Result) = r.chapters.flatMap { it.paths }

    @Test
    fun `fixed layout is a comic with short captions, pages in spine order`() {
        val docs = listOf(
            imgDoc("Text/c.xhtml", "../Images/z-last.png", "Short caption one"),
            imgDoc("Text/a.xhtml", "../Images/a-first.png", "Short caption two"),
            imgDoc("Text/b.xhtml", "../Images/m-mid.png", "Short caption three")
        )
        val zip = build(
            docs, listOf("Images/z-last.png", "Images/a-first.png", "Images/m-mid.png"),
            metaExtra = """<meta property="rendition:layout">pre-paginated</meta>""",
            manifestOrder = docs.reversed()
        )
        val r = MangaEpubProbe.probe(zip)
        assertNotNull(r)
        assertEquals(listOf("OEBPS/Images/z-last.png", "OEBPS/Images/a-first.png", "OEBPS/Images/m-mid.png"), pages(r!!))
        assertEquals("Comic Title", r.title)
        assertEquals("Artist", r.author)
        assertEquals("ja", r.language)
        assertFalse(r.rightToLeft)
        assertNull(r.readerMode)
        assertEquals(1, r.chapters.size)
    }

    @Test
    fun `image-only spine with img and svg image is a comic`() {
        val docs = listOf(
            svgDoc("Text/cover.xhtml", "../Images/0.png"),
            imgDoc("Text/p1.xhtml", "../Images/1.png"),
            imgDoc("Text/p2.xhtml", "../Images/2.png"),
            svgDoc("Text/p3.xhtml", "../Images/3.png")
        )
        val r = MangaEpubProbe.probe(build(docs, (0..3).map { "Images/$it.png" }))!!
        assertEquals((0..3).map { "OEBPS/Images/$it.png" }, pages(r))
    }

    @Test
    fun `percent-encoded image hrefs resolve`() {
        val docs = listOf(imgDoc("Text/p1.xhtml", "../Images/page%201.png"), imgDoc("Text/p2.xhtml", "../Images/page%202.png"))
        val r = MangaEpubProbe.probe(build(docs, listOf("Images/page 1.png", "Images/page 2.png")))!!
        assertEquals(listOf("OEBPS/Images/page 1.png", "OEBPS/Images/page 2.png"), pages(r))
    }

    @Test
    fun `illustrated text book stays text and its text is unchanged`() {
        val para = "The knight rode across the windswept moor, thinking of home and of the long road still ahead of him."
        val docs = (1..6).map { i ->
            Doc("Text/ch$i.xhtml", page("<h1>Chapter $i</h1><p>$para $i</p><p>$para again</p><img src=\"../Images/$i.png\" alt=\"\"/><p>$para end</p>"))
        }
        val zip = build(docs, comicImages(6))
        assertNull(MangaEpubProbe.probe(zip))

        // The text path is untouched: parsing gives exactly the text these documents hold.
        val bytes = File(zip.name).readBytes()
        val book = EpubParser(ApplicationProvider.getApplicationContext()).parseEpub(ByteArrayInputStream(bytes))!!
        val expected = (1..6).map { i -> "$para $i\n$para again\n$para end" }
        assertEquals(expected, book.chapters.map { it.content })
        assertEquals(LocalBookArchive.fingerprint(expected), LocalBookArchive.fingerprint(book.chapters.map { it.content }))
    }

    @Test
    fun `mostly picture pages with a lot of text overall stays text`() {
        val long = "Words ".repeat(500)
        val docs = comicDocs(9) + Doc("Text/afterword.xhtml", page("<p>$long</p>"))
        assertNull(MangaEpubProbe.probe(build(docs, comicImages(9))))
    }

    @Test
    fun `fewer than 80 percent picture pages stays text`() {
        val docs = comicDocs(7) + (1..3).map { Doc("Text/t$it.xhtml", page("<p>Some prose of a decent length that exceeds the page threshold.</p>")) }
        assertNull(MangaEpubProbe.probe(build(docs, comicImages(7))))
    }

    @Test
    fun `exactly 80 percent picture pages is a comic`() {
        val docs = comicDocs(8) + (1..2).map { Doc("Text/t$it.xhtml", page("<p>Credits and copyright notice page, over forty chars.</p>")) }
        val r = MangaEpubProbe.probe(build(docs, comicImages(8)))
        assertNotNull(r)
        assertEquals(8, pages(r!!).size)
    }

    @Test
    fun `two images on a page is not an image-only page`() {
        val docs = (1..5).map { Doc("Text/p$it.xhtml", page("""<img src="../Images/${it}a.png"/><img src="../Images/${it}b.png"/>""")) }
        assertNull(MangaEpubProbe.probe(build(docs, (1..5).flatMap { listOf("Images/${it}a.png", "Images/${it}b.png") })))
    }

    @Test
    fun `rtl page progression sets the reader mode`() {
        val r = MangaEpubProbe.probe(build(comicDocs(3), comicImages(3), spineAttrs = """page-progression-direction="rtl""""))!!
        assertTrue(r.rightToLeft)
        assertEquals("PAGED_RTL", r.readerMode)
    }

    @Test
    fun `nav document gives chapters and a leading chapter for earlier pages`() {
        val nav = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body>
<nav epub:type="toc"><ol><li><a href="Text/p2.xhtml">One</a></li><li><a href="Text/p4.xhtml#x">Two</a><ol><li><a href="Text/p5.xhtml">Nested</a></li></ol></li></ol></nav></body></html>"""
        val r = MangaEpubProbe.probe(build(comicDocs(5), comicImages(5), nav = nav))!!
        assertEquals(listOf("Start", "One", "Two"), r.chapters.map { it.title })
        assertEquals(listOf(1, 2, 2), r.chapters.map { it.paths.size })
        assertEquals((1..5).map { "OEBPS/Images/$it.png" }, pages(r))
    }

    @Test
    fun `ncx gives chapters when there is no nav`() {
        val ncx = """<?xml version="1.0"?><ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap>
<navPoint id="a"><navLabel><text>Start here</text></navLabel><content src="Text/p1.xhtml"/></navPoint>
<navPoint id="b"><navLabel><text>Second</text></navLabel><content src="Text/p3.xhtml"/></navPoint></navMap></ncx>"""
        val r = MangaEpubProbe.probe(build(comicDocs(4), comicImages(4), ncx = ncx))!!
        assertEquals(listOf("Start here", "Second"), r.chapters.map { it.title })
        assertEquals(listOf(2, 2), r.chapters.map { it.paths.size })
    }

    @Test
    fun `no contents gives one chapter`() {
        val r = MangaEpubProbe.probe(build(comicDocs(3), comicImages(3)))!!
        assertEquals(1, r.chapters.size)
        assertEquals(3, r.chapters[0].paths.size)
    }

    @Test
    fun `cover image from the package is used when it is a page`() {
        val docs = comicDocs(3)
        val zip = build(
            docs, comicImages(3),
            opfTransform = { it.replace("""href="Images/2.png" media-type="image/png"""", """href="Images/2.png" media-type="image/png" properties="cover-image"""") }
        )
        assertEquals("OEBPS/Images/2.png", MangaEpubProbe.probe(zip)!!.coverPath)
    }

    @Test
    fun `an OPF with a doctype is refused`() {
        val zip = build(comicDocs(3), comicImages(3), opfTransform = {
            it.replace("<package", """<!DOCTYPE package [<!ENTITY x "y">]><package""")
        })
        assertNull(MangaEpubProbe.probe(zip))
    }

    @Test
    fun `not an epub at all returns null`() {
        val f = File.createTempFile("notepub", ".zip").also { it.deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { it.putNextEntry(ZipEntry("a.txt")); it.write(1); it.closeEntry() }
        assertNull(MangaEpubProbe.probe(ZipFile(f)))
    }

    @Test
    fun `fixed layout picture book with real text per page is not a comic`() {
        val text = "Once upon a time a small fox walked through the forest and met a friendly owl."
        val docs = (1..6).map { Doc("Text/p$it.xhtml", page("""<p>$text</p><img src="../Images/$it.png" alt=""/>""")) }
        val zip = build(docs, comicImages(6), metaExtra = """<meta property="rendition:layout">pre-paginated</meta>""")
        assertNull(MangaEpubProbe.probe(zip))
    }

    @Test
    fun `fixed layout with half the pages image-only is a comic`() {
        val text = "Once upon a time a small fox walked through the forest and met a friendly owl."
        val docs = comicDocs(3) + (4..6).map { Doc("Text/p$it.xhtml", page("""<p>$text</p><img src="../Images/$it.png" alt=""/>""")) }
        val zip = build(docs, comicImages(6), metaExtra = """<meta property="rendition:layout">pre-paginated</meta>""")
        assertNotNull(MangaEpubProbe.probe(zip))
    }

    @Test
    fun `long flowable text book bails out early and returns null`() {
        val long = "Words ".repeat(600)
        val docs = (1..50).map { Doc("Text/c$it.xhtml", page("<p>$long</p>")) }
        assertNull(MangaEpubProbe.probe(build(docs, emptyList())))
    }

    @Test
    fun `isComic rule`() {
        assertTrue(MangaEpubProbe.isComic(true, 5, 10, 99999))
        assertFalse(MangaEpubProbe.isComic(true, 4, 10, 0))
        assertTrue(MangaEpubProbe.isComic(false, 8, 10, 100))
        assertFalse(MangaEpubProbe.isComic(false, 8, 10, 2000))
        assertFalse(MangaEpubProbe.isComic(false, 7, 10, 0))
        assertFalse(MangaEpubProbe.isComic(false, 0, 0, 0))
    }
}
