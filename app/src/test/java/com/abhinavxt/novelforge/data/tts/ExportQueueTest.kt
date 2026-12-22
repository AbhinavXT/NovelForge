package com.abhinavxt.novelforge.data.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ExportQueueTest {
    private data class Ch(val id: String, val number: Int)

    private val book = (1..6).map { Ch("c$it", it) }

    @Test fun `selection skips exported chapters and honours the range without loading anything`() {
        val picked = selectChaptersToExport(book, { it.id }, { it.number }, setOf("c3"), 2..5)
        assertEquals(listOf("c2", "c4", "c5"), picked.map { it.id })
    }

    @Test fun `no range selects every chapter that is not exported`() {
        val picked = selectChaptersToExport(book, { it.id }, { it.number }, setOf("c1", "c6"))
        assertEquals(listOf("c2", "c3", "c4", "c5"), picked.map { it.id })
    }

    @Test fun `inline text is used without calling the loader`() = runBlocking {
        var called = false
        assertEquals("text", loadExportText("text") { called = true; "other" })
        assertEquals(false, called)
    }

    @Test fun `blank inline text is loaded lazily`() = runBlocking {
        assertEquals("fetched", loadExportText("") { "fetched" })
    }

    @Test fun `no text or a failing load gives null so the user can be told`() = runBlocking {
        assertNull(loadExportText("", null))
        assertNull(loadExportText("") { "  " })
        assertNull(loadExportText("") { null })
        assertNull(loadExportText("") { error("network down") })
    }

    @Test fun `cancellation is not swallowed`() {
        assertThrows(CancellationException::class.java) {
            runBlocking { loadExportText("") { throw CancellationException("stop") } }
        }
    }
}
