package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.database.NovelExportRow
import com.abhinavxt.novelforge.data.tts.NothingToExport

/**
 * The book page's quick exports ("Export", "Range", one chapter's audio button): which chapters a tap puts on the export
 * queue, the spec it uses, and what the page shows of the queue. Pure, so it unit-tests without Android.
 */
object QuickExport {
    sealed interface Request {
        /** The whole book. */
        data object Whole : Request
        /** List positions [from]..[to] (1-based, as the Range dialog shows them). */
        data class Range(val from: Int, val to: Int) : Request
        data class Single(val chapterId: String) : Request
    }

    /** What to queue: [positions] are 1-based list positions in reading order. [nothing] says why there is nothing to do. */
    data class Plan(val positions: List<Int>, val selection: ChapterSelection, val nothing: NothingToExport?)

    /** The format a request produces: the whole book follows the saved settings (M4B by default); a range or one chapter makes chapter files. */
    fun formatFor(request: Request, saved: ExportSpec?, chapterFormat: ExportFormat): ExportFormat = when (request) {
        Request.Whole -> saved?.format ?: ExportFormat.M4B_BOOK
        else -> saved?.format?.takeIf { it.perChapter } ?: chapterFormat
    }

    /**
     * Picks the chapters. A book file is always the whole selection; chapter files skip chapters that already have audio
     * for this voice. Nothing is queued twice: chapters on an unfinished job are left out (a book file refuses instead,
     * because a book with holes is not a book).
     */
    fun plan(
        chapters: List<Pair<String, String>>, // (id, title) in list order
        request: Request,
        format: ExportFormat,
        exported: Set<String>,
        queued: Set<String>,
    ): Plan {
        val inScope = chapters.indices.filter { i ->
            when (request) {
                Request.Whole -> true
                is Request.Range -> i + 1 in request.from..request.to
                is Request.Single -> chapters[i].first == request.chapterId
            }
        }
        fun none(why: NothingToExport) = Plan(emptyList(), ChapterSelection(), why)
        if (inScope.isEmpty()) return none(NothingToExport.NONE_IN_RANGE)
        if (!format.perChapter) {
            if (inScope.any { chapters[it].first in queued }) return none(NothingToExport.ALREADY_QUEUED)
            val all = inScope.map { it + 1 }
            val whole = request == Request.Whole
            return Plan(all, if (whole) ChapterSelection() else ChapterSelection(SelectionMode.RANGE, all.first(), all.last()), null)
        }
        val fresh = inScope.filter { i ->
            val id = chapters[i].first
            id !in queued && (request is Request.Single || id !in exported)
        }
        if (fresh.isEmpty()) {
            return none(if (inScope.any { chapters[it].first in queued }) NothingToExport.ALREADY_QUEUED else NothingToExport.ALL_DONE)
        }
        val positions = fresh.map { it + 1 }
        return Plan(positions, ChapterSelection(SelectionMode.IDS, ids = fresh.map { chapters[it].first }), null)
    }

    /**
     * The spec for a quick export: the book's saved settings if it has any, otherwise defaults, with the reader's current
     * [voice] (the picker on the book page decides the voice) and the chosen [selection] and [format].
     */
    fun buildSpec(
        saved: ExportSpec?,
        voice: VoiceSpec,
        selection: ChapterSelection,
        format: ExportFormat,
        title: String,
        author: String,
    ): ExportSpec {
        val base = saved ?: ExportSpec()
        val v = if (saved == null) voice else voice.copy(
            speed = saved.voice.speed, pitch = saved.voice.pitch,
            sentencePauseMs = saved.voice.sentencePauseMs, paragraphPauseMs = saved.voice.paragraphPauseMs,
        )
        val m = base.meta
        // A narrator typed in by the user is kept; one that was just the old voice's name follows the voice.
        val narrator = if (m.narrator.isBlank() || m.narrator == saved?.voice?.label) v.label else m.narrator
        return base.copy(
            voice = v, chapters = selection, format = format,
            meta = m.copy(title = m.title.ifBlank { title }, author = m.author.ifBlank { author }, narrator = narrator),
        )
    }

