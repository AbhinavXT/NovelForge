package com.abhinavxt.novelforge.data.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ExportQueueTest {
    private data class Ch(val id: String, val number: Int)

    private val book = (1..6).map { Ch("c$it", it) }

    @Test fun `selection skips exported chapters and honours the range without loading anything`() {
        val picked = selectChaptersToExport(book, { it.id }, setOf("c3"), 2..5)
        assertEquals(listOf("c2", "c4", "c5"), picked.map { it.id })
    }

    @Test fun `range counts list positions, not chapter numbers`() {
        // An intro at position 1 shifts every number by one: "Chapter 1" sits at position 2.
        val shifted = listOf(Ch("intro", 0)) + (1..5).map { Ch("c$it", it) }
        assertEquals(listOf("c1"), selectChaptersToExport(shifted, { it.id }, emptySet(), 2..2).map { it.id })
    }

    @Test fun `repeated or zero numbers do not leak into a range`() {
        val odd = listOf(Ch("a", 20), Ch("b", 0), Ch("c", 20), Ch("d", 21))
        assertEquals(listOf("b"), selectChaptersToExport(odd, { it.id }, emptySet(), 2..2).map { it.id })
    }

    @Test fun `range counts split new from exported chapters`() {
        val counts = countRangeExport(book, { it.id }, setOf("c2", "c3", "c9"), 2, 5)
        assertEquals(RangeExportCounts(toExport = 2, alreadyExported = 2), counts)
        assertEquals(RangeExportCounts(0, 0), countRangeExport(book, { it.id }, emptySet(), 10, 12))
    }

    @Test fun `reading position maps to a list position`() {
        val shifted = listOf(Ch("intro", 0)) + (1..5).map { Ch("c$it", it) }
        assertEquals(3, positionOfChapterNumber(shifted, { it.number }, 2, true))
        assertNull(positionOfChapterNumber(shifted, { it.number }, 2, false))
        assertNull(positionOfChapterNumber(shifted, { it.number }, 99, true))
    }

    @Test fun `an export with nothing to run always has a reason`() {
        assertNull(nothingToExportReason(3, 3))
        assertEquals(NothingToExport.NONE_IN_RANGE, nothingToExportReason(0, 0))
        assertEquals(NothingToExport.ALL_DONE, nothingToExportReason(0, 2))
    }

    @Test fun `the same message twice is two distinct states so the second is not dropped`() {
        val a = AudioExporter.ExportState.Error("", "Nothing to export")
        val b = AudioExporter.ExportState.Error("", "Nothing to export")
        assertNotEquals(a, b)
        assertNotEquals(AudioExporter.ExportState.Message("Saved 1", false), AudioExporter.ExportState.Message("Saved 1", false))
    }

    @Test fun `a single chapter that cannot be loaded ends in a visible failure`() = runBlocking {
        val result = runBulkExport(
            chapters = listOf(AudioExporter.ExportChapterInfo("c11", "Chapter 11")),
            alreadyExported = emptySet(),
            loadContent = { null },
            setExporting = { _, _ -> },
            export = { _, _ -> true }
        )
        assertEquals(0, result.saved)
        assertEquals(1, result.unavailable)
        assertEquals("Chapter 11", result.firstUnavailable)
        assertEquals(ExportFailure.NO_TEXT, result.failure)
    }

    @Test fun `no range selects every chapter that is not exported`() {
        val picked = selectChaptersToExport(book, { it.id }, setOf("c1", "c6"))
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

    @Test fun `voice status is ready only when the chosen engine speaks and nothing is loading`() {
        assertEquals(ExportVoiceStatus.READY, exportVoiceStatus("sherpa_onnx", "sherpa_onnx", false, false))
        assertEquals(ExportVoiceStatus.LOADING, exportVoiceStatus("sherpa_onnx", "sherpa_onnx", true, false))
        assertEquals(ExportVoiceStatus.LOADING, exportVoiceStatus("sherpa_onnx", "google_tts", true, false))
        assertEquals(ExportVoiceStatus.LOADING, exportVoiceStatus("sherpa_onnx", "google_tts", true, true))
    }

    @Test fun `a failed load is a fallback, not a lasting mismatch`() {
        assertEquals(ExportVoiceStatus.FALLBACK, exportVoiceStatus("sherpa_onnx", "google_tts", false, true))
        // Not loading and no fallback: only the moment before activation, reported as loading.
        assertEquals(ExportVoiceStatus.LOADING, exportVoiceStatus("sherpa_onnx", "google_tts", false, false))
    }

    @Test fun `picking a voice persists the active engine with it`() {
        val saved = com.abhinavxt.novelforge.data.TTSSettings(engineId = "sherpa_onnx", voiceName = ryan.id)
        val after = com.abhinavxt.novelforge.data.settingsAfterVoicePick(saved, freya.id, "google_tts")
        assertEquals("google_tts", after.engineId)
        assertEquals(freya.id, after.voiceName)
        assertEquals(ExportVoiceStatus.READY, exportVoiceStatus(after.engineId, "google_tts", false, false))
    }

    @Test fun `an unknown saved engine id is read as the system engine`() {
        assertEquals("google_tts", com.abhinavxt.novelforge.data.knownEngineId("old_engine"))
        assertEquals("google_tts", com.abhinavxt.novelforge.data.knownEngineId(null))
        assertEquals("sherpa_onnx", com.abhinavxt.novelforge.data.knownEngineId("sherpa_onnx"))
    }

    @Test fun `bulk saved counters are per job, so a single export or a second bulk cannot reset them`() {
        val counters = BulkSavedCounters()
        val bulkA = Any()
        val bulkB = Any()
        val a = counters.open(bulkA)
        repeat(3) { a.incrementAndGet() }
        // A single-chapter export opens no counter and so leaves the bulk count alone.
        assertEquals(3, counters.total())
        val b = counters.open(bulkB)
        b.incrementAndGet()
        assertEquals(4, counters.total())
        counters.close(bulkA)
        assertEquals(1, counters.total())
    }

    @Test fun `bulk saved counters stay exact under concurrent increments`() {
        val counters = BulkSavedCounters()
        val keys = List(4) { Any() }
        val opened = keys.map { counters.open(it) }
        val threads = opened.map { c -> Thread { repeat(1000) { c.incrementAndGet() } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(4000, counters.total())
    }
}

class PinnedVoiceExportTest {
    private fun infos(n: Int) = (1..n).map { AudioExporter.ExportChapterInfo("c$it", "Chapter $it", "text") }

    @Test fun `a voice change after the last chapter still counts every finished chapter`() = runBlocking {
        var voice = "piper:ryan"
        var changed = false
        val completed = mutableListOf<String>()
        val r = runBulkExport(
            infos(2), emptySet(), loadContent = null, setExporting = { _, _ -> },
            export = { info, _ ->
                exportWithPinnedVoice("piper:ryan", { voice }, { changed = true }) {
                    // The user picks another voice just as the last chapter finishes.
                    if (info.chapterId == "c2") voice = "google:freya"
                    true
                }
            },
            onEachComplete = { completed += it }
        )
        assertEquals(2, r.saved)
        assertEquals(listOf("c1", "c2"), completed)
        assertEquals(false, changed)
    }

    @Test fun `a voice change between chapters stops the run after counting the finished ones`() {
        var voice = "piper:ryan"
        var changed = false
        val completed = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                runBulkExport(
                    infos(3), emptySet(), loadContent = null, setExporting = { _, _ -> },
                    export = { info, _ ->
                        exportWithPinnedVoice("piper:ryan", { voice }, { changed = true }) {
                            if (info.chapterId == "c1") voice = "google:freya"
                            true
                        }
                    },
                    onEachComplete = { completed += it }
                )
            }
        }
        assertEquals(listOf("c1"), completed)
        assertEquals(true, changed)
    }
}
