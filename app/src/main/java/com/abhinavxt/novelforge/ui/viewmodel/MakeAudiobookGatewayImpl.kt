package com.abhinavxt.novelforge.ui.viewmodel

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.TTSManager
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioBookSettingsEntity
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.tts.SherpaOnnxEngine
import com.abhinavxt.novelforge.data.tts.VoiceCasting
import com.abhinavxt.novelforge.data.tts.export.AudioExportQueue
import com.abhinavxt.novelforge.data.tts.export.DefaultEncoderFactory
import com.abhinavxt.novelforge.data.tts.export.ExportEngine
import com.abhinavxt.novelforge.data.tts.export.ExportFormat
import com.abhinavxt.novelforge.data.tts.export.ExportMemoryPolicy
import com.abhinavxt.novelforge.data.tts.export.ExportSynthFactory
import com.abhinavxt.novelforge.data.tts.export.FreeSpace
import com.abhinavxt.novelforge.data.tts.export.OutputKind
import com.abhinavxt.novelforge.data.tts.export.OutputSpec
import com.abhinavxt.novelforge.data.tts.export.VoiceSpec
import com.abhinavxt.novelforge.ui.components.VoicePreviewPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Production [MakeAudiobookGateway]. */
class MakeAudiobookGatewayImpl(
    context: Context,
    private val repository: NovelRepository,
    private val tts: TTSManager,
) : MakeAudiobookGateway {
    private val app = context.applicationContext
    private val db = AppDatabase.getDatabase(app)
    private val synths by lazy { ExportSynthFactory.forContext(app) }
    private val player by lazy {
        VoicePreviewPlayer(synths, app.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)
    }

    override suspend fun loadBook(novelId: String): BookInfo? {
        val novel = repository.getNovelById(novelId) ?: return null
        // Stored source order (the detail list's SOURCE mode): list position, never the declared chapter number.
        val chapters = repository.getChaptersOnce(novelId)
        val reading = repository.getReadingProgressFlow(novelId).first()?.currentChapterId
        val lengths = db.chapterDao().getDownloadedLengths(novelId)
        val avg = if (lengths.chapters > 0) lengths.chars / lengths.chapters else DEFAULT_CHARS
        return BookInfo(
            title = novel.title, author = novel.author,
            chapters = chapters.map { ChapterRef(it.id, it.title) },
            readingChapterId = reading, avgChars = avg.coerceAtLeast(1), downloadedChapters = lengths.chapters,
            downloadedIds = chapters.filter { it.isDownloaded }.mapTo(HashSet()) { it.id },
        )
    }

    override suspend fun savedSettings(novelId: String) = db.audioExportDao().getBookSettings(novelId)
    override suspend fun saveSettings(settings: AudioBookSettingsEntity) = db.audioExportDao().upsertBookSettings(settings)

    override suspend fun cancelAutoExport(novelId: String) {
        val queue = AudioExportQueue.get(app)
        db.audioExportDao().getJobsForNovel(novelId)
            .filter { it.kind == AudioExportJobEntity.KIND_AUTO_NEW_CHAPTERS && it.status in AudioExportJobEntity.ACTIVE_STATUSES }
            .forEach { queue.remove(it.id) } // a running job is asked to stop; the others are cancelled
    }

    override suspend fun voices(): List<VoiceOption> {
        val current = tts.currentVoice.value
        val speaker = if (tts.activeEngineId.value == SherpaOnnxEngine.ENGINE_ID) tts.sherpaEngine.getCurrentSpeakerIdValue() else 0
        return tts.availableVoices.value.filter { it.isDownloaded }.map {
            val sherpa = it.engineId == SherpaOnnxEngine.ENGINE_ID
            VoiceOption(
                key = "${it.engineId}:${it.id}", label = it.displayName,
                engine = if (sherpa) ExportEngine.SHERPA else ExportEngine.SYSTEM, id = it.id,
                speakerId = if (sherpa && current?.id == it.id && current.engineId == it.engineId) speaker else 0,
            )
        }
    }

    override fun currentVoiceKey(): String? = tts.currentVoice.value?.let { "${it.engineId}:${it.id}" }

    override fun voiceDefaults(): VoiceDefaults {
        val s = tts.settings.value
        return VoiceDefaults(s.speed, s.pitch, s.sentencePauseMs.toInt(), s.paragraphPauseMs.toInt().takeIf { it > 0 } ?: 500)
    }

    override fun castFor(novelId: String, voice: VoiceOption): CastSnapshot? {
        if (voice.key != currentVoiceKey()) return null
        val voices = tts.castVoices() ?: return null
        val cast = tts.castFor(novelId, voices)?.takeIf { it.enabled } ?: return null
        return CastSnapshot(voices.key, VoiceCasting.toJson(cast))
    }

    override fun mp3Available(): Boolean = try {
        DefaultEncoderFactory().forFormat(ExportFormat.MP3_CHAPTERS); true
    } catch (_: Exception) { false }

    override fun needsStoragePermission(output: OutputSpec): Boolean =
        output.kind == OutputKind.MEDIASTORE_MUSIC && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    override fun treeAccessible(treeUri: String): Boolean =
        app.contentResolver.persistedUriPermissions.any { it.uri.toString() == treeUri && it.isWritePermission }

    override fun freeBytes(output: OutputSpec): Long? = when {
        output.kind == OutputKind.SAF -> output.treeUri?.let { FreeSpace.ofTree(Uri.parse(it)) }
        else -> FreeSpace.primaryStorage()
    }

    override suspend fun firstChapter(novelId: String): FirstChapter? = firstChapterFrom(novelId, 1)

    override suspend fun firstChapterFrom(novelId: String, position: Int): FirstChapter? = withContext(Dispatchers.IO) {
        val first = repository.getChaptersOnce(novelId).drop((position - 1).coerceAtLeast(0)).firstOrNull { it.isDownloaded }
            ?: return@withContext null
        val e = db.chapterDao().getChapterById(first.id) ?: return@withContext null
        e.content?.takeIf { it.isNotBlank() }?.let { FirstChapter(e.title, e.number, it) }
    }

    override fun chapterWord(): String = app.getString(com.abhinavxt.novelforge.R.string.audio_export_chapter_word)

    override fun previewBlockedByMemory(voice: VoiceSpec): Boolean {
        val reader = tts.playingSherpaModelId() ?: return false
        if (voice.engine != ExportEngine.SHERPA) return false
        val bytes = synths.modelBytesOf(voice.modelId).takeIf { it > 0 } ?: return false
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        // The reader's model is already counted in availMem, so only the new one is weighed against it.
        return reader.isNotBlank() && ExportMemoryPolicy.shouldPause(true, bytes, ExportSynthFactory.deviceMemory(am))
    }

    override suspend fun enqueue(job: AudioExportJobEntity, rows: List<AudioExportChapterEntity>): String =
        AudioExportQueue.get(app).enqueue(job, rows)

    override suspend fun preview(voice: VoiceSpec, text: String) = player.play(voice, text)
    override fun stopPreview() = player.stop()

    private companion object { const val DEFAULT_CHARS = 5000L }
}
