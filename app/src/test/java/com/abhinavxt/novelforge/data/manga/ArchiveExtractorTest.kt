package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException

class ArchiveExtractorTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Fake(private val items: List<ArchiveItem>) : EntrySource {
        private var i = 0
        var closed = false
        override fun next(): ArchiveItem? = items.getOrNull(i++)
        override fun close() { closed = true }
    }

    private fun item(name: String, data: String = "x", dir: Boolean = false, enc: Boolean = false) =
        ArchiveItem(name, dir, enc) { ByteArrayInputStream(data.toByteArray()) }

    private fun run(items: List<ArchiveItem>, budget: Long = 1_000_000, max: Int = 100): List<ExtractedEntry> =
        ArchiveExtractor.extract(Fake(items), tmp.newFolder(), ByteBudget(budget), max)

    @Test fun keepsPagesAndComicInfoOnly() {
        val r = run(
            listOf(
                item("Series/", dir = true),
                item("Series/Ch 1/001.png", "aaa"),
                item("Series/Ch 1/Thumbs.db"),
                item("__MACOSX/Series/._001.png"),
                item("readme.txt"),
                item("ComicInfo.xml", "<ComicInfo/>")
            )
        )
        assertEquals(listOf("Series/Ch 1/001.png", "ComicInfo.xml"), r.map { it.name })
        assertEquals("aaa", r[0].file.readText())
    }

    @Test fun nonRegularEntriesAreSkipped() {
        val link = ArchiveItem("link.png", false, false, isRegular = false) { ByteArrayInputStream(ByteArray(0)) }
        val r = run(listOf(link, item("real.png", "abc")))
        assertEquals(listOf("real.png"), r.map { it.name })
    }

    @Test fun cancellationIsCheckedWhileCopying() {
        val big = ArchiveItem("a.png", false, false) { ByteArrayInputStream(ByteArray(100_000)) }
        var calls = 0
        try {
            ArchiveExtractor.extract(Fake(listOf(big)), tmp.newFolder(), ByteBudget(1_000_000), 10) {
                if (++calls > 3) throw java.util.concurrent.CancellationException()
            }
            fail()
        } catch (e: java.util.concurrent.CancellationException) {
        }
    }

    @Test fun hostileNamesAreSkippedAndOutputNamesAreGenerated() {
        val dir = tmp.newFolder()
        val r = ArchiveExtractor.extract(
            Fake(listOf(item("../evil.png"), item("/abs.png"), item("a/b.png"))),
            dir, ByteBudget(1000), 10
        )
        assertEquals(listOf("a/b.png"), r.map { it.name })
        assertEquals(dir, r[0].file.parentFile)
        assertTrue(r[0].file.name.startsWith("e"))
    }

    @Test fun encryptedPageIsRejected() {
        try {
            run(listOf(item("1.png"), item("2.png", enc = true)))
            fail()
        } catch (e: PasswordProtectedArchiveException) {
            assertEquals("Password-protected archives aren't supported.", e.message)
        }
    }

    @Test fun encryptedNonPageIsIgnored() {
        assertEquals(1, run(listOf(item("notes.txt", enc = true), item("1.png"))).size)
    }

    @Test fun tooManyEntries() {
        try {
            run(listOf(item("1.png"), item("2.png"), item("3.png")), max = 2)
            fail()
        } catch (e: TooManyEntriesException) {
            assertTrue(e.message!!.contains("limit 2"))
        }
    }

    @Test fun budgetExhaustionFailsAndRemovesPartialFile() {
        val dir = tmp.newFolder()
        try {
            ArchiveExtractor.extract(Fake(listOf(item("1.png", "x".repeat(100)))), dir, ByteBudget(10), 10)
            fail()
        } catch (e: IOException) {
            assertEquals(0, dir.listFiles()!!.size)
        }
    }

    @Test fun cancellationPropagates() {
        try {
            ArchiveExtractor.extract(Fake(listOf(item("1.png"))), tmp.newFolder(), ByteBudget(10), 10) {
                throw IllegalStateException("cancelled")
            }
            fail()
        } catch (e: IllegalStateException) {
            assertEquals("cancelled", e.message)
        }
    }

    @Test fun extractedEntriesFeedChapterGrouping() {
        val r = run(listOf(item("S/Ch 2/1.png"), item("S/Ch 1/10.png"), item("S/Ch 1/2.png")))
        val plans = ComicLayout.group(r.map { it.name })
        assertEquals(listOf("Ch 1", "Ch 2"), plans.map { it.title })
        assertEquals(listOf("S/Ch 1/2.png", "S/Ch 1/10.png"), plans[0].paths)
    }

}
