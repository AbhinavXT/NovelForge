package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.tts.AudioExporter
import org.junit.Assert.*
import org.junit.Test

class NamingPatternTest {
    @Test fun defaultChapterMatchesLegacy() {
        val title = "Chapter 1: The Start?"; val voice = "en_US-ryan (high)"
        val legacy = AudioExporter.sanitizeName(title) + "_" + AudioExporter.sanitizeName(voice)
        val new = NamingPattern.render(NamingPattern.DEFAULT_CHAPTER, NamingPattern.Values(chapter = title, voice = voice))
        assertEquals(legacy, new)
    }

    @Test fun defaultBookMatchesLegacySingleAndMultiPart() {
        val book = "My Novel: Vol/1"
        val base = AudioExporter.sanitizeName(book) + "_audiobook"
        assertEquals(base, NamingPattern.render(NamingPattern.DEFAULT_BOOK, NamingPattern.Values(book = book)))
        assertEquals("$base - Part 2", NamingPattern.render(NamingPattern.DEFAULT_BOOK, NamingPattern.Values(book = book, part = 2)))
    }

    @Test fun paddedNumberAndTokens() {
        val v = NamingPattern.Values(book = "B", author = "Au Thor", n = 7, chapter = "Ch", voice = "V", date = "2026-12-22")
        assertEquals("007 - Ch - Au_Thor - 2026-12-22", NamingPattern.render("{n:000} - {chapter} - {author} - {date}", v))
        assertEquals("7", NamingPattern.render("{n}", v))
    }

    @Test fun literalIllegalCharsReplacedAndNeverBlank() {
        assertEquals("a_b", NamingPattern.render("a/b", NamingPattern.Values()))
        assertEquals("Bk", NamingPattern.render("{chapter}", NamingPattern.Values(book = "Bk")))
        assertEquals("audio", NamingPattern.render("{chapter}", NamingPattern.Values()))
    }

    @Test fun unknownTokensReported() {
        assertEquals(listOf("foo"), NamingPattern.unknownTokens("{book} {foo} {foo}"))
        assertTrue(NamingPattern.unknownTokens(NamingPattern.DEFAULT_BOOK).isEmpty())
    }

    @Test fun collisionsGetSuffix() {
        assertEquals("a", NamingPattern.uniqueName("a", setOf("b")))
        assertEquals("a (2)", NamingPattern.uniqueName("a", setOf("A")))
        assertEquals("a (3)", NamingPattern.uniqueName("a", setOf("a", "a (2)")))
    }
}
