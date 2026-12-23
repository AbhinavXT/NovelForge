package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.database.NovelExportRow
import com.abhinavxt.novelforge.data.tts.NothingToExport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickExportTest {
    private val book = (1..6).map { "c$it" to "Chapter $it" }
    private val voice = VoiceSpec(modelId = "m", label = "Amy")

    private fun plan(r: QuickExport.Request, f: ExportFormat, exported: Set<String> = emptySet(), queued: Set<String> = emptySet()) =
        QuickExport.plan(book, r, f, exported, queued)

    // ── what a tap runs ──

    @Test fun `the whole book is one M4B by default and one range by saved settings`() {
        assertEquals(ExportFormat.M4B_BOOK, QuickExport.formatFor(QuickExport.Request.Whole, null, ExportFormat.WAV_CHAPTERS))
        val saved = ExportSpec(format = ExportFormat.M4A_CHAPTERS)
        assertEquals(ExportFormat.M4A_CHAPTERS, QuickExport.formatFor(QuickExport.Request.Whole, saved, ExportFormat.WAV_CHAPTERS))
    }

    @Test fun `a range or one chapter makes chapter files even when the saved format is a book`() {
        val saved = ExportSpec(format = ExportFormat.M4B_BOOK)
        assertEquals(ExportFormat.WAV_CHAPTERS, QuickExport.formatFor(QuickExport.Request.Range(2, 3), saved, ExportFormat.WAV_CHAPTERS))
        assertEquals(ExportFormat.M4A_CHAPTERS, QuickExport.formatFor(QuickExport.Request.Single("c1"), null, ExportFormat.M4A_CHAPTERS))
        val mp3 = ExportSpec(format = ExportFormat.MP3_CHAPTERS)
        assertEquals(ExportFormat.MP3_CHAPTERS, QuickExport.formatFor(QuickExport.Request.Range(1, 2), mp3, ExportFormat.WAV_CHAPTERS))
    }

    @Test fun `a book file takes every chapter even those already exported as files`() {
        val p = plan(QuickExport.Request.Whole, ExportFormat.M4B_BOOK, exported = setOf("c1", "c2"))
        assertEquals(listOf(1, 2, 3, 4, 5, 6), p.positions)
        assertEquals(SelectionMode.ALL, p.selection.mode)
        assertNull(p.nothing)
    }

    @Test fun `a book file is refused while some of its chapters are already queued`() {
        assertEquals(NothingToExport.ALREADY_QUEUED, plan(QuickExport.Request.Whole, ExportFormat.M4B_BOOK, queued = setOf("c3")).nothing)
    }

    @Test fun `chapter files skip exported and queued chapters and keep list positions`() {
        val p = plan(QuickExport.Request.Range(2, 5), ExportFormat.WAV_CHAPTERS, exported = setOf("c2"), queued = setOf("c4"))
        assertEquals(listOf(3, 5), p.positions)
        assertEquals(SelectionMode.IDS, p.selection.mode)
        assertEquals(listOf("c3", "c5"), p.selection.ids)
    }

    @Test fun `one chapter is made again on request but not twice at once`() {
        assertEquals(listOf(2), plan(QuickExport.Request.Single("c2"), ExportFormat.WAV_CHAPTERS, exported = setOf("c2")).positions)
        assertEquals(NothingToExport.ALREADY_QUEUED, plan(QuickExport.Request.Single("c2"), ExportFormat.WAV_CHAPTERS, queued = setOf("c2")).nothing)
    }

    @Test fun `nothing to run always says why`() {
        assertEquals(NothingToExport.NONE_IN_RANGE, plan(QuickExport.Request.Range(9, 12), ExportFormat.WAV_CHAPTERS).nothing)
        assertEquals(NothingToExport.ALL_DONE, plan(QuickExport.Request.Range(1, 2), ExportFormat.WAV_CHAPTERS, exported = setOf("c1", "c2")).nothing)
        assertEquals(NothingToExport.ALREADY_QUEUED, plan(QuickExport.Request.Range(1, 2), ExportFormat.WAV_CHAPTERS, exported = setOf("c1"), queued = setOf("c2")).nothing)
    }

    // ── the spec ──

    @Test fun `without saved settings the defaults and the current voice are used`() {
        val spec = QuickExport.buildSpec(null, voice, ChapterSelection(), ExportFormat.M4B_BOOK, "Book", "Ann")
        assertEquals(ExportSpec.DEFAULT_BITRATE_KBPS, spec.bitrateKbps)
        assertEquals("Amy", spec.voice.label)
        assertEquals(ExportMeta("Book", "Ann", "Amy"), spec.meta)
    }

    @Test fun `saved settings are kept but the voice is the current one`() {
        val saved = ExportSpec(
            voice = VoiceSpec(modelId = "old", speed = 1.2f, paragraphPauseMs = 900, label = "Old"),
            bitrateKbps = 128, cleanup = CleanupOptions(skipTranslatorNotes = true),
            meta = ExportMeta(title = "My title", narrator = "Old"),
            output = OutputSpec(OutputKind.MEDIASTORE_MUSIC),
        )
        val spec = QuickExport.buildSpec(saved, voice, ChapterSelection(SelectionMode.IDS, ids = listOf("c1")), ExportFormat.WAV_CHAPTERS, "Book", "Ann")
        assertEquals("m", spec.voice.modelId)
        assertEquals(1.2f, spec.voice.speed)
        assertEquals(900, spec.voice.paragraphPauseMs)
        assertEquals(128, spec.bitrateKbps)
        assertTrue(spec.cleanup.skipTranslatorNotes)
        assertEquals("My title", spec.meta.title)
        assertEquals("Amy", spec.meta.narrator)
        assertEquals(ExportFormat.WAV_CHAPTERS, spec.format)
        assertEquals(listOf("c1"), spec.chapters.ids)
    }

    @Test fun `a narrator the user typed is kept`() {
        val saved = ExportSpec(voice = VoiceSpec(label = "Old"), meta = ExportMeta(narrator = "Jo"))
        assertEquals("Jo", QuickExport.buildSpec(saved, voice, ChapterSelection(), ExportFormat.M4B_BOOK, "B", "A").meta.narrator)
    }

    // ── what the queue says about the book ──

    private fun spec(format: ExportFormat, label: String = "Amy") = ExportSpec(voice = VoiceSpec(label = label), format = format).toJson()

    private fun job(id: String, status: String, format: ExportFormat, label: String = "Amy", done: Int = 0, total: Int = 0) =
        AudioExportJobEntity(
            id = id, novelId = "n", title = "B", kind = AudioExportJobEntity.KIND_MANUAL, status = status, position = 0,
            specJson = spec(format, label), totalChapters = total, doneChapters = done,
        )

    private fun row(job: String, chapter: String, ch: String, js: String) = NovelExportRow(job, chapter, ch, js)

    private val DONE = AudioExportChapterEntity.CHAPTER_DONE
    private val PENDING = AudioExportChapterEntity.CHAPTER_PENDING

    @Test fun `chapter files count as exported as soon as their row is done`() {
        val jobs = listOf(job("j", AudioExportJobEntity.STATUS_RUNNING, ExportFormat.WAV_CHAPTERS, done = 1, total = 2))
        val s = QuickExport.status(listOf(row("j", "c1", DONE, "RUNNING"), row("j", "c2", PENDING, "RUNNING")), jobs, "Amy")
        assertEquals(setOf("c1"), s.exported)
        assertEquals(setOf("c2"), s.queued)
        assertEquals(QuickExport.Activity(QuickExport.Phase.RUNNING, 1, 2), s.activity)
    }

    @Test fun `a book counts only once its file exists`() {
        val running = listOf(job("j", AudioExportJobEntity.STATUS_RUNNING, ExportFormat.M4B_BOOK))
        assertEquals(emptySet<String>(), QuickExport.status(listOf(row("j", "c1", DONE, "RUNNING")), running, "Amy").exported)
        val done = listOf(job("j", AudioExportJobEntity.STATUS_DONE, ExportFormat.M4B_BOOK))
        val rows = listOf(row("j", "c1", DONE, "DONE"), row("j", "c2", AudioExportChapterEntity.CHAPTER_SKIPPED_EMPTY, "DONE"))
        val s = QuickExport.status(rows, done, "Amy")
        assertEquals(setOf("c1", "c2"), s.exported)
        assertNull(s.activity)
    }

    @Test fun `audio in another voice does not count`() {
        val jobs = listOf(job("j", AudioExportJobEntity.STATUS_DONE, ExportFormat.M4B_BOOK, label = "Ryan"))
        assertEquals(emptySet<String>(), QuickExport.status(listOf(row("j", "c1", DONE, "DONE")), jobs, "Amy").exported)
        assertEquals(setOf("c1"), QuickExport.status(listOf(row("j", "c1", DONE, "DONE")), jobs, null).exported)
    }

    @Test fun `paused jobs still hold their chapters and show as paused`() {
        val jobs = listOf(job("j", AudioExportJobEntity.STATUS_PAUSED, ExportFormat.WAV_CHAPTERS, total = 3))
        val s = QuickExport.status(listOf(row("j", "c1", PENDING, "PAUSED")), jobs, "Amy")
        assertEquals(setOf("c1"), s.queued)
        assertEquals(QuickExport.Phase.PAUSED, s.activity!!.phase)
    }

    @Test fun `a cancelled job keeps the chapter files it finished and queues nothing`() {
        val jobs = listOf(job("j", AudioExportJobEntity.STATUS_CANCELLED, ExportFormat.WAV_CHAPTERS))
        val s = QuickExport.status(listOf(row("j", "c1", DONE, "CANCELLED"), row("j", "c2", PENDING, "CANCELLED")), jobs, "Amy")
        assertEquals(setOf("c1"), s.exported)
        assertEquals(emptySet<String>(), s.queued)
    }

    // ── messages ──

    private fun withStatus(status: String, wait: String? = null, error: String? = null) =
        job("j", status, ExportFormat.M4B_BOOK, done = 3, total = 3).copy(waitReason = wait, error = error)

    @Test fun `a job that finishes, fails or gets stuck is reported once`() {
        val active = AudioExportJobEntity.STATUS_RUNNING
        assertEquals(QuickExport.Outcome.Finished(3), QuickExport.outcome(active, withStatus(AudioExportJobEntity.STATUS_DONE)))
        assertEquals(QuickExport.Outcome.Failed("x"), QuickExport.outcome(active, withStatus(AudioExportJobEntity.STATUS_FAILED, error = "x")))
        assertEquals(
            QuickExport.Outcome.Waiting("STORAGE_FULL"),
            QuickExport.outcome(active, withStatus(AudioExportJobEntity.STATUS_WAITING, wait = "STORAGE_FULL"))
        )
    }

    @Test fun `nothing is said about unchanged, already finished or user-asked states`() {
        val running = AudioExportJobEntity.STATUS_RUNNING
        assertNull(QuickExport.outcome(null, withStatus(AudioExportJobEntity.STATUS_DONE)))
        assertNull(QuickExport.outcome(AudioExportJobEntity.STATUS_DONE, withStatus(AudioExportJobEntity.STATUS_DONE)))
        assertNull(QuickExport.outcome(running, withStatus(running)))
        assertNull(QuickExport.outcome(running, withStatus(AudioExportJobEntity.STATUS_CANCELLED)))
        assertNull(QuickExport.outcome(running, withStatus(AudioExportJobEntity.STATUS_PAUSED, wait = "USER")))
        assertNull(QuickExport.outcome(running, withStatus(AudioExportJobEntity.STATUS_WAITING, wait = "CONSTRAINTS")))
    }
}
