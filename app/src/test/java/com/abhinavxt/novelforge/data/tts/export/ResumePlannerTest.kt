package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity as Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumePlannerTest {
    private val fp = ExportSpecHash.fingerprint(ExportSpec())

    private fun row(ord: Int, status: String, hash: String? = ExportSpecHash.chapterHash(fp, "x"), uri: String? = "u$ord") =
        Row("j", "c$ord", ord, "T$ord", status, if (status == Row.CHAPTER_DONE) uri else uri.takeIf { status == Row.CHAPTER_FAILED }, specHash = hash)

    @Test
    fun doneWithMatchingHashAndFileIsKept() {
        val p = ResumePlanner.plan(listOf(row(1, Row.CHAPTER_DONE), row(2, Row.CHAPTER_PENDING, null, null)), fp) { true }
        assertEquals(listOf("c1"), p.keep.map { it.chapterId })
        assertEquals(listOf("c2"), p.todo.map { it.chapterId })
        assertTrue(p.stale.isEmpty())
    }

    @Test
    fun resumesAfterKillAtNextChapter() {
        val rows = (1..5).map { if (it <= 3) row(it, Row.CHAPTER_DONE) else row(it, Row.CHAPTER_PENDING, null, null) }
        val p = ResumePlanner.plan(rows.shuffled(), fp) { true }
        assertEquals(listOf(4, 5), p.todo.map { it.ord })
        assertEquals(listOf(1, 2, 3), p.keep.map { it.ord })
    }

    @Test
    fun specChangeRedoesEverythingAndMarksOutputsStale() {
        val other = ExportSpecHash.fingerprint(ExportSpec(voice = VoiceSpec(speed = 1.2f)))
        assertNotEquals(fp, other)
        val p = ResumePlanner.plan(listOf(row(1, Row.CHAPTER_DONE), row(2, Row.CHAPTER_DONE)), other) { true }
        assertEquals(2, p.todo.size)
        assertEquals(2, p.stale.size)
    }

    @Test
    fun missingFileIsRedoneFailedAndWaitingContentRetried() {
        val rows = listOf(
            row(1, Row.CHAPTER_DONE), row(2, Row.CHAPTER_FAILED), row(3, Row.CHAPTER_WAITING_CONTENT, null, null),
            row(4, Row.CHAPTER_SKIPPED_EMPTY, uri = null),
        )
        val p = ResumePlanner.plan(rows, fp) { false }
        assertEquals(listOf(1, 2, 3), p.todo.map { it.ord })
        assertEquals(listOf(4), p.keep.map { it.ord })
    }

    @Test
    fun fingerprintStableAndIgnoresNamingAndM4bTags() {
        assertEquals(fp, ExportSpecHash.fingerprint(ExportSpec()))
        assertEquals(fp, ExportSpecHash.fingerprint(ExportSpec(naming = NamingSpec("{n}", "{n}"), meta = ExportMeta(author = "Z"))))
        val chapters = ExportSpec(format = ExportFormat.M4A_CHAPTERS)
        assertNotEquals(ExportSpecHash.fingerprint(chapters), ExportSpecHash.fingerprint(chapters.copy(meta = ExportMeta(author = "Z"))))
        assertNotEquals(fp, ExportSpecHash.fingerprint(ExportSpec(cleanup = CleanupOptions(announceChapterTitles = false))))
        assertEquals(16, fp.length)
    }
}
