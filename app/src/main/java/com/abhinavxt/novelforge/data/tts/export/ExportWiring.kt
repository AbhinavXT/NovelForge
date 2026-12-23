package com.abhinavxt.novelforge.data.tts.export

import android.content.Context
import android.net.Uri
import com.abhinavxt.novelforge.R
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.tts.AudioExporter
import com.abhinavxt.novelforge.data.effectiveCover
import java.io.File

/** Glue that builds the production [ExportJobRunner]. Pieces are parameters so tests can swap fakes in. */
object ExportWiring {

    /** Folder name of a book on the output target; same sanitising as the legacy exporter. */
    fun bookFolder(title: String): String = AudioExporter.sanitizeName(title).ifBlank { "Book" }

    /** The output target for a job: Music/NovelForge/<book>/ or the user's tree. */
    fun defaultTarget(context: Context, title: String, output: OutputSpec): OutputTarget {
        val folder = bookFolder(title)
        val tree = output.treeUri
        return if (output.kind == OutputKind.SAF && !tree.isNullOrBlank()) {
            SafTreeTarget(context, Uri.parse(tree), folder)
        } else {
            MediaStoreMusicTarget(context, folder)
        }
    }

    /**
     * The volume an auto-export of new chapters may append to: the highest committed M4B volume of an earlier DONE job
     * of the same book whose audio fingerprint (voice + audio spec) and output target equal [spec]'s. Null for every
     * other kind of job (a manual export always builds fresh volumes) and when nothing matches, so a new voice or a
     * different target never touches the old file. Chapter files (`volume == 0`) are never book volumes.
     */
    suspend fun appendableVolume(
        dao: AudioExportDao,
        job: com.abhinavxt.novelforge.data.database.AudioExportJobEntity,
        spec: ExportSpec,
        chapterWord: String,
    ): ExportOutput? {
        if (job.kind != com.abhinavxt.novelforge.data.database.AudioExportJobEntity.KIND_AUTO_NEW_CHAPTERS &&
            job.kind != com.abhinavxt.novelforge.data.database.AudioExportJobEntity.KIND_APPEND_CHAPTERS
        ) return null
        val fp = ExportSpecHash.fingerprint(spec, chapterWord)
        return dao.getJobsForNovel(job.novelId)
            .filter {
                (it.status == com.abhinavxt.novelforge.data.database.AudioExportJobEntity.STATUS_DONE ||
                    it.status == com.abhinavxt.novelforge.data.database.AudioExportJobEntity.STATUS_ARCHIVED) && it.id != job.id
            }
            .filter {
                val other = ExportSpec.fromJson(it.specJson) ?: return@filter false
                other.format == ExportFormat.M4B_BOOK && other.output == spec.output &&
                    ExportSpecHash.fingerprint(other, chapterWord) == fp
            }
            .sortedBy { it.finishedAt ?: 0L }
            .flatMap { ExportOutput.listFromJson(it.outputsJson) }
            .filter { it.volume >= 1 && it.uri.isNotBlank() }
            .maxByOrNull { it.volume }
            ?: lastRecorded(dao, job.novelId)?.takeIf { it.fingerprint == fp && it.output == spec.output }
                ?.outputs?.filter { it.volume >= 1 && it.uri.isNotBlank() }?.maxByOrNull { it.volume }
    }

    /** Where a book's M4B volumes are, with the audio fingerprint and target they were made with. */
    data class RecordedOutputs(val fingerprint: String, val output: OutputSpec, val outputs: List<ExportOutput>)

    private val gson = com.google.gson.Gson()

    private suspend fun lastRecorded(dao: AudioExportDao, novelId: String): RecordedOutputs? {
        val json = dao.getBookSettings(novelId)?.lastOutputsJson ?: return null
        return try {
            gson.fromJson(json, RecordedOutputs::class.java)?.takeIf { (it.fingerprint as String?) != null && (it.outputs as List<*>?) != null }
        } catch (_: Exception) { null }
    }

    /**
     * Remembers a finished M4B job's volumes in the book's audiobook settings (when the book has a row), merged by volume
     * with what was recorded for the same audio and target, so a later auto run can still append after "Clear finished".
     */
    suspend fun recordOutputs(
        dao: AudioExportDao, novelId: String, spec: ExportSpec, outputs: List<ExportOutput>, chapterWord: String, now: Long,
    ) {
        if (spec.format != ExportFormat.M4B_BOOK) return
        val settings = dao.getBookSettings(novelId) ?: return
        val volumes = outputs.filter { it.volume >= 1 && it.uri.isNotBlank() }
        if (volumes.isEmpty()) return
        val fp = ExportSpecHash.fingerprint(spec, chapterWord)
        val old = lastRecorded(dao, novelId)?.takeIf { it.fingerprint == fp && it.output == spec.output }
        val merged = (old?.outputs.orEmpty().filter { o -> volumes.none { it.volume == o.volume } } + volumes).sortedBy { it.volume }
        dao.upsertBookSettings(settings.copy(lastOutputsJson = gson.toJson(RecordedOutputs(fp, spec.output, merged)), updatedAt = now))
    }

