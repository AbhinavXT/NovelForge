package com.abhinavxt.novelforge.data.epub

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpubParserEntriesTest {

    private val parser = EpubParser(ApplicationProvider.getApplicationContext())

    @Test
    fun `parseEntries on a book's entries matches parseEpub`() {
        val image = TestEpub.Item("img", "Images/map.png", "image/png", byteArrayOf(9, 8, 7))
        val bytes = TestEpub.build(
            listOf(
                TestEpub.chapter("c1", "<p><img src=\"../Images/map.png\" alt=\"Map\"/></p><p>First <i>chapter</i> text.</p>"),
                TestEpub.chapter("c2", "<p>Second chapter text, with some words in it.</p>")
            ),
            listOf(image), null, null
        )
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                if (!e.isDirectory) entries[e.name] = zis.readBytes()
                e = zis.nextEntry
            }
        }

        val viaZip = parser.parseEpub(ByteArrayInputStream(bytes))!!
        val viaEntries = parser.parseEntries(entries)
        assertNotNull(viaEntries)
        viaEntries!!
        assertEquals(viaZip.title, viaEntries.title)
        assertEquals(viaZip.author, viaEntries.author)
        assertEquals(viaZip.description, viaEntries.description)
        assertEquals(viaZip.language, viaEntries.language)
        assertEquals(viaZip.toc, viaEntries.toc)
        assertEquals(viaZip.chapters, viaEntries.chapters)
        assertEquals(viaZip.images.keys, viaEntries.images.keys)
        viaZip.images.forEach { (k, v) -> assertTrue(v.contentEquals(viaEntries.images.getValue(k))) }
        assertTrue(viaZip.chapters.isNotEmpty())
    }

    @Test
    fun `parseEntries without container xml returns null`() {
        assertNull(parser.parseEntries(emptyMap()))
    }
}
