package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicImportEdgeTest {

    private fun sorted(vararg s: String) = s.toList().sortedWith(NaturalOrder)
    private fun cmp(a: String, b: String) = NaturalOrder.compare(a, b)

    // ---- natural order ----

    @Test fun numericNotLexicographic() {
        assertEquals(listOf("p2", "p10"), sorted("p10", "p2"))
        assertTrue(cmp("p2", "p10") < 0)
    }

    @Test fun volumeChapterOrdering() {
        assertEquals(
            listOf("Vol 1/Ch 10", "Vol 2/Ch 1"),
            sorted("Vol 2/Ch 1", "Vol 1/Ch 10"),
        )
    }

    @Test fun leadingZerosDeterministic() {
        val a = cmp("001", "1")
        val b = cmp("1", "001")
        assertEquals(-Integer.signum(a), Integer.signum(b))
        assertEquals(sorted("001", "1"), sorted("1", "001"))
    }

    @Test fun veryLongDigitRunsDoNotOverflow() {
        val small = "9".repeat(30)
        val big = "1" + "0".repeat(30)
        assertTrue(cmp("p$small", "p$big") < 0)
        assertTrue(cmp("p$big", "p$small") > 0)
        assertEquals(0, cmp("p$small", "p$small"))
    }

    @Test fun emptyStrings() {
        assertEquals(0, cmp("", ""))
        assertTrue(cmp("", "a") < 0)
        assertTrue(cmp("a", "") > 0)
    }

    @Test fun caseInsensitive() {
        assertTrue(cmp("a2", "B1") < 0)
        assertTrue(cmp("A10", "a9") > 0)
    }

    @Test fun unicodeNamesDoNotCrashAndAreAntisymmetric() {
        val names = listOf("第2話", "第10話", "é1", "E2", "😀1", "😀10")
        for (a in names) for (b in names) {
            assertEquals(-Integer.signum(cmp(a, b)), Integer.signum(cmp(b, a)))
        }
    }

    @Test fun sortIsTotalAndStableUnderShuffle() {
        val items = listOf("a/1", "a/01", "a/001", "A/1", "b", "a/2", "a/10", "")
        val expected = items.sortedWith(NaturalOrder)
        repeat(20) { assertEquals(expected, items.shuffled(java.util.Random(it.toLong())).sortedWith(NaturalOrder)) }
    }

    @Test fun shorterPathPrefixSortsFirst() {
        assertTrue(cmp("a", "a/b") < 0)
    }

    // ---- filter ----

    @Test fun filterJunk() {
        assertFalse(ComicLayout.isPage("__MACOSX/a/001.jpg"))
        assertFalse(ComicLayout.isPage("a/._001.jpg"))
        assertFalse(ComicLayout.isPage(".hidden/001.jpg"))
        assertFalse(ComicLayout.isPage("a/Thumbs.db"))
        assertFalse(ComicLayout.isPage("a/thumbs.db"))
        assertFalse(ComicLayout.isPage("a/readme.txt"))
        assertFalse(ComicLayout.isPage("a/ComicInfo.xml"))
        assertFalse(ComicLayout.isPage("a/noext"))
        assertFalse(ComicLayout.isPage("a/"))
    }

    @Test fun extensionsCaseInsensitive() {
        assertTrue(ComicLayout.isPage("a/1.JPG"))
        assertTrue(ComicLayout.isPage("a/1.WebP"))
        assertTrue(ComicLayout.isPage("a/1.PNG"))
        assertTrue(ComicLayout.isPage("a/1.jpeg"))
    }

    // ---- grouping ----

    @Test fun rootImagesFirstAsChapterOne() {
        val g = ComicLayout.group(listOf("Ch 1/2.jpg", "cover.jpg", "Ch 1/1.jpg"))
        assertEquals(2, g.size)
        assertEquals(listOf("cover.jpg"), g[0].paths)
        assertEquals(listOf("Ch 1/1.jpg", "Ch 1/2.jpg"), g[1].paths)
    }

    @Test fun wrapperStrippedSingleFolder() {
        val g = ComicLayout.group(listOf("Series/Ch 2/1.jpg", "Series/Ch 10/1.jpg", "Series/Ch 1/1.jpg"))
        assertEquals(listOf("Ch 1", "Ch 2", "Ch 10"), g.map { it.title })
    }

    @Test fun wrapperWithRootImagesBecomesChapterOne() {
        val g = ComicLayout.group(listOf("Series/1.jpg", "Series/2.jpg"))
        assertEquals(1, g.size)
        assertEquals(2, g[0].paths.size)
    }

    @Test fun nestedVolumeChapterOrder() {
        val g = ComicLayout.group(
            listOf("Vol 2/Ch 1/1.jpg", "Vol 1/Ch 10/1.jpg", "Vol 1/Ch 2/1.jpg"),
        )
        assertEquals(
            listOf("Vol 1/Ch 2/1.jpg", "Vol 1/Ch 10/1.jpg", "Vol 2/Ch 1/1.jpg"),
            g.map { it.paths.single() },
        )
    }

    @Test fun foldersWithoutImagesIgnored() {
        val g = ComicLayout.group(listOf("Vol 1/notes.txt", "Vol 1/Ch 1/1.jpg", "Empty/Thumbs.db"))
        assertEquals(1, g.size)
        assertEquals("Ch 1", g[0].title)
    }

    @Test fun emptyAndAllJunkGiveNoChapters() {
        assertTrue(ComicLayout.group(emptyList()).isEmpty())
        assertTrue(ComicLayout.group(listOf("__MACOSX/a.jpg", "x.txt", "../a.jpg")).isEmpty())
    }

    @Test fun pagesWithinChapterNaturallySorted() {
        val g = ComicLayout.group(listOf("c/p10.png", "c/p2.png", "c/p1.png", "d/x.png"))
        assertEquals(listOf("c/p1.png", "c/p2.png", "c/p10.png"), g[0].paths)
    }

    @Test fun backslashPathsGroup() {
        val g = ComicLayout.group(listOf("Ch 1\\1.jpg", "Ch 1\\2.jpg", "Ch 2\\1.jpg"))
        assertEquals(2, g.size)
    }

    @Test fun duplicatesCollapsed() {
        val g = ComicLayout.group(listOf("a/1.jpg", "a/1.jpg", "b/1.jpg"))
        assertEquals(1, g[0].paths.size)
    }

    // ---- path safety ----

    @Test fun hostilePathsNeverEscape() {
        val hostile = listOf(
            "../x.jpg", "/abs/x.jpg", "a/../../x.jpg", "a\\..\\x.jpg", "..\\x.jpg",
            "C:\\x.jpg", "C:/x.jpg", "a/../x.jpg", "..", "a/..", "x\u0000.jpg",
            "\\abs\\x.jpg",
        )
        for (h in hostile) {
            val safe = ComicLayout.safePath(h)
            assertNull("should reject: $h -> $safe", safe)
            assertFalse(ComicLayout.isPage(h))
        }
    }

    @Test fun safePathsResolveInsideDir() {
        val base = java.io.File("/tmp/book").canonicalFile
        for (raw in listOf("a/b.jpg", "./a//b.jpg", "a\\b.jpg", "...jpg/x.jpg", "a/..b/c.jpg")) {
            val p = ComicLayout.safePath(raw)
            assertNotNull(raw, p)
            val resolved = java.io.File(base, p!!).canonicalFile
            assertTrue(raw, resolved.path.startsWith(base.path + java.io.File.separator))
        }
    }

    // ---- ComicInfo ----

    private fun parse(xml: String) = ComicInfo.parse(xml.toByteArray())

    @Test fun comicInfoFields() {
        val c = parse(
            """<?xml version="1.0"?><ComicInfo><Title>T</Title><Series>S</Series>
               <Writer>W</Writer><Summary>Sum</Summary></ComicInfo>""",
        )!!
        assertEquals("T", c.title)
        assertEquals("S", c.series)
        assertEquals("W", c.writer)
        assertEquals("Sum", c.summary)
        assertFalse(c.rightToLeft)
        assertNull(c.readerMode)
    }

    @Test fun mangaRtl() {
        val c = parse("<ComicInfo><Manga>YesAndRightToLeft</Manga></ComicInfo>")!!
        assertTrue(c.rightToLeft)
        assertEquals("PAGED_RTL", c.readerMode)
    }

    @Test fun mangaYesNotForcedRtl() {
        val c = parse("<ComicInfo><Manga>Yes</Manga></ComicInfo>")!!
        assertFalse(c.rightToLeft)
        assertNull(c.readerMode)
    }

    @Test fun malformedXmlNoCrash() {
        assertNull(parse("<ComicInfo><Title>oops"))
        assertNull(parse(""))
        assertNull(ComicInfo.parse(byteArrayOf(0, 1, 2, -1, -2)))
        assertNull(parse("<Other/>"))
    }

    @Test fun doctypeAndEntityRefused() {
        assertNull(parse("""<?xml version="1.0"?><!DOCTYPE x [<!ENTITY a "b">]><ComicInfo><Title>&a;</Title></ComicInfo>"""))
        assertNull(parse("""<!DOCTYPE ComicInfo SYSTEM "file:///etc/passwd"><ComicInfo><Title>x</Title></ComicInfo>"""))
        assertNull(parse("<!doctype x><ComicInfo/>"))
    }

    @Test fun emptyComicInfoOk() {
        val c = parse("<ComicInfo/>")!!
        assertNull(c.title)
    }
}
