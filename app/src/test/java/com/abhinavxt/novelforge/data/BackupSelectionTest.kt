package com.abhinavxt.novelforge.data

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSelectionTest {
    private fun full() = BackupData(
        novels = emptyList(), chapters = emptyList(), readingProgress = emptyList(),
        readerSettings = ReaderSettingsBackup(16, "DARK", 1.6f, "SERIF"),
        ttsSettings = TTSSettingsBackup(1f, 1f, null, 0, 0, 1f),
        bookmarks = listOf(BookmarkBackup(1, "n", "c", "u", 1, "t", 0, "s", null, 0)),
        pronunciationEntries = listOf(PronunciationBackup("a", "b")),
        readingStats = listOf(ReadingStatBackup("n", "c", 1, 1, 1)),
        textReplacements = listOf(TextReplacementBackup(null, "a", "b")),
        vocabulary = listOf(VocabularyBackup("w", "d", null, null, null, null, 0, 0, 0)),
        glossary = listOf(GlossaryBackup("n", "s", "t", "")),
        categories = listOf(CategoryBackup(1, "c")),
        categoryLinks = listOf(CategoryLinkBackup("n", 1))
    )

    private fun present(d: BackupData) = mapOf(
        BackupSection.CATEGORIES to (d.categories != null && d.categoryLinks != null),
        BackupSection.BOOKMARKS to (d.bookmarks != null),
        BackupSection.READING_STATS to (d.readingStats != null),
        BackupSection.SETTINGS to (d.readerSettings != null && d.ttsSettings != null),
        BackupSection.PRONUNCIATION to (d.pronunciationEntries != null && d.textReplacements != null),
        BackupSection.GLOSSARY to (d.glossary != null),
        BackupSection.VOCABULARY to (d.vocabulary != null)
    )

    @Test fun allKeepsEverything() {
        val f = full()
        assertEquals(f, applySelection(f, BackupSelection.ALL))
    }

    @Test fun eachSectionOffAffectsOnlyItself() {
        for (off in BackupSection.values()) {
            val out = applySelection(full(), BackupSelection.ALL.toggled(off, false))
            present(out).forEach { (s, p) -> assertEquals("$off off, $s", s != off, p) }
        }
    }

    @Test fun eachSectionOnAloneKeepsOnlyItself() {
        for (on in BackupSection.values()) {
            val out = applySelection(full(), BackupSelection(setOf(on)))
            present(out).forEach { (s, p) -> assertEquals("$on only, $s", s == on, p) }
        }
    }

    @Test fun libraryAlwaysKept() {
        val out = applySelection(full(), BackupSelection(emptySet()))
        assertNotNull(out.novels); assertNotNull(out.chapters); assertNotNull(out.readingProgress)
    }

    @Test fun jsonRoundTripOfPartialBackupHasNullSections() {
        val gson = Gson()
        val out = gson.fromJson(
            gson.toJson(applySelection(full(), BackupSelection(setOf(BackupSection.BOOKMARKS)))),
            BackupData::class.java
        )
        assertEquals(1, out.bookmarks?.size)
        assertNull(out.categories); assertNull(out.vocabulary); assertNull(out.glossary)
        assertEquals(mapOf(BackupSection.BOOKMARKS to 1), sectionCounts(out))
    }

    @Test fun oldFormatBackupParsesWithAbsentSections() {
        val old = """{"version":1,"createdAt":1,"novels":[],"chapters":[],"readingProgress":[]}"""
        val out = Gson().fromJson(old, BackupData::class.java)
        assertTrue(sectionCounts(out).isEmpty())
        assertNull(out.categories)
        assertNull(out.bookmarks)
    }

    @Test fun countsReflectContent() {
        val c = sectionCounts(full())
        assertEquals(7, c.size)
        assertEquals(2, c[BackupSection.PRONUNCIATION])
        assertEquals(2, c[BackupSection.SETTINGS])
    }
}
