package com.abhinavxt.novelforge.data.tts

import org.junit.Assert.assertEquals
import org.junit.Test

/** Chapters exported by versions before the export queue have no queue record; they are found by file name. */
class LegacyExportScanTest {
    private val chapters = listOf("c1" to "Chapter 1", "c2" to "Chapter 2: The Gate", "c3" to "Chapter 3")
    private val files = setOf("Chapter_1_Amy__Low_", "Chapter_2__The_Gate_Amy__Low_", "Chapter_3_Ryan")

    @Test fun `a file of the current voice marks its chapter as exported`() {
        assertEquals(setOf("c1", "c2"), AudioExporter.legacyMatches(files, chapters, "Amy (Low)"))
    }

    @Test fun `without a voice any voice counts`() {
        assertEquals(setOf("c1", "c2", "c3"), AudioExporter.legacyMatches(files, chapters, null))
    }

    @Test fun `titles with punctuation match the way the exported file was named`() {
        assertEquals(setOf("c2"), AudioExporter.legacyMatches(setOf("Chapter_2__The_Gate_Ryan"), chapters, "Ryan"))
    }

    @Test fun `no files means nothing is exported`() {
        assertEquals(emptySet<String>(), AudioExporter.legacyMatches(emptySet(), chapters, "Amy"))
    }
}
