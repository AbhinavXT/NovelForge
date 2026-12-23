package com.abhinavxt.novelforge.data.tts.export

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.TTSManager
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.database.NovelExportRow
import com.abhinavxt.novelforge.data.tts.NothingToExport
import com.abhinavxt.novelforge.data.tts.SherpaOnnxEngine
import com.abhinavxt.novelforge.data.tts.VoiceCasting
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.util.UUID

/** What the book page's export buttons (Export, Range, one chapter) do: put a job on the export queue. */
class QuickExporter(
    context: Context,
    private val repository: NovelRepository,
    private val tts: TTSManager,
) {
    private val app = context.applicationContext
    private val dao = AppDatabase.getDatabase(app).audioExportDao()

    sealed interface Result {
        data class Queued(val chapters: Int, val appended: Boolean = false) : Result
        data class Nothing(val why: NothingToExport) : Result
        /** The book already has an audiobook (same audio) covering every chapter; nothing was queued. */
        data object AlreadyBuilt : Result
        /** No voice is chosen (or none is installed). */
        data object NoVoice : Result
        /** Android 7-9 needs the storage permission, which the Make audiobook screen asks for. */
        data object NeedsPermission : Result
    }

    /** A book's chapter rows and jobs. */
    data class Observed(val rows: List<NovelExportRow>, val jobs: List<AudioExportJobEntity>)

    fun observe(novelId: String): Flow<Observed> =
        combine(dao.observeChapterRowsForNovel(novelId), dao.observeJobsForNovel(novelId)) { r, j -> Observed(r, j) }

    /**
     * Queues [request] for the book. [chapters] are (id, title) in list order; [exported] and [queued] come from
     * [QuickExport.status] so chapters that already have audio, or are on the queue, are not made twice.
     */
    suspend fun start(
        novelId: String,
        title: String,
        author: String,
        chapters: List<Pair<String, String>>,
        request: QuickExport.Request,
        exported: Set<String>,
        queued: Set<String>,
        /** Build a whole new audiobook even though one with the same audio exists. */
        force: Boolean = false,
    ): Result {
        val voice = currentVoiceSpec(novelId) ?: return Result.NoVoice
        val saved = dao.getBookSettings(novelId)?.let { ExportSpec.fromJson(it.specJson) }?.let(::withUsableOutput)
        val chapterFormat = if (tts.exportFormat == "aac") ExportFormat.M4A_CHAPTERS else ExportFormat.WAV_CHAPTERS
        val format = QuickExport.formatFor(request, saved, chapterFormat)
        var plan = QuickExport.plan(chapters, request, format, exported, queued)
        plan.nothing?.let { return Result.Nothing(it) }
        var spec = QuickExport.buildSpec(saved, voice, plan.selection, format, title, author)
        var kind = AudioExportJobEntity.KIND_MANUAL
        if (request == QuickExport.Request.Whole && format == ExportFormat.M4B_BOOK && !force) {
            val word = app.getString(com.abhinavxt.novelforge.R.string.audio_export_chapter_word)
            val bookJobs = dao.getJobsForNovel(novelId)
            val rowsByJob = bookJobs.associate { it.id to dao.getChapters(it.id) }
            val covered = QuickExport.coveredByBook(bookJobs, spec, word) { rowsByJob[it].orEmpty() }
            when (val d = QuickExport.bookDecision(chapters, covered)) {
                QuickExport.BookDecision.Build -> {}
                QuickExport.BookDecision.AlreadyBuilt -> return Result.AlreadyBuilt
                is QuickExport.BookDecision.Append -> {
                    // Only the new chapters, added to the last volume (same path as auto-export of new chapters).
                    val sel = ChapterSelection(SelectionMode.IDS, ids = d.positions.map { chapters[it - 1].first })
                    plan = QuickExport.Plan(d.positions, sel, null)
                    spec = spec.copy(chapters = sel)
                    kind = AudioExportJobEntity.KIND_APPEND_CHAPTERS
                }
            }
        }
        if (needsStoragePermission(spec.output)) return Result.NeedsPermission
        val jobId = UUID.randomUUID().toString()
        val rows = plan.positions.map { pos ->
            AudioExportChapterEntity(jobId = jobId, chapterId = chapters[pos - 1].first, ord = pos, title = chapters[pos - 1].second)
        }
        val lengths = repository.getDownloadedLengths(novelId)
        val avg = if (lengths.chapters > 0) lengths.chars / lengths.chapters else DEFAULT_CHARS
        val job = AudioExportJobEntity(
            id = jobId, novelId = novelId, title = title, kind = kind,
            status = AudioExportJobEntity.STATUS_QUEUED, position = 0, specJson = spec.toJson(),
            totalChapters = rows.size, totalChars = rows.size * avg.coerceAtLeast(1), createdAt = System.currentTimeMillis(),
        )
        AudioExportQueue.get(app).enqueue(job, rows)
        return Result.Queued(rows.size, appended = kind == AudioExportJobEntity.KIND_APPEND_CHAPTERS)
    }

    /** Stops the book's unfinished jobs: a running one at its next chapter, the others at once. */
    suspend fun cancel(novelId: String) {
        val queue = AudioExportQueue.get(app)
        dao.getJobsForNovel(novelId).filter { it.status in AudioExportJobEntity.ACTIVE_STATUSES }.forEach { queue.remove(it.id) }
    }

    /** The reader's current voice with its settings and the book's character voices; null when there is none. */
    fun currentVoiceSpec(novelId: String): VoiceSpec? {
        val v = tts.currentVoice.value ?: return null
        val sherpa = v.engineId == SherpaOnnxEngine.ENGINE_ID
        val speaker = if (sherpa && tts.activeEngineId.value == SherpaOnnxEngine.ENGINE_ID) tts.sherpaEngine.getCurrentSpeakerIdValue() else 0
        val castVoices = tts.castVoices()
        val cast = castVoices?.let { cv -> tts.castFor(novelId, cv)?.takeIf { it.enabled }?.let { cv.key to VoiceCasting.toJson(it) } }
        val s = tts.settings.value
        return VoiceSpec(
            engine = if (sherpa) ExportEngine.SHERPA else ExportEngine.SYSTEM,
            modelId = if (sherpa) v.id else null,
            speakerId = speaker,
            systemVoiceName = if (sherpa) null else v.id,
            castKey = cast?.first, castJson = cast?.second,
            speed = s.speed, pitch = s.pitch,
            sentencePauseMs = s.sentencePauseMs.toInt(),
            paragraphPauseMs = s.paragraphPauseMs.toInt().takeIf { it > 0 } ?: 500,
            label = v.displayName,
        )
    }

    /** A saved folder that is no longer reachable falls back to Music/NovelForge instead of failing the export. */
    private fun withUsableOutput(spec: ExportSpec): ExportSpec {
        val tree = spec.output.treeUri
        if (spec.output.kind != OutputKind.SAF) return spec
        val ok = tree != null && app.contentResolver.persistedUriPermissions.any { it.uri.toString() == tree && it.isWritePermission }
        return if (ok) spec else spec.copy(output = OutputSpec())
    }

    private fun needsStoragePermission(output: OutputSpec): Boolean =
        output.kind == OutputKind.MEDIASTORE_MUSIC && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    private companion object { const val DEFAULT_CHARS = 5000L }
}
