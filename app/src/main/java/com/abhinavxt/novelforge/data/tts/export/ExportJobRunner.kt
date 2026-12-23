package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity as Row
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity as Job
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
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
 * Runs one export job from its persisted chapter rows to completion (design §4). Persists chapter checkpoints, counters
 * and RUNNING/ASSEMBLING itself; the worker (T9) is the single writer of the final status, start/finish times and
 * fires the stop/done hooks from the returned [JobOutcome].
 *
 * Voice pinning: the voice is opened once from the job's spec, never from the reader's engine; if the model is gone
 * (at open, or mid-job) the job parks as WAITING(VOICE_MISSING) with checkpoints kept.
 * On [CancellationException] the job row is left as it is (RUNNING); the worker resets it.
 */
class ExportJobRunner(
    private val dao: AudioExportDao,
    private val synths: SynthFactory,
    private val encoders: EncoderFactory,
    private val segments: SegmentStore,
    /** Opens the output target for a job (the job supplies the book folder name). */
    private val targets: (Job, OutputSpec) -> OutputTarget,
    private val chapterText: ChapterTextLoader,
    private val covers: CoverLoader = CoverLoader { null },
    private val assembly: BookAssembly? = null,
    private val tagger: ChapterTagger = DefaultChapterTagger,
    private val clock: () -> Long = System::currentTimeMillis,
    private val today: () -> String = { java.time.LocalDate.now().toString() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Localised word for "Chapter 12." announcements (from a string resource at the call site). */
    private val chapterWord: String = "Chapter",
) : JobRunner {

    override suspend fun run(jobId: String, hooks: ExportHooks, stop: StopSignal): JobOutcome {
        val job = dao.getJob(jobId) ?: return JobOutcome.Failed("Export job not found")
        return try {
            execute(job, hooks, stop)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.toOutcome()
        }
    }

    private fun Throwable.toOutcome(): JobOutcome {
        toWaitReason()?.let { return JobOutcome.Waiting(it, message) }
        return when (this) {
            is RenderStopped -> JobOutcome.Waiting(reason)
            is StoragePermissionRequired -> JobOutcome.Waiting(ExportWaitReason.USER, message ?: "Storage permission is required")
            else -> JobOutcome.Failed(message ?: javaClass.simpleName)
        }
    }

    private suspend fun execute(job0: Job, hooks: ExportHooks, stop: StopSignal): JobOutcome {
        val jobId = job0.id
        val spec = ExportSpec.fromJson(job0.specJson) ?: return JobOutcome.Failed("The export settings could not be read")
        val rows0 = dao.getChapters(jobId)
        if (rows0.isEmpty()) return JobOutcome.Failed("There are no chapters to export")
        val isBook = spec.format == ExportFormat.M4B_BOOK
        val target = targets(job0, spec.output)
        target.sweepTemps(jobId)

        val fp = ExportSpecHash.fingerprint(spec, chapterWord)
        val tagFp = ExportSpecHash.tagFingerprint(spec)
        val plan = ResumePlanner.plan(rows0, fp, tagFp) { r ->
            val uri = r.fileUri ?: return@plan false
            if (isBook) File(uri).let { it.isFile && it.length() > 0 } else target.exists(uri)
        }

        // Old outputs stay until their replacement exists. Only partial staged files are discarded now.
        val state = LinkedHashMap<String, Row>()
        rows0.forEach { state[it.chapterId] = it }
        for (r in plan.todo) {
            deleteStaged(jobId, r.chapterId)
            if (r.status != Row.CHAPTER_PENDING || r.error != null) {
                val reset = r.copy(status = Row.CHAPTER_PENDING, error = null)
                state[r.chapterId] = reset
                dao.updateChapter(reset)
            }
        }
        // A spec change redoes every chapter: start the rate counters over so they are not counted twice.
        val resetCounters = plan.keep.isEmpty() && plan.retag.isEmpty() && plan.stale.isNotEmpty()

        dao.getJob(jobId)?.let {
            dao.updateJob(
                it.copy(
                    status = Job.STATUS_RUNNING, waitReason = null, error = null,
                    doneChars = if (resetCounters) 0 else it.doneChars, synthMsSpent = if (resetCounters) 0 else it.synthMsSpent,
                ),
            )
        }
        stop.boundaryRequested()?.let { return JobOutcome.Waiting(it) }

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
            // File names are deterministic per (job, chapter): computed for ALL rows in reading order, so a resumed run
            // picks the same names. A row with a previous file replaces it in place instead of dodging its name.
            val names = HashMap<String, String>()
            if (!isBook && (plan.todo.isNotEmpty() || plan.retag.isNotEmpty())) {
                val inJob = HashSet<String>()
                for (r in state.values.sortedBy { it.ord }) {
                    val base = NamingPattern.render(
                        spec.naming.chapterPattern,
                        NamingPattern.Values(
                            book = job0.title, author = spec.meta.author, n = r.ord, chapter = r.title,
                            voice = spec.voice.label, date = today(),
                        ),
                    )
                    val name = NamingPattern.uniqueName(base, inJob)
                    inJob += name.lowercase()
                    names[r.chapterId] = name
                }
            }
            var lastProgress = Long.MIN_VALUE
            var loadFailures = 0
            var chapterFailures = 0
            var firstError: String? = null
            var charsDone = if (resetCounters) 0L else job0.doneChars
            var synthDone = if (resetCounters) 0L else job0.synthMsSpent

            fun tagsFor(row: Row) = AudioTags(
                title = row.title,
                album = spec.meta.title.ifBlank { job0.title },
                artist = spec.meta.author,
                narrator = spec.meta.narrator.ifBlank { spec.voice.label },
                trackNumber = row.ord,
                year = spec.meta.year,
                genre = spec.meta.genre,
                coverJpeg = cover,
            )
            suspend fun ensureCover() {
                if (isBook || coverLoaded) return
                coverLoaded = true
                if (spec.meta.coverSource == CoverSource.NOVEL) {
                    cover = try { covers.load(job0.novelId) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                }
            }

            // Tag-only changes: re-tag and republish finished files in place. A failure falls back to a full re-render.
            val publisher = ChapterPublisher(segments, target, tagger)
            val toRender = ArrayList<Row>(plan.todo)
            for (row in plan.retag) {
                currentCoroutineContext().ensureActive()
                stop.boundaryRequested()?.let { return JobOutcome.Waiting(it) }
                ensureCover()
                val req = ChapterRenderer.Request(
                    jobId, row.chapterId, row.title, null, job0.title, "", spec, fp, tagFp, tagsFor(row), chapterWord,
                    row.fileUri, names[row.chapterId] ?: "",
                )
                try {
                    val (uri, size) = withContext(io) { publisher.retag(req, stop) }
                    val upd = row.copy(fileUri = uri, bytes = size, specHash = ExportSpecHash.withTags(row.specHash!!, tagFp))
                    state[row.chapterId] = upd
                    dao.updateChapter(upd)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is RenderStopped || e.toWaitReason() != null || e is StoragePermissionRequired) throw e
                    toRender += row
                }
            }
            toRender.sortBy { it.ord }

            for (row in toRender) {
                currentCoroutineContext().ensureActive()
                stop.boundaryRequested()?.let { return JobOutcome.Waiting(it) }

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
                } catch (e: NetworkRequiredException) {
                    // Offline, or metered with Wi-Fi-only downloads: park at once instead of failing chapter after chapter.
                    return JobOutcome.Waiting(ExportWaitReason.NETWORK, e.message)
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
                    val s = synths.open(spec.voice)
                    synth = s
                    renderer = ChapterRenderer(s, encoders, segments, target, tagger, clock)
                }
                ensureCover()
                val fileName = names[row.chapterId] ?: ""
                val tags = tagsFor(row)
                val oldUri = row.fileUri
                val replaceUri = oldUri?.takeIf { !isBook && sameFormat(it, spec.format) }
                val req = ChapterRenderer.Request(
                    jobId, row.chapterId, row.title, loaded.number, job0.title, text, spec, fp, tagFp, tags, chapterWord,
                    replaceUri, fileName,
                    onPiece = { spoken, ms ->
                        val t = clock()
                        if (t - lastProgress >= PROGRESS_INTERVAL_MS) {
                            lastProgress = t
                            val total = dao.getJob(jobId)?.totalChars ?: 0L
                            val chapterChars = text.length.coerceAtLeast(1)
                            val eta = if (total > 0) ExportEstimator.remainingSeconds(total - charsDone - spoken, charsDone + spoken, synthDone + ms) else null
                            safe {
                                hooks.onProgress(
                                    JobProgress(
                                        jobId, job0.title, doneCount(state), state.size, row.title, eta,
                                        chapterFraction = (spoken.toFloat() / chapterChars).coerceIn(0f, 0.99f),
                                    ),
                                )
                            }
                        }
                    },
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
                // The replacement exists and is recorded: now the old file of another format / location can go.
                if (!isBook && oldUri != null && oldUri != done.fileUri && replaceUri == null) deleteOutput(oldUri, target)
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

            // Status-neutral: the worker persists DONE, finishedAt and fires onJobDone.
            dao.getJob(jobId)?.let { dao.updateJob(it.copy(outputsJson = ExportOutput.listToJson(outputs))) }
            return JobOutcome.Done(outputs)
        } finally {
            // Native model release can take a while: off the caller's thread, and even when the job is cancelled.
            synth?.let { s -> withContext(NonCancellable + io) { runCatching { s.close() } } }
            target.sweepTemps(jobId)
        }
    }

    private fun doneCount(state: Map<String, Row>) =
        state.values.count { it.status == Row.CHAPTER_DONE || it.status == Row.CHAPTER_SKIPPED_EMPTY }

    private fun deleteOutput(uri: String, target: OutputTarget) {
        try { target.delete(uri) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /** False when [uri] visibly has another audio extension than [format] (a job re-run in a different format). */
    private fun sameFormat(uri: String, format: ExportFormat): Boolean {
        val ext = uri.substringAfterLast('.', "").lowercase()
        val known = ExportFormat.values().map { it.extension }
        return ext !in known || ext == format.extension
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
