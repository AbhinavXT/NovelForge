package com.abhinavxt.novelforge.data.manga

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CbzExporterTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun fileNameIsSanitised() {
        assertEquals("Series - Ch 1.cbz", cbzFileName("Series", "Ch 1"))
        assertEquals("A B - C D E.cbz", cbzFileName("A/B", "C:D*E"))
        assertEquals("Chapter.cbz", cbzFileName("", "  "))
        assertEquals("Series.cbz", cbzFileName("Series", ""))
        assertFalse(cbzFileName("x\\y", "a?b\"c<d>e|f").any { it in "\\/:*?\"<>|" })
        assertTrue(cbzFileName("S".repeat(400), "T").length <= 125)
        assertEquals("Chapter.cbz", cbzFileName("...", "..."))
    }

    @Test fun dedupeAppendsCounter() {
        assertEquals("a.cbz", dedupeCbzName("a.cbz", emptySet()))
        assertEquals("a (2).cbz", dedupeCbzName("a.cbz", setOf("A.cbz")))
        assertEquals("a (3).cbz", dedupeCbzName("a.cbz", setOf("a.cbz", "a (2).cbz")))
    }

    @Test fun entryNamesPadFromCount() {
        assertEquals("001.jpg", cbzEntryName(0, 5, "x.JPG"))
        assertEquals("010.png", cbzEntryName(9, 12, "p.png"))
        assertEquals("0100.webp", cbzEntryName(99, 1200, "p.webp"))
        assertEquals("001.jpg", cbzEntryName(0, 1, "noext"))
    }

    @Test fun eligibility() {
        assertTrue(eligibleForCbz(isLocalBook = true, isDownloaded = false, isTemporary = false, hasPageRows = true, firstPageExists = true))
        assertTrue(eligibleForCbz(false, true, false, true, true))
        assertFalse("remote not downloaded", eligibleForCbz(false, false, false, true, true))
        assertFalse("temporary", eligibleForCbz(false, true, true, true, true))
        assertFalse("no rows", eligibleForCbz(true, true, false, false, true))
        assertFalse("missing first file", eligibleForCbz(true, true, false, true, false))
    }

    @Test fun comicInfoEscapesAndMarksRtl() {
        val xml = comicInfoXml(
            series = "A & B <x>", title = "\"Q\" 'z'", number = "3", summary = "bad\u0001char",
            pageCount = 2, rtl = true, pages = listOf(100 to 200, 100 to 210)
        )
        assertTrue(xml.contains("<Series>A &amp; B &lt;x&gt;</Series>"))
        assertTrue(xml.contains("&quot;Q&quot; &apos;z&apos;"))
        assertTrue(xml.contains("<Summary>badchar</Summary>"))
        assertTrue(xml.contains("<Manga>YesAndRightToLeft</Manga>"))
        assertTrue(xml.contains("Type=\"FrontCover\""))
        assertFalse(xml.contains("<Writer>"))
        val parsed = ComicInfo.parse(xml.toByteArray())
        assertNotNull(parsed)
        assertEquals("A & B <x>", parsed!!.series)
        assertTrue(parsed.rightToLeft)
        assertEquals(0, parsed.coverPage)
        assertFalse(ComicInfo.parse(comicInfoXml("s", "t", null, pageCount = 0, rtl = false).toByteArray())!!.rightToLeft)
    }

    private fun file(name: String, content: String): File =
        File(tmp.root, name).apply { writeText(content) }

    private fun read(bytes: ByteArray): List<Pair<String, ByteArray>> {
        val out = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            var e: ZipEntry? = z.nextEntry
            while (e != null) {
                out += e.name to z.readBytes()
                e = z.nextEntry
            }
        }
        return out
    }

    @Test fun zipRoundTripOrderedWithComicInfoLast() {
        val pages = listOf(
            CbzPage(file("0001.jpg", "one"), 10, 20),
            CbzPage(file("0002.png", "two"), 11, 21),
            CbzPage(file("0003.jpg", "three"), 12, 22)
        )
        val bos = ByteArrayOutputStream()
        val result = writeCbz(bos, pages) { sizes ->
            comicInfoXml("S", "T", "1", pageCount = sizes.size, rtl = false, pages = sizes)
        }
        assertEquals(3, result.written)
        assertTrue(result.missing.isEmpty())
        val entries = read(bos.toByteArray())
        assertEquals(listOf("001.jpg", "002.png", "003.jpg", "ComicInfo.xml"), entries.map { it.first })
        assertEquals("one", String(entries[0].second))
        assertEquals("three", String(entries[2].second))
        val info = ComicInfo.parse(entries[3].second)
        assertEquals("S", info!!.series)
        assertTrue(String(entries[3].second).contains("<PageCount>3</PageCount>"))
    }

    @Test fun storedEntriesAreNotCompressed() {
        val bos = ByteArrayOutputStream()
        writeCbz(bos, listOf(CbzPage(file("a.jpg", "x".repeat(1000)), 1, 1))) { "<ComicInfo/>" }
        ZipInputStream(ByteArrayInputStream(bos.toByteArray())).use { z ->
            val e = z.nextEntry
            assertEquals(ZipEntry.STORED, e.method)
        }
    }

    @Test fun missingPagesAreSkippedAndReported() {
        val pages = listOf(
            CbzPage(file("0001.jpg", "one"), 1, 1),
            CbzPage(File(tmp.root, "0002.jpg"), 1, 1),
            CbzPage(file("0003.jpg", "three"), 1, 1)
        )
        val bos = ByteArrayOutputStream()
        val result = writeCbz(bos, pages) { sizes -> comicInfoXml("S", "T", null, pageCount = sizes.size, rtl = false) }
        assertEquals(2, result.written)
        assertEquals(listOf("0002.jpg"), result.missing)
        val entries = read(bos.toByteArray())
        assertEquals(listOf("001.jpg", "002.jpg", "ComicInfo.xml"), entries.map { it.first })
        assertEquals("three", String(entries[1].second))
        assertNull(entries.firstOrNull { it.first == "003.jpg" })
    }
}
