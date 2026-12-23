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

/**
 * PLACEHOLDER until T4 (the real Sherpa/system-voice synth factory) lands: every job that reaches the render step
 * parks as WAITING(VOICE_MISSING) instead of crashing. Replace the `synths` argument of [ExportWiring.buildRunner].
 */
object UnavailableSynthFactory : SynthFactory {
    override suspend fun open(voice: VoiceSpec): ExportSynth =
        throw VoiceMissingException("The audiobook voice engine is not available yet")
}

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
     * The highest committed M4B volume of the job's book, from earlier DONE jobs; null if none. Chapter files
     * (`volume == 0`, from keepChapterFiles) are never book volumes.
     */
    suspend fun highestVolume(dao: AudioExportDao, novelId: String, excludeJobId: String?): ExportOutput? =
        dao.getJobsForNovel(novelId)
            .filter { it.status == com.abhinavxt.novelforge.data.database.AudioExportJobEntity.STATUS_DONE && it.id != excludeJobId }
            .sortedBy { it.finishedAt ?: 0L }
            .flatMap { ExportOutput.listFromJson(it.outputsJson) }
            .filter { it.volume >= 1 && it.uri.isNotBlank() }
            .maxByOrNull { it.volume }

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
            existingVolume = { req -> highestVolume(dao, req.job.novelId, req.job.id) },
            tagger = volumeTagger,
            chapterTagger = chapterTagger,
            localFree = localFree,
        )
        return ExportJobRunner(
            dao = dao, synths = synths, encoders = encoders, segments = segments, targets = targets,
            chapterText = chapterText, covers = covers, assembly = assembler, tagger = chapterTagger, chapterWord = chapterWord,
        )
    }

    /** Production runner (database, repository, device storage). */
    fun productionRunner(context: Context, repository: NovelRepository): ExportJobRunner {
        val app = context.applicationContext
        val db = AppDatabase.getDatabase(app)
        val novels = db.novelDao()
        val chapters = db.chapterDao()
        val loader = ChapterTextLoader { novelId, chapterId ->
            // Owner decision "download, then export": fetch a missing chapter first. null = no text (row waits).
            val row = chapters.getChapterById(chapterId)
            var text = row?.content?.takeIf { row.isDownloaded }
            if (text == null && row != null) {
                repository.downloadChapter(novelId, chapterId, row.url)
                text = chapters.getChapterById(chapterId)?.content
            }
            LoadedChapter(text?.takeIf { it.isNotBlank() }, row?.number)
        }
        val covers = CoverLoader { novelId ->
            val novel = novels.getNovelById(novelId)
            val path = effectiveCover(novels.getCustomCover(novelId), novel?.coverUrl)
            CoverArt.fromPath(path)
        }
        return buildRunner(
            dao = db.audioExportDao(),
            synths = UnavailableSynthFactory,
            segments = ExportServices.segmentStore(app),
            targets = { job, out -> defaultTarget(app, job.title, out) },
            chapterText = loader,
            covers = covers,
            stagingRoot = File(app.cacheDir, "audio_export_stage"),
            chapterWord = app.getString(R.string.audio_export_chapter_word),
        )
    }
}
