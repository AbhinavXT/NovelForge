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
        if (job.kind != com.abhinavxt.novelforge.data.database.AudioExportJobEntity.KIND_AUTO_NEW_CHAPTERS) return null
        val fp = ExportSpecHash.fingerprint(spec, chapterWord)
        return dao.getJobsForNovel(job.novelId)
            .filter { it.status == com.abhinavxt.novelforge.data.database.AudioExportJobEntity.STATUS_DONE && it.id != job.id }
            .filter {
                val other = ExportSpec.fromJson(it.specJson) ?: return@filter false
                other.format == ExportFormat.M4B_BOOK && other.output == spec.output &&
                    ExportSpecHash.fingerprint(other, chapterWord) == fp
            }
            .sortedBy { it.finishedAt ?: 0L }
            .flatMap { ExportOutput.listFromJson(it.outputsJson) }
            .filter { it.volume >= 1 && it.uri.isNotBlank() }
            .maxByOrNull { it.volume }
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

    /** Production runner (database, repository, device storage). */
    fun productionRunner(
        context: Context,
        repository: NovelRepository,
        /** Model folder the reader is speaking with right now (read-only), or null. */
        readerModelId: () -> String? = { null },
    ): ExportJobRunner {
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
            NovelCovers.resolve(path, fetch = { url -> CoilCoverFetcher.fetch(app, url) })
        }
        return buildRunner(
            dao = db.audioExportDao(),
            synths = ExportSynthFactory.forContext(app, readerModelId),
            segments = ExportServices.segmentStore(app),
            targets = { job, out -> defaultTarget(app, job.title, out) },
            chapterText = loader,
            covers = covers,
            stagingRoot = File(app.cacheDir, "audio_export_stage"),
            chapterWord = app.getString(R.string.audio_export_chapter_word),
        )
    }
}
