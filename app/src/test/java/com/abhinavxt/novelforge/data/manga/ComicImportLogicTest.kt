package com.abhinavxt.novelforge.data.manga

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicImportLogicTest {

    private fun sorted(vararg p: String) = p.toList().sortedWith(NaturalOrder)

    @Test fun naturalSortNumbers() {
        assertEquals(listOf("p2", "p10"), sorted("p10", "p2"))
        assertEquals(
            listOf("Vol 1/Ch 9/a.jpg", "Vol 1/Ch 10/a.jpg"),
            sorted("Vol 1/Ch 10/a.jpg", "Vol 1/Ch 9/a.jpg")
        )
    }

    @Test fun naturalSortLeadingZerosAndCase() {
        assertEquals(listOf("001.jpg", "02.jpg", "10.jpg"), sorted("10.jpg", "02.jpg", "001.jpg"))
        assertEquals(listOf("a1", "B1"), sorted("B1", "a1"))
    }

    @Test fun naturalSortIsTotalOrder() {
        // Same value, different spelling: must not compare equal (stable, deterministic).
        assertTrue(NaturalOrder.compare("p01", "p1") != 0)
        assertEquals(0, NaturalOrder.compare("p1", "p1"))
    }

    @Test fun foldersWithImagesAreChaptersInNaturalOrder() {
        val plans = ComicLayout.group(
            listOf("Ch 10/2.jpg", "Ch 10/1.jpg", "Ch 2/1.png", "Ch 2/10.png", "Ch 2/2.png")
        )
        assertEquals(listOf("Ch 2", "Ch 10"), plans.map { it.title })
        assertEquals(listOf("Ch 2/1.png", "Ch 2/2.png", "Ch 2/10.png"), plans[0].paths)
    }

    @Test fun wrapperFolderIsStripped() {
        val plans = ComicLayout.group(listOf("My Series/Ch 1/1.jpg", "My Series/Ch 2/1.jpg"))
        assertEquals(listOf("Ch 1", "Ch 2"), plans.map { it.title })
        // Paths stay the original ones so entries can be opened.
        assertEquals(listOf("My Series/Ch 1/1.jpg"), plans[0].paths)
    }

    @Test fun wrapperWithRootImagesBecomesOneChapter() {
        val plans = ComicLayout.group(listOf("Book/2.jpg", "Book/1.jpg"))
        assertEquals(1, plans.size)
        assertEquals("Chapter 1", plans[0].title)
        assertEquals(listOf("Book/1.jpg", "Book/2.jpg"), plans[0].paths)
    }

    @Test fun rootImagesAreChapterOneAndComeFirst() {
        val plans = ComicLayout.group(listOf("b.jpg", "a.jpg"))
        assertEquals(1, plans.size)
        assertEquals("Chapter 1", plans[0].title)
        assertEquals(listOf("a.jpg", "b.jpg"), plans[0].paths)

        val mixed = ComicLayout.group(listOf("Extra/1.jpg", "cover.jpg"))
        assertEquals(listOf("Chapter 1", "Extra"), mixed.map { it.title })
    }

    @Test fun junkAndNonImagesAreFiltered() {
        val plans = ComicLayout.group(
            listOf(
                "__MACOSX/Ch 1/._1.jpg", "Ch 1/.hidden.jpg", "Ch 1/Thumbs.db",
                "Ch 1/notes.txt", "Ch 1/ComicInfo.xml", "Ch 1/1.JPG", ".DS_Store"
            )
        )
        assertEquals(1, plans.size)
        assertEquals(listOf("Ch 1/1.JPG"), plans[0].paths)
        assertTrue(ComicLayout.group(listOf("Thumbs.db", "readme.txt")).isEmpty())
    }

    @Test fun unsafePathsAreRejected() {
        assertNull(ComicLayout.safePath("../../x.jpg"))
        assertNull(ComicLayout.safePath("a/../../x.jpg"))
        assertNull(ComicLayout.safePath("/etc/x.jpg"))
        assertNull(ComicLayout.safePath("C:\\x.jpg"))
        assertEquals("a/b.jpg", ComicLayout.safePath("a\\b.jpg"))
        assertFalse(ComicLayout.isPage("../../x.jpg"))
    }

    @Test fun zipSlipEntryCannotEscape() {
        val bytes = zip("../../evil.jpg" to byteArrayOf(1), "Ch 1/1.jpg" to byteArrayOf(2))
        val names = ArrayList<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                names.add((z.nextEntry ?: break).name)
            }
        }
        assertTrue(names.contains("../../evil.jpg")) // the archive really carries it
        val plans = ComicLayout.group(names)
        assertEquals(listOf("Ch 1/1.jpg"), plans.flatMap { it.paths })
    }

    @Test fun comicInfoParsesMetadataAndRtl() {
        val xml = """<?xml version="1.0"?>
            <ComicInfo><Title>Ep 1</Title><Series>Some Series</Series><Writer>A. Author</Writer>
            <Summary>Hello</Summary><LanguageISO>ja</LanguageISO><Manga>YesAndRightToLeft</Manga>
            <Pages><Page Image="0"/><Page Image="3" Type="FrontCover"/></Pages></ComicInfo>"""
        val info = ComicInfo.parse(xml.toByteArray())
        assertNotNull(info)
        assertEquals("Some Series", info!!.series)
        assertEquals("Ep 1", info.title)
        assertEquals("A. Author", info.writer)
        assertEquals("Hello", info.summary)
        assertEquals("ja", info.language)
        assertEquals(3, info.coverPage)
        assertTrue(info.rightToLeft)
        assertEquals("PAGED_RTL", info.readerMode)
    }

    @Test fun comicInfoGenreAndTagsBecomeTags() {
        val info = ComicInfo.parse("<ComicInfo><Genre>Action, Comedy</Genre><Tags>isekai; Action</Tags></ComicInfo>".toByteArray())!!
        assertEquals(listOf("Action", "Comedy", "isekai", "Action"), info.tags)
        assertEquals(emptyList<String>(), ComicInfo.parse("<ComicInfo/>".toByteArray())!!.tags)
    }

    @Test fun comicInfoDefaultsAndBadInput() {
        val info = ComicInfo.parse("<ComicInfo><Manga>Yes</Manga></ComicInfo>".toByteArray())!!
        assertNull(info.readerMode)
        assertNull(ComicInfo.parse("not xml".toByteArray()))
        assertNull(ComicInfo.parse("<Other/>".toByteArray()))
        val bomb = """<!DOCTYPE x [<!ENTITY a "b">]><ComicInfo><Title>&a;</Title></ComicInfo>"""
        assertNull(ComicInfo.parse(bomb.toByteArray()))
    }

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((n, b) in files) {
                z.putNextEntry(ZipEntry(n))
                z.write(b)
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }
}