    fun buildRunner(
        dao: AudioExportDao,
        synths: SynthFactory,
        segments: SegmentStore,
        targets: (com.abhinavxt.novelforge.data.database.AudioExportJobEntity, OutputSpec) -> OutputTarget,
        chapterText: ChapterTextLoader,
        covers: CoverLoader,
        stagingRoot: File,
        chapterWord: String,
        remuxer: SegmentRemuxer = MediaMuxerRemuxer(),
        encoders: EncoderFactory = DefaultEncoderFactory(),
        volumeTagger: VolumeTagger = Mp4VolumeTagger,
        chapterTagger: ChapterTagger = DefaultChapterTagger,
        localFree: (File) -> Long? = { FreeSpace.ofPath(it) },
    ): ExportJobRunner {
        val assembler = BookAssembler(
            stagingRoot = stagingRoot,
            remuxer = remuxer,
            covers = covers,
            existingVolume = { req -> appendableVolume(dao, req.job, req.spec, chapterWord) },
            tagger = volumeTagger,
            chapterTagger = chapterTagger,
            localFree = localFree,
        )
        return ExportJobRunner(
            dao = dao, synths = synths, encoders = encoders, segments = segments, targets = targets,
            chapterText = chapterText, covers = covers, assembly = assembler, tagger = chapterTagger, chapterWord = chapterWord,
        )
    }

    /** Production auto-exporter: chapters from the repository, downloads through the app's download queue. */
    fun autoExporter(context: Context, repository: NovelRepository, downloads: com.abhinavxt.novelforge.data.DownloadManager): AutoExporter {
        val app = context.applicationContext
        return AutoExporter(
            dao = AppDatabase.getDatabase(app).audioExportDao(),
            chapters = { id -> repository.getChaptersOnce(id).map { AutoChapter(it.id, it.title, it.isDownloaded) } },
            download = { novelId, title, ids ->
                val wanted = ids.toSet()
                val list = repository.getChaptersOnce(novelId).filter { it.id in wanted }
                // A download queue the user paused stays paused; the export just keeps waiting for the text.
                downloads.enqueue(novelId, title, list, keepPaused = true)
                // The worker may have nothing to do (e.g. all already queued); the queue is woken when downloads land.
            },
            kick = { AudioExportQueue.get(app).kick() },
            notifyVoiceNeeded = { jobId, title ->
                val seen = app.getSharedPreferences("auto_export_voice_notified", Context.MODE_PRIVATE)
                if (!seen.getBoolean(jobId, false)) {
                    seen.edit().putBoolean(jobId, true).apply()
                    ExportNotifications(app).paused(
                        jobId, title, ExportWaitReason.VOICE_MISSING, "Auto-export for $title needs a voice. Pick one in Make audiobook.",
                    )
                }
            },
        )
    }

    /** Production runner (database, repository, device storage). */
    fun productionRunner(
        context: Context,
        repository: NovelRepository,
        /** The app's "Wi-Fi only downloads" setting. */
        wifiOnly: () -> Boolean = { false },
    ): ExportJobRunner {
        val app = context.applicationContext
        val db = AppDatabase.getDatabase(app)
        val novels = db.novelDao()
        val chapters = db.chapterDao()
        val loader = ExportChapterLoader(
            read = { id -> chapters.getChapterById(id)?.let { StoredChapter(it.content, it.isDownloaded, it.url, it.number) } },
            download = { novelId, id, url -> repository.downloadChapter(novelId, id, url) },
            network = { ExportChapterLoader.networkKind(app) },
            wifiOnly = wifiOnly,
        )
        val covers = CoverLoader { novelId ->
            val novel = novels.getNovelById(novelId)
            val path = effectiveCover(novels.getCustomCover(novelId), novel?.coverUrl)
            NovelCovers.resolve(path, fetch = { url -> CoilCoverFetcher.fetch(app, url) })
        }
        return buildRunner(
            dao = db.audioExportDao(),
            synths = ExportSynthFactory.forContext(app),
            segments = ExportServices.segmentStore(app),
            targets = { job, out -> defaultTarget(app, job.title, out) },
            chapterText = loader,
            covers = covers,
            stagingRoot = File(app.cacheDir, "audio_export_stage"),
            chapterWord = app.getString(R.string.audio_export_chapter_word),
        )
    }
}
