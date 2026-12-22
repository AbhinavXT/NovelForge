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

class RunBulkExportTest {
    private fun infos(n: Int) = (1..n).map { AudioExporter.ExportChapterInfo("c$it", "Chapter $it") }

    private class Marks {
        val events = mutableListOf<String>()
        val set: (String, Boolean) -> Unit = { id, on -> events += (if (on) "+" else "-") + id }
    }

    @Test fun `chapter is marked exporting before its text loads and unmarked after`() = runBlocking {
        val m = Marks()
        val order = mutableListOf<String>()
        runBulkExport(
            infos(1), emptySet(),
            loadContent = { order += "load"; "text" },
            setExporting = { id, on -> m.set(id, on); order += if (on) "mark" else "unmark" },
            export = { _, _ -> order += "export"; true }
        )
        assertEquals(listOf("mark", "load", "export", "unmark"), order)
    }

    @Test fun `unavailable chapters are counted and the rest still export`() = runBlocking {
        val exported = mutableListOf<String>()
        val r = runBulkExport(
            infos(4), setOf("c4"),
            loadContent = { id -> if (id == "c2") null else "t" },
            setExporting = { _, _ -> },
            export = { i, _ -> exported += i.chapterId; true }
        )
        assertEquals(listOf("c1", "c3"), exported)
        assertEquals(2, r.saved)
        assertEquals(1, r.unavailable)
        assertEquals("Chapter 2", r.firstUnavailable)
        assertEquals(false, r.aborted)
    }

    @Test fun `aborts after three consecutive failures and names an offline reason`() = runBlocking {
        val loaded = mutableListOf<String>()
        val r = runBulkExport(
            infos(10), emptySet(),
            loadContent = { id -> loaded += id; throw java.net.UnknownHostException("x") },
            setExporting = { _, _ -> },
            export = { _, _ -> true }
        )
        assertEquals(listOf("c1", "c2", "c3"), loaded)
        assertEquals(true, r.aborted)
        assertEquals(ExportFailure.OFFLINE, r.failure)
        assertEquals(3, r.unavailable)
    }

    @Test fun `a success resets the consecutive failure count`() = runBlocking {
        val r = runBulkExport(
            infos(6), emptySet(),
            loadContent = { id -> if (id in setOf("c1", "c2", "c4", "c5")) null else "t" },
            setExporting = { _, _ -> },
            export = { _, _ -> true }
        )
        assertEquals(false, r.aborted)
        assertEquals(4, r.unavailable)
        assertEquals(2, r.saved)
    }

    @Test fun `non network load error is a source error`() = runBlocking {
        val r = runBulkExport(
            infos(1), emptySet(),
            loadContent = { error("HTTP 500") },
            setExporting = { _, _ -> },
            export = { _, _ -> true }
        )
        assertEquals(ExportFailure.SOURCE_ERROR, r.failure)
    }

    @Test fun `cancelling mid load stops further loads and clears the marker`() {
        val m = Marks()
        val loaded = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                runBulkExport(
                    infos(5), emptySet(),
                    loadContent = { id ->
                        loaded += id
                        if (id == "c2") throw CancellationException("cancel")
                        "t"
                    },
                    setExporting = m.set,
                    export = { _, _ -> true }
                )
            }
        }
        assertEquals(listOf("c1", "c2"), loaded)
        assertEquals("-c2", m.events.last())
    }
}

class BulkExportOfflineAndVoiceTest {
    private fun infos(n: Int) = (1..n).map { AudioExporter.ExportChapterInfo("c$it", "Chapter $it") }

    @Test fun `a null load while offline is classified as no connection`() = runBlocking {
        val r = runBulkExport(
            infos(5), emptySet(),
            loadContent = { null },
            setExporting = { _, _ -> },
            export = { _, _ -> true },
            isOnline = { false }
        )
        assertEquals(ExportFailure.OFFLINE, r.failure)
        assertEquals(true, r.aborted)
    }

    @Test fun `a null load while online stays no text`() = runBlocking {
        val r = runBulkExport(
            infos(1), emptySet(),
            loadContent = { null },
            setExporting = { _, _ -> },
            export = { _, _ -> true },
            isOnline = { true }
        )
        assertEquals(ExportFailure.NO_TEXT, r.failure)
    }

    @Test fun `chapters that load but fail to convert are counted`() = runBlocking {
        val r = runBulkExport(
            infos(3), emptySet(),
            loadContent = { "t" },
            setExporting = { _, _ -> },
            export = { i, _ -> i.chapterId != "c2" }
        )
        assertEquals(2, r.saved)
        assertEquals(1, r.failedExports)
    }

    private val ryan = VoiceInfo("vits-piper-en_US-ryan-medium", "Piper: Ryan", engineId = "sherpa_onnx")
    private val freya = VoiceInfo("en-au-x-aud-local", "Australia - Freya", engineId = "google_tts")
    private val all = listOf(freya, ryan)

    @Test fun `saved voice stays current while its engine is still loading`() {
        assertEquals(ryan, resolveCurrentVoice(all, freya.id, "google_tts", "sherpa_onnx", ryan.id))
    }

    @Test fun `active engine voice is used once the saved engine is active`() {
        assertEquals(ryan, resolveCurrentVoice(all, ryan.id, "sherpa_onnx", "sherpa_onnx", ryan.id))
    }

    @Test fun `a voice missing from the list is not replaced by another`() {
        assertNull(resolveCurrentVoice(listOf(freya), null, "sherpa_onnx", "sherpa_onnx", ryan.id))
    }

    @Test fun `voice status distinguishes ready, loading and mismatch`() {
        assertEquals(ExportVoiceStatus.READY, exportVoiceStatus("sherpa_onnx", "sherpa_onnx", false))
        assertEquals(ExportVoiceStatus.READY, exportVoiceStatus("sherpa_onnx", "sherpa_onnx", true))
        assertEquals(ExportVoiceStatus.LOADING, exportVoiceStatus("sherpa_onnx", "google_tts", true))
        assertEquals(ExportVoiceStatus.MISMATCH, exportVoiceStatus("sherpa_onnx", "google_tts", false))
    }

    @Test fun `a failed startup load falls back to google and ends the mismatch`() {
        val saved = com.abhinavxt.novelforge.data.TTSSettings(engineId = "sherpa_onnx", voiceName = ryan.id)
        val after = com.abhinavxt.novelforge.data.settingsAfterEngineFailure(saved)
        assertEquals("google_tts", after.engineId)
        assertNull(after.voiceName)
        assertEquals(ExportVoiceStatus.READY, exportVoiceStatus(after.engineId, "google_tts", false))
    }

    @Test fun `picking a voice of the active engine persists its engine`() {
        val saved = com.abhinavxt.novelforge.data.TTSSettings(engineId = "sherpa_onnx", voiceName = ryan.id)
        val after = com.abhinavxt.novelforge.data.settingsAfterVoicePick(saved, freya.id, "google_tts", "google_tts")
        assertEquals("google_tts", after.engineId)
        assertEquals(freya.id, after.voiceName)
        assertEquals(ExportVoiceStatus.READY, exportVoiceStatus(after.engineId, "google_tts", false))
    }

    @Test fun `a legacy system voice with a blank engine id uses the active engine`() {
        val after = com.abhinavxt.novelforge.data.settingsAfterVoicePick(
            com.abhinavxt.novelforge.data.TTSSettings(engineId = "sherpa_onnx"), freya.id, "", "google_tts")
        assertEquals("google_tts", after.engineId)
    }
}
