package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity as Row
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity as Job
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** Text of one chapter. [text] null = the chapter has no content (yet): the row waits (WAITING_CONTENT). */
data class LoadedChapter(val text: String?, val number: Int? = null)

/**
 * Fetches a chapter just before it is rendered (lazy, so a 1000-chapter book never holds its text in memory).
 * Implementations may download a missing chapter first (auto-export, T12) and return null if that did not work.
 * Throwing means a transient failure; three in a row park the job.
 */
fun interface ChapterTextLoader {
    suspend fun load(novelId: String, chapterId: String): LoadedChapter
}

/** Cover JPEG (<= 1000 px) for the book, or null. Called at most once per run, only for per-chapter formats. */
fun interface CoverLoader {
    suspend fun load(novelId: String): ByteArray?
}

/** What the book assembler (T8b) gets once every chapter row is DONE or SKIPPED_EMPTY. */
data class AssemblyRequest(
    val job: Job,
    val spec: ExportSpec,
    /** DONE rows in reading order. M4B: `fileUri` is the absolute path of the local AAC segment. WAV merge: a target URI. */
    val chapters: List<Row>,
    val target: OutputTarget,
    val stop: StopSignal,
    /** Call before each volume (1-based) so progress/notification can say "part 1 of 2". */
    val onPart: suspend (part: Int, parts: Int) -> Unit,
)

/**
 * Hook for T8b `BookAssembler`: remuxes segments into M4B volumes (or merges WAVs), writes tags and returns the finished
 * outputs (volume >= 1). Called for [ExportFormat.M4B_BOOK] and for WAV with `mergeWav`. May throw like the runner's
 * steps (storage full etc. are mapped to waits). Must poll `stop`.
 */
fun interface BookAssembly {
    suspend fun assemble(request: AssemblyRequest): List<ExportOutput>
}

/**
 * Runs one export job from its persisted chapter rows to completion (design §4). Persists statuses and counters
 * itself through the DAO ([JobOutcome.Done] -> DONE, Waiting -> WAITING or PAUSED for USER, Failed -> FAILED).
 *
 * Voice pinning: the voice is opened once from the job's spec, never from the reader's engine; if the model is gone
 * (at open, or mid-job) the job parks as WAITING(VOICE_MISSING) with checkpoints kept.
 * On [CancellationException] the job row is left as it is (RUNNING); the queue owner resets it (T9).
 */
