package com.abhinavxt.novelforge.data.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExportChapterPickingTest {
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

    @Test fun `no range selects every chapter that is not exported`() {
        val picked = selectChaptersToExport(book, { it.id }, setOf("c1", "c6"))
        assertEquals(listOf("c2", "c3", "c4", "c5"), picked.map { it.id })
    }
}

class ResolveCurrentVoiceTest {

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

    @Test fun `picking a voice persists the active engine with it`() {
        val saved = com.abhinavxt.novelforge.data.TTSSettings(engineId = "sherpa_onnx", voiceName = ryan.id)
        val after = com.abhinavxt.novelforge.data.settingsAfterVoicePick(saved, freya.id, "google_tts")
        assertEquals("google_tts", after.engineId)
        assertEquals(freya.id, after.voiceName)
    }

    @Test fun `an unknown saved engine id is read as the system engine`() {
        assertEquals("google_tts", com.abhinavxt.novelforge.data.knownEngineId("old_engine"))
        assertEquals("google_tts", com.abhinavxt.novelforge.data.knownEngineId(null))
        assertEquals("sherpa_onnx", com.abhinavxt.novelforge.data.knownEngineId("sherpa_onnx"))
    }
}
