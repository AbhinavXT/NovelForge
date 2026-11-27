package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException

class ComicImportSafetyTest {

    @Test fun budgetAllowsUpToLimitThenThrows() {
        val b = ByteBudget(100)
        b.consume(60)
        b.consume(40)
        assertEquals(0L, b.remaining)
        try {
            b.consume(1)
            fail("expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("storage"))
        }
    }

    @Test fun budgetIsCumulativeAcrossEntries() {
        val b = ByteBudget(10)
        repeat(5) { b.consume(2) }
        assertEquals(0L, b.remaining)
        try { b.consume(2); fail() } catch (e: IOException) { }
    }

    @Test fun coverIndexUsesArchiveOrderNotFilteredRows() {
        val paths = listOf("a.jpg", "b.jpg", "c.jpg")
        assertEquals("c.jpg", ComicInfo.resolveCoverPath(2, paths))
        assertEquals("a.jpg", ComicInfo.resolveCoverPath(0, paths))
    }

    @Test fun coverIndexOutOfRangeOrNullGivesNull() {
        val paths = listOf("a.jpg")
        assertNull(ComicInfo.resolveCoverPath(5, paths))
        assertNull(ComicInfo.resolveCoverPath(-1, paths))
        assertNull(ComicInfo.resolveCoverPath(null, paths))
    }

    @Test fun utf16DoctypeIsRejected() {
        val xml = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY a \"b\">]><ComicInfo><Title>T</Title></ComicInfo>"
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + xml.toByteArray(Charsets.UTF_16LE)
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + xml.toByteArray(Charsets.UTF_16BE)
        assertNull(ComicInfo.parse(le))
        assertNull(ComicInfo.parse(be))
        assertNull(ComicInfo.parse(xml.toByteArray(Charsets.UTF_16LE)))
    }

    @Test fun decodeXmlHonoursBoms() {
        val s = "<ComicInfo/>"
        assertEquals(s, ComicInfo.decodeXml(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + s.toByteArray()))
        assertEquals(s, ComicInfo.decodeXml(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + s.toByteArray(Charsets.UTF_16LE)))
        assertEquals(s, ComicInfo.decodeXml(s.toByteArray()))
    }

    @Test fun plainComicInfoStillParses() {
        val xml = "<ComicInfo><Title>T</Title><Manga>YesAndRightToLeft</Manga></ComicInfo>"
        val info = ComicInfo.parse(xml.toByteArray())!!
        assertEquals("T", info.title)
        assertTrue(info.rightToLeft)
    }

    @Test fun staleStagingRemovedFreshKept() {
        val root = kotlin.io.path.createTempDirectory("staging").toFile()
        try {
            val old = File(root, "old").apply { mkdirs(); File(this, "f").writeText("x"); setLastModified(1_000L) }
            val fresh = File(root, "fresh").apply { mkdirs(); setLastModified(3_000_000L) }
            MangaImporter.cleanStaleStaging(root, now = 1_000L + 3_600_001L, maxAgeMs = 3_600_000L)
            assertFalse(old.exists())
            assertTrue(fresh.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
