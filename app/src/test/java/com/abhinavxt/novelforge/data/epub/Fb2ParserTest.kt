package com.abhinavxt.novelforge.data.epub

import android.app.Application
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Fb2ParserTest {

    private fun fb2(
        body: String,
        info: String = "<book-title>The Book</book-title>",
        extra: String = "",
        prolog: String = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
    ) = "$prolog<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\" " +
        "xmlns:l=\"http://www.w3.org/1999/xlink\"><description><title-info>$info</title-info></description>" +
        "$body$extra</FictionBook>"

    private fun parse(xml: String, name: String = "book.fb2") =
        Fb2Parser.parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)), name)

    @Test
    fun `metadata and flat sections become chapters`() {
        val book = parse(
            fb2(
                info = "<author><first-name>Ann</first-name><middle-name>B</middle-name><last-name>Lee</last-name></author>" +
                    "<book-title>Tides</book-title><lang>en</lang>" +
                    "<annotation><p>First line.</p><p>Second   line.</p></annotation>",
                body = "<body><section><title><p>One</p></title><p>Hello <emphasis>there</emphasis>.</p><empty-line/><p>Bye.</p></section>" +
                    "<section><title><p>Two</p></title><p>Again.</p></section></body>"
            )
        )
        assertEquals("Tides", book.title)
        assertEquals("Ann B Lee", book.author)
        assertEquals("en", book.language)
        assertEquals("First line.\n\nSecond line.", book.description)
        assertEquals(listOf("One", "Two"), book.chapters.map { it.title })
        assertEquals("Hello there.\n\nBye.", book.chapters[0].content)
        assertEquals(listOf(1, 2), book.chapters.map { it.order })
        assertFalse(book.chapters.any { it.content.contains('<') })
    }

    @Test
    fun `single wrapper section yields its children as chapters`() {
        val book = parse(
            fb2(
                body = "<body><section><title><p>Part</p></title>" +
                    "<section><title><p>A</p></title><p>a1</p></section>" +
                    "<section><title><p>B</p></title><p>b1</p></section></section></body>"
            )
        )
        assertEquals(listOf("A", "B"), book.chapters.map { it.title })
    }

    @Test
    fun `nested sections inside several top level sections are flattened in order`() {
        val book = parse(
            fb2(
                body = "<body><section><title><p>Ch1</p></title><p>intro</p>" +
                    "<section><title><p>Sub</p></title><p>deep</p></section><p>after</p></section>" +
                    "<section><p>untitled</p></section></body>"
            )
        )
        assertEquals(listOf("Ch1", "Chapter 2"), book.chapters.map { it.title })
        assertEquals("intro\n\nSub\n\ndeep\n\nafter", book.chapters[0].content)
    }

    @Test
    fun `poems cites and epigraphs become paragraphs and poem title does not rename the chapter`() {
        val book = parse(
            fb2(
                body = "<body><section><title><p>C</p></title><epigraph><p>Epi</p><text-author>Who</text-author></epigraph>" +
                    "<poem><title><p>PoemT</p></title><stanza><v>l1</v><v>l2</v></stanza></poem>" +
                    "<cite><p>Quote</p></cite><subtitle>Sub</subtitle></section></body>"
            )
        )
        assertEquals("C", book.chapters[0].title)
        assertEquals("Epi\n\nWho\n\nPoemT\n\nl1\n\nl2\n\nQuote\n\nSub", book.chapters[0].content)
    }

    @Test
    fun `notes body becomes a final Notes chapter`() {
        val book = parse(
            fb2(
                body = "<body><section><title><p>C</p></title><p>Text<a l:href=\"#n1\" type=\"note\">[1]</a>.</p></section></body>" +
                    "<body name=\"notes\"><section id=\"n1\"><title><p>1</p></title><p>The note.</p></section></body>"
            )
        )
        assertEquals(listOf("C", "Notes"), book.chapters.map { it.title })
        assertEquals("Text[1].", book.chapters[0].content)
        assertEquals("1 The note.", book.chapters[1].content)
    }

    @Test
    fun `windows-1251 declared encoding is honoured`() {
        val xml = fb2(
            prolog = "<?xml version=\"1.0\" encoding=\"windows-1251\"?>",
            info = "<book-title>Привет</book-title>",
            body = "<body><section><p>Мир</p></section></body>"
        )
        val book = Fb2Parser.parse(ByteArrayInputStream(xml.toByteArray(charset("windows-1251"))), "x.fb2")
        assertEquals("Привет", book.title)
        assertEquals("Мир", book.chapters[0].content)
    }

    @Test
    fun `cover is decoded from the referenced binary`() {
        val bytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7)
        val b64 = java.util.Base64.getMimeEncoder().encodeToString(bytes)
        val book = parse(
            fb2(
                info = "<book-title>T</book-title><coverpage><image l:href=\"#cov.jpg\"/></coverpage>",
                body = "<body><section><p>x</p></section></body>",
                extra = "<binary id=\"other\" content-type=\"image/png\">AAAA</binary>" +
                    "<binary id=\"cov.jpg\" content-type=\"image/jpeg\">$b64</binary>"
            )
        )
        assertArrayEquals(bytes, book.coverImage)
    }

    @Test
    fun `missing cover and title fall back`() {
        val book = parse(
            fb2(info = "", body = "<body><section><p>x</p></section></body>"),
            name = "my_novel.fb2"
        )
        assertNull(book.coverImage)
        assertEquals("my novel", book.title)
        assertEquals("Unknown Author", book.author)
    }

    @Test
    fun `body text without sections becomes one chapter`() {
        val book = parse(fb2(body = "<body><p>just text</p></body>"))
        assertEquals(1, book.chapters.size)
        assertEquals("The Book", book.chapters[0].title)
    }

    @Test
    fun `zip variant reads the first fb2 entry`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("readme.txt")); z.write("hi".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("book.fb2"))
            z.write(fb2(body = "<body><section><title><p>Z</p></title><p>zipped</p></section></body>").toByteArray())
            z.closeEntry()
        }
        val book = Fb2Parser.parseZip(ByteArrayInputStream(out.toByteArray()), "book.fb2.zip")
        assertEquals("Z", book.chapters[0].title)
        assertEquals("zipped", book.chapters[0].content)
    }

    @Test
    fun `non cover binaries are skipped and no cover without a reference`() {
        val book = parse(
            fb2(
                body = "<body><section><p>x</p></section></body>",
                extra = "<binary id=\"a\" content-type=\"image/png\">" + "QUJD".repeat(50_000) + "</binary>"
            )
        )
        assertNull(book.coverImage)
        assertEquals("x", book.chapters[0].content)
    }

    @Test
    fun `non fb2 zip entries are skipped without being parsed`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("big.bin")); z.write(ByteArray(300_000)); z.closeEntry()
            z.putNextEntry(ZipEntry("book.fb2"))
            z.write(fb2(body = "<body><section><p>after</p></section></body>").toByteArray())
            z.closeEntry()
        }
        val book = Fb2Parser.parseZip(ByteArrayInputStream(out.toByteArray()), "b.fb2.zip")
        assertEquals("after", book.chapters[0].content)
    }

    @Test
    fun `zip with too many entries fails`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            repeat(1100) { z.putNextEntry(ZipEntry("f$it.txt")); z.write(1); z.closeEntry() }
        }
        assertFails { Fb2Parser.parseZip(ByteArrayInputStream(out.toByteArray()), "a.fb2.zip") }
    }

    @Test
    fun `zip without fb2 entry fails`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("a.txt")); z.write(1); z.closeEntry() }
        assertFails { Fb2Parser.parseZip(ByteArrayInputStream(out.toByteArray()), "a.fb2.zip") }
    }

    @Test
    fun `malformed and foreign input fail with a parse exception`() {
        assertFails { parse("<FictionBook><body><section><p>unclosed</section></body></FictionBook>") }
        assertFails { parse("not xml at all") }
        assertFails { parse("") }
        assertFails { parse("<html><body><p>x</p></body></html>") }
        assertFails { parse(fb2(body = "<body></body>")) }
    }

    @Test
    fun `external entities are not expanded`() {
        val xml = "<?xml version=\"1.0\"?><!DOCTYPE FictionBook [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>" +
            "<FictionBook><description><title-info><book-title>T</book-title></title-info></description>" +
            "<body><section><p>a&xxe;b</p></section></body></FictionBook>"
        try {
            val book = parse(xml)
            assertFalse(book.chapters.joinToString { it.content }.contains("root:"))
        } catch (e: Fb2ParseException) {
            // rejecting the document is equally safe
        }
    }

    @Test
    fun `format detection recognises fb2 and fb2 zip`() {
        assertEquals(DocumentFormat.FB2, DocumentFormat.fromFileName("a.fb2"))
        assertEquals(DocumentFormat.FB2, DocumentFormat.fromFileName("A.FB2.ZIP"))
        assertEquals(DocumentFormat.CBZ, DocumentFormat.fromFileName("a.zip"))
        assertEquals(DocumentFormat.COMIC_ARCHIVE, DocumentFormat.fromFileName("a.cbt"))
        assertEquals(DocumentFormat.COMIC_ARCHIVE, DocumentFormat.fromFileName("a.CB7"))
        assertTrue(DocumentFormat.PICKER_MIME_TYPES.contains("application/x-fictionbook+xml"))
    }

    private fun assertFails(block: () -> Unit) {
        try {
            block()
            fail("expected Fb2ParseException")
        } catch (e: Fb2ParseException) {
            // expected
        }
    }
}