    /** What the job queue says about one book. */
    data class Status(
        /** Chapters with audio from a queue job (for the current voice). */
        val exported: Set<String> = emptySet(),
        /** Chapters waiting on, or being made by, an unfinished job. */
        val queued: Set<String> = emptySet(),
        val activity: Activity? = null,
    )

    enum class Phase { QUEUED, RUNNING, ASSEMBLING, PAUSED }

    /** Progress of the book's unfinished jobs together. */
    data class Activity(val phase: Phase, val done: Int, val total: Int)

    /**
     * Reads [rows] and [jobs] of one book. A chapter counts as exported when its row is DONE and either its job is DONE
     * (the book file exists) or the job makes chapter files (each is on disk as soon as its row is DONE); a chapter skipped
     * for having no text counts once its job is DONE. Only jobs made with [voiceLabel] count (null: any voice).
     */
    fun status(rows: List<NovelExportRow>, jobs: List<AudioExportJobEntity>, voiceLabel: String?): Status {
        val specs = HashMap<String, ExportSpec?>()
        fun specOf(id: String): ExportSpec? = specs.getOrPut(id) { jobs.firstOrNull { it.id == id }?.let { ExportSpec.fromJson(it.specJson) } }
        val exported = HashSet<String>()
        val queued = HashSet<String>()
        for (r in rows) {
            val jobDone = r.jobStatus == AudioExportJobEntity.STATUS_DONE || r.jobStatus == AudioExportJobEntity.STATUS_ARCHIVED
            when {
                r.jobStatus in AudioExportJobEntity.ACTIVE_STATUSES &&
                    (r.chapterStatus == AudioExportChapterEntity.CHAPTER_PENDING ||
                        r.chapterStatus == AudioExportChapterEntity.CHAPTER_WAITING_CONTENT) -> queued += r.chapterId
                r.chapterStatus == AudioExportChapterEntity.CHAPTER_DONE ||
                    (jobDone && r.chapterStatus == AudioExportChapterEntity.CHAPTER_SKIPPED_EMPTY) -> {
                    val spec = specOf(r.jobId) ?: continue
                    if ((jobDone || spec.format.perChapter) && (voiceLabel == null || spec.voice.label == voiceLabel)) exported += r.chapterId
                }
            }
        }
        val active = jobs.filter { it.status in AudioExportJobEntity.ACTIVE_STATUSES }
        val activity = if (active.isEmpty()) null else Activity(
            phase = when {
                active.any { it.status == AudioExportJobEntity.STATUS_RUNNING } -> Phase.RUNNING
                active.any { it.status == AudioExportJobEntity.STATUS_ASSEMBLING } -> Phase.ASSEMBLING
                active.any { it.status == AudioExportJobEntity.STATUS_QUEUED } -> Phase.QUEUED
                else -> Phase.PAUSED
            },
            done = active.sumOf { it.doneChapters }, total = active.sumOf { it.totalChapters },
        )
        return Status(exported, queued, activity)
    }

    /** What happened to a job the page was watching. */
    sealed interface Outcome {
        data class Finished(val chapters: Int) : Outcome
        data class Failed(val error: String?) : Outcome
        data class Waiting(val reason: String?) : Outcome
    }

    /**
     * The message for a job whose status went from [before] to [job]'s current one, or null when there is nothing to say
     * (no change, a pause the user asked for, a cancel, or a job that was already finished when the page opened).
     */
    fun outcome(before: String?, job: AudioExportJobEntity): Outcome? {
        if (before == null || before == job.status || before !in AudioExportJobEntity.ACTIVE_STATUSES) return null
        return when (job.status) {
            AudioExportJobEntity.STATUS_DONE -> Outcome.Finished(job.doneChapters.coerceAtLeast(job.totalChapters))
            AudioExportJobEntity.STATUS_FAILED -> Outcome.Failed(job.error)
            AudioExportJobEntity.STATUS_WAITING ->
                if (job.waitReason == ExportWaitReason.CONSTRAINTS.name || job.waitReason == ExportWaitReason.TIME_LIMIT.name) null
                else Outcome.Waiting(job.waitReason)
            else -> null
        }
    }
}
