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

    private fun json(mut: (com.google.gson.JsonObject) -> Unit): String {
        val o = com.google.gson.JsonParser.parseString(ExportSpec().toJson()).asJsonObject
        mut(o); return o.toString()
    }

    @Test fun nullsAndUnknownEnumsRejected() {
        assertNull(ExportSpec.fromJson(json { it.add("voice", com.google.gson.JsonNull.INSTANCE) }))
        assertNull(ExportSpec.fromJson(json { it.addProperty("format", "FLAC") }))
        assertEquals(ExportFormat.M4B_BOOK, ExportSpec.fromJson(json { it.remove("format") })!!.format) // absent = default
        assertNull(ExportSpec.fromJson(json { it.getAsJsonObject("voice").addProperty("engine", "BOGUS") }))
        assertNull(ExportSpec.fromJson(json { it.getAsJsonObject("chapters").addProperty("mode", "NOPE") }))
        assertNull(ExportSpec.fromJson(json { it.getAsJsonObject("output").addProperty("kind", "NOPE") }))
        assertNull(ExportSpec.fromJson(json {
            val c = it.getAsJsonObject("chapters"); c.addProperty("mode", "IDS")
            val a = com.google.gson.JsonArray(); a.add("x"); a.add(com.google.gson.JsonNull.INSTANCE); c.add("ids", a)
        }))
    }

    @Test fun numbersCoerced() {
        val s = ExportSpec.fromJson(json {
            it.addProperty("bitrateKbps", 9999)
            val v = it.getAsJsonObject("voice"); v.addProperty("speed", 100); v.addProperty("pitch", 0)
            v.addProperty("sentencePauseMs", -5); v.addProperty("paragraphPauseMs", -1)
        })!!
        assertEquals(320, s.bitrateKbps); assertEquals(4f, s.voice.speed); assertEquals(0.25f, s.voice.pitch)
        assertEquals(0, s.voice.sentencePauseMs); assertEquals(0, s.voice.paragraphPauseMs)
        assertEquals(8, ExportSpec.fromJson(json { it.addProperty("bitrateKbps", 1) })!!.bitrateKbps)
    }

    @Test fun nullStringsCoerced() {
        val s = ExportSpec.fromJson(json {
            it.getAsJsonObject("meta").add("title", com.google.gson.JsonNull.INSTANCE)
            it.getAsJsonObject("naming").add("bookPattern", com.google.gson.JsonNull.INSTANCE)
        })!!
        assertEquals("", s.meta.title); assertEquals(NamingPattern.DEFAULT_BOOK, s.naming.bookPattern)
    }

    @Test fun rangeAndSafValidated() {
        fun range(f: Int, t: Int) = json { val c = it.getAsJsonObject("chapters"); c.addProperty("mode", "RANGE"); c.addProperty("from", f); c.addProperty("to", t) }
        assertNull(ExportSpec.fromJson(range(5, 3)))
        assertNull(ExportSpec.fromJson(range(0, 3)))
        assertNotNull(ExportSpec.fromJson(range(3, 3)))
        assertNull(ExportSpec.fromJson(json { it.getAsJsonObject("output").addProperty("kind", "SAF") }))
        assertNotNull(ExportSpec.fromJson(json { val o = it.getAsJsonObject("output"); o.addProperty("kind", "SAF"); o.addProperty("treeUri", "content://t") }))
    }
}
