package com.abhinavxt.novelforge.data.tts.export

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportChapterLoaderTest {
    private var stored: StoredChapter? = StoredChapter(null, false, "u", 3)
    private val downloads = mutableListOf<String>()
    private var downloadResult = true
    private var net = NetworkKind.UNMETERED
    private var wifi = true

    private fun loader() = ExportChapterLoader(
        read = { stored },
        download = { _, id, _ -> downloads += id; if (downloadResult) stored = StoredChapter("text", true, "u", 3); downloadResult },
        network = { net }, wifiOnly = { wifi },
    )

    private fun load() = runBlocking { loader().load("n", "c") }
    private fun parks(): Boolean = try { load(); false } catch (e: NetworkRequiredException) { true }

    @Test fun `downloaded chapter needs no network`() {
        stored = StoredChapter("t", true, "u", 3); net = NetworkKind.OFFLINE
        assertEquals("t", load().text); assertTrue(downloads.isEmpty())
    }

    @Test fun `missing chapter is downloaded on an unmetered network`() {
        assertEquals("text", load().text); assertEquals(listOf("c"), downloads)
    }

    @Test fun `offline parks at once without downloading`() {
        net = NetworkKind.OFFLINE
        assertTrue(parks()); assertTrue(downloads.isEmpty())
    }

    @Test fun `metered with wifi only parks, metered without it downloads`() {
        net = NetworkKind.METERED
        assertTrue(parks()); assertTrue(downloads.isEmpty())
        wifi = false
        assertEquals("text", load().text)
    }

    @Test fun `failed download or not-downloaded re-read gives no text`() {
        downloadResult = false
        assertNull(load().text)
        downloadResult = true
        stored = StoredChapter(null, false, "u", 3) // download "succeeds" but the row is not marked downloaded
        val l = ExportChapterLoader({ stored }, { _, _, _ -> true }, { NetworkKind.UNMETERED }, { false })
        assertNull(runBlocking { l.load("n", "c") }.text)
    }
}
