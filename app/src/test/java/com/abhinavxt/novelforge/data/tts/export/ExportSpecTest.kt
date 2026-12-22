package com.abhinavxt.novelforge.data.tts.export

import org.junit.Assert.*
import org.junit.Test

class ExportSpecTest {
    @Test fun roundTripPreservesEverything() {
        val spec = ExportSpec(
            voice = VoiceSpec(ExportEngine.SYSTEM, "m", 3, "en-us-x", "k", "{\"a\":1}", 1.2f, 0.9f, 100, 700, "Ryan"),
            chapters = ChapterSelection(SelectionMode.IDS, ids = listOf("a", "b")),
            format = ExportFormat.MP3_CHAPTERS, keepChapterFiles = true, bitrateKbps = 128,
            cleanup = CleanupOptions(skipTranslatorNotes = true),
            polish = PolishOptions(trimSilence = true),
            output = OutputSpec(OutputKind.SAF, "content://tree/x"),
            naming = NamingSpec("{n:000} {chapter}", "{chapter}"),
            meta = ExportMeta("T", "A", "N", 2020, "Fantasy", CoverSource.NONE),
        )
        assertEquals(spec, ExportSpec.fromJson(spec.toJson()))
    }

    @Test fun defaultsAreM4bAt64() {
        val s = ExportSpec()
        assertEquals(ExportFormat.M4B_BOOK, s.format)
        assertEquals(64, s.bitrateKbps)
        assertEquals(s, ExportSpec.fromJson(s.toJson()))
    }

    @Test fun badInputReturnsNull() {
        assertNull(ExportSpec.fromJson(null))
        assertNull(ExportSpec.fromJson(""))
        assertNull(ExportSpec.fromJson("{not json"))
        assertNull(ExportSpec.fromJson("{\"v\":99}"))
    }

    @Test fun selection() {
        val r = ChapterSelection(SelectionMode.RANGE, 3, 5)
        assertFalse(r.includes(2, "x")); assertTrue(r.includes(3, "x")); assertTrue(r.includes(5, "x")); assertFalse(r.includes(6, "x"))
        assertTrue(ChapterSelection().includes(99, "x"))
        assertTrue(ChapterSelection(SelectionMode.IDS, ids = listOf("q")).includes(1, "q"))
    }

    @Test fun formatExtensions() {
        assertEquals("m4b", ExportFormat.M4B_BOOK.extension)
        assertTrue(ExportFormat.MP3_CHAPTERS.perChapter)
        assertFalse(ExportFormat.M4B_BOOK.perChapter)
    }
}