class ExportJobRunner(
    private val dao: AudioExportDao,
    private val synths: SynthFactory,
    private val encoders: EncoderFactory,
    private val segments: SegmentStore,
    private val targets: (OutputSpec) -> OutputTarget,
    private val chapterText: ChapterTextLoader,
    private val covers: CoverLoader = CoverLoader { null },
    private val assembly: BookAssembly? = null,
    private val tagger: ChapterTagger = DefaultChapterTagger,
    private val clock: () -> Long = System::currentTimeMillis,
    private val today: () -> String = { java.time.LocalDate.now().toString() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : JobRunner {

    override suspend fun run(jobId: String, hooks: ExportHooks, stop: StopSignal): JobOutcome {
        val job = dao.getJob(jobId) ?: return JobOutcome.Failed("Export job not found")
        val outcome = try {
            execute(job, hooks, stop)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.toOutcome()
        }
        if (outcome !is JobOutcome.Done) {
            withContext(NonCancellable) {
                persistStopped(jobId, outcome)
                safe { hooks.onJobStopped(jobId, job.title, outcome) }
            }
        }
        return outcome
    }

    private fun Throwable.toOutcome(): JobOutcome {
        toWaitReason()?.let { return JobOutcome.Waiting(it, message) }
        return when (this) {
            is RenderStopped -> JobOutcome.Waiting(reason)
            is StoragePermissionRequired -> JobOutcome.Waiting(ExportWaitReason.USER, message ?: "Storage permission is required")
            else -> JobOutcome.Failed(message ?: javaClass.simpleName)
        }
    }

    private suspend fun persistStopped(jobId: String, o: JobOutcome) {
        when (o) {
            is JobOutcome.Waiting -> {
                if (o.reason == ExportWaitReason.USER) dao.setStatus(jobId, Job.STATUS_PAUSED, o.reason.name, o.message)
                else dao.setStatus(jobId, Job.STATUS_WAITING, o.reason.name, o.message)
            }
            is JobOutcome.Failed -> {
                dao.setStatus(jobId, Job.STATUS_FAILED, null, o.message)
                dao.getJob(jobId)?.let { dao.updateJob(it.copy(finishedAt = clock())) }
            }
            JobOutcome.Done -> Unit
        }
    }

    private suspend fun execute(job0: Job, hooks: ExportHooks, stop: StopSignal): JobOutcome {
        val jobId = job0.id
        val spec = ExportSpec.fromJson(job0.specJson) ?: return JobOutcome.Failed("The export settings could not be read")
        val rows0 = dao.getChapters(jobId)
        if (rows0.isEmpty()) return JobOutcome.Failed("There are no chapters to export")
        val isBook = spec.format == ExportFormat.M4B_BOOK
        val target = targets(spec.output)
        target.sweepTemps(jobId)

        val fp = ExportSpecHash.fingerprint(spec)
        val plan = ResumePlanner.plan(rows0, fp) { r ->
            val uri = r.fileUri ?: return@plan false
            if (isBook) File(uri).let { it.isFile && it.length() > 0 } else target.exists(uri)
        }

        // Discard invalid outputs and every partial segment of a chapter we are about to redo.
        for (r in plan.stale) deleteOutput(r.fileUri, isBook, target)
        val state = LinkedHashMap<String, Row>()
        rows0.forEach { state[it.chapterId] = it }
        for (r in plan.todo) {
            deleteStaged(jobId, r.chapterId)
            if (r.status != Row.CHAPTER_PENDING || r.fileUri != null || r.specHash != null) {
                val reset = r.copy(status = Row.CHAPTER_PENDING, fileUri = null, durationMs = null, sampleRate = null, bytes = null, specHash = null, error = null)
                state[r.chapterId] = reset
                dao.updateChapter(reset)
            }
        }

        dao.getJob(jobId)?.let {
            dao.updateJob(it.copy(status = Job.STATUS_RUNNING, waitReason = null, error = null, startedAt = it.startedAt ?: clock()))
        }
        stop.stopRequested()?.let { return JobOutcome.Waiting(it) }

        suspend fun saveCounters(charsAdd: Long = 0, synthAdd: Long = 0) {
            val j = dao.getJob(jobId) ?: return
            val done = state.values.filter { it.status == Row.CHAPTER_DONE || it.status == Row.CHAPTER_SKIPPED_EMPTY }
            dao.updateJob(
                j.copy(
                    totalChapters = state.size,
                    doneChapters = done.size,
                    doneChars = j.doneChars + charsAdd,
                    synthMsSpent = j.synthMsSpent + synthAdd,
                    audioMsDone = done.sumOf { it.durationMs ?: 0L },
                ),
            )
        }
        saveCounters()

        var synth: ExportSynth? = null
        try {
            var renderer: ChapterRenderer? = null
            var cover: ByteArray? = null
            var coverLoaded = false
            val taken = if (plan.todo.isNotEmpty() && !isBook) {
                target.existingNames(NamingPattern.sanitize(job0.title)).toMutableSet()
            } else mutableSetOf()
            var lastProgress = Long.MIN_VALUE
            var loadFailures = 0
            var chapterFailures = 0
            var firstError: String? = null
            var charsDone = job0.doneChars
            var synthDone = job0.synthMsSpent

            for (row in plan.todo) {
                currentCoroutineContext().ensureActive()
                stop.stopRequested()?.let { return JobOutcome.Waiting(it) }

                val now = clock()
                if (lastProgress == Long.MIN_VALUE || now - lastProgress >= PROGRESS_INTERVAL_MS) {
                    lastProgress = now
                    val j = dao.getJob(jobId)
                    val remaining = (j?.totalChars ?: 0L) - charsDone
                    val eta = if ((j?.totalChars ?: 0L) > 0) ExportEstimator.remainingSeconds(remaining, charsDone, synthDone) else null
                    safe {
                        hooks.onProgress(
                            JobProgress(jobId, job0.title, doneCount(state), state.size, row.title, eta),
                        )
                    }
                }

                val loaded = try {
                    chapterText.load(job0.novelId, row.chapterId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    loadFailures++
                    val r = row.copy(status = Row.CHAPTER_WAITING_CONTENT, error = e.message ?: e.javaClass.simpleName)
                    state[row.chapterId] = r; dao.updateChapter(r)
                    if (loadFailures >= MAX_LOAD_FAILURES) {
                        return JobOutcome.Waiting(
                            ExportWaitReason.CONTENT,
                            "Could not load chapter text ($loadFailures in a row): ${e.message ?: e.javaClass.simpleName}",
                        )
                    }
                    continue
                }
                loadFailures = 0
                val text = loaded.text
                if (text == null) {
                    val r = row.copy(status = Row.CHAPTER_WAITING_CONTENT, error = "Chapter has no text yet")
                    state[row.chapterId] = r; dao.updateChapter(r)
                    continue
                }

                if (renderer == null) {
                    val s = try { synths.open(spec.voice) } catch (e: CancellationException) { throw e }
                    synth = s
                    renderer = ChapterRenderer(s, encoders, segments, target, tagger, clock)
                }
                if (!isBook && !coverLoaded) {
                    coverLoaded = true
                    if (spec.meta.coverSource == CoverSource.NOVEL) cover = runCatching { covers.load(job0.novelId) }.getOrNull()
                }

                val fileName = if (isBook) "" else NamingPattern.uniqueName(
                    NamingPattern.render(
                        spec.naming.chapterPattern,
                        NamingPattern.Values(
                            book = job0.title, author = spec.meta.author, n = row.ord, chapter = row.title,
                            voice = spec.voice.label, date = today(),
                        ),
                    ),
                    taken,
                )
                val tags = AudioTags(
                    title = row.title,
                    album = spec.meta.title.ifBlank { job0.title },
                    artist = spec.meta.author,
                    narrator = spec.meta.narrator.ifBlank { spec.voice.label },
                    trackNumber = row.ord,
                    year = spec.meta.year,
                    genre = spec.meta.genre,
                    coverJpeg = cover,
                )
                val req = ChapterRenderer.Request(
                    jobId, row.chapterId, row.title, loaded.number, job0.title, text, spec, fp, tags, fileName,
                )
                val result = try {
                    val rr = renderer
                    withContext(io) { rr.render(req, stop) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is RenderStopped || e.toWaitReason() != null || e is StoragePermissionRequired) throw e
                    chapterFailures++
                    if (firstError == null) firstError = "${row.title}: ${e.message ?: e.javaClass.simpleName}"
                    val r = row.copy(status = Row.CHAPTER_FAILED, error = e.message ?: e.javaClass.simpleName)
                    state[row.chapterId] = r; dao.updateChapter(r)
                    if (chapterFailures >= MAX_CHAPTER_FAILURES) {
                        return JobOutcome.Failed("$chapterFailures chapters failed in a row. First: $firstError")
                    }
                    continue
                }
                chapterFailures = 0
                val done = when (result) {
                    is ChapterRenderer.Result.Rendered -> {
                        if (!isBook) taken += fileName
                        charsDone += result.chars; synthDone += result.synthMs
                        row.copy(
                            status = Row.CHAPTER_DONE, fileUri = result.fileUri, durationMs = result.durationMs,
                            sampleRate = result.sampleRate, bytes = result.bytes, specHash = result.specHash, error = null,
                        )
                    }
                    is ChapterRenderer.Result.Empty ->
                        row.copy(status = Row.CHAPTER_SKIPPED_EMPTY, specHash = result.specHash, error = null)
                }
                state[row.chapterId] = done
                dao.updateChapter(done)
                val rendered = result as? ChapterRenderer.Result.Rendered
                saveCounters(rendered?.chars?.toLong() ?: 0, rendered?.synthMs ?: 0)
                safe { hooks.onChapterDone(jobId, row.chapterId, row.ord) }
            }

            val waiting = state.values.count { it.status == Row.CHAPTER_WAITING_CONTENT }
            if (waiting > 0) {
                return JobOutcome.Waiting(
                    ExportWaitReason.CONTENT,
                    "$waiting chapter${if (waiting == 1) " has" else "s have"} no text yet",
                )
            }
            val failed = state.values.filter { it.status == Row.CHAPTER_FAILED }
            if (failed.isNotEmpty()) {
                return JobOutcome.Failed("${failed.size} chapters could not be made. First: ${failed.first().title}: ${failed.first().error}")
            }
            val finished = state.values.sortedBy { it.ord }.filter { it.status == Row.CHAPTER_DONE }
            if (finished.isEmpty()) return JobOutcome.Failed("None of the chapters has anything to read aloud")

            val needsAssembly = isBook || (spec.format == ExportFormat.WAV_CHAPTERS && spec.mergeWav)
            val outputs = if (needsAssembly) {
                val a = assembly ?: return JobOutcome.Failed("Building the audiobook is not available")
                dao.setStatus(jobId, Job.STATUS_ASSEMBLING, null, null)
                val j = dao.getJob(jobId) ?: job0
                safe { hooks.onProgress(JobProgress(jobId, job0.title, finished.size, state.size, null, null, assembling = true)) }
                a.assemble(
                    AssemblyRequest(j, spec, finished, target, stop) { part, parts ->
                        safe {
                            hooks.onProgress(
                                JobProgress(jobId, job0.title, finished.size, state.size, null, null, true, part, parts),
                            )
                        }
                    },
                )
            } else {
                finished.map { ExportOutput(it.fileUri!!, 0, it.ord, it.ord, it.bytes ?: 0L) }
            }

            dao.getJob(jobId)?.let {
                dao.updateJob(
                    it.copy(
                        status = Job.STATUS_DONE, waitReason = null, error = null, finishedAt = clock(),
                        outputsJson = ExportOutput.listToJson(outputs),
                    ),
                )
            }
            if (isBook) segments.delete(jobId)
            safe { hooks.onJobDone(jobId, job0.title, spec, outputs) }
            return JobOutcome.Done
        } finally {
            synth?.let { runCatching { it.close() } }
            target.sweepTemps(jobId)
        }
    }

    private fun doneCount(state: Map<String, Row>) =
        state.values.count { it.status == Row.CHAPTER_DONE || it.status == Row.CHAPTER_SKIPPED_EMPTY }

    private fun deleteOutput(uri: String?, isBook: Boolean, target: OutputTarget) {
        if (uri == null) return
        runCatching { if (isBook) File(uri).delete() else target.delete(uri) }
    }

    private fun deleteStaged(jobId: String, chapterId: String) {
        val f = segments.segmentFile(jobId, chapterId)
        f.delete(); File(f.path + ".pcm").delete(); File(f.path + ".pol").delete()
    }

    private suspend fun safe(block: suspend () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    companion object {
        const val MAX_LOAD_FAILURES = 3
        const val MAX_CHAPTER_FAILURES = 3
        const val PROGRESS_INTERVAL_MS = 2000L
    }
}
