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
    private val player by lazy { VoicePreviewPlayer(ExportSynthFactory.forContext(app)) }

    override suspend fun loadBook(novelId: String): BookInfo? {
        val novel = repository.getNovelById(novelId) ?: return null
        val chapters = repository.getChaptersOnce(novelId)
        val reading = repository.getReadingProgressFlow(novelId).first()?.currentChapterId
        val lengths = db.chapterDao().getDownloadedLengths(novelId)
        val avg = if (lengths.chapters > 0) lengths.chars / lengths.chapters else DEFAULT_CHARS
        return BookInfo(
            title = novel.title, author = novel.author,
            chapters = chapters.map { ChapterRef(it.id, it.title) },
            readingChapterId = reading, avgChars = avg.coerceAtLeast(1),
        )
    }

    override suspend fun savedSettings(novelId: String) = db.audioExportDao().getBookSettings(novelId)
    override suspend fun saveSettings(settings: AudioBookSettingsEntity) = db.audioExportDao().upsertBookSettings(settings)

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

    override suspend fun firstChapterText(novelId: String): String? = withContext(Dispatchers.IO) {
        val first = repository.getChaptersOnce(novelId).firstOrNull { it.isDownloaded } ?: return@withContext null
        db.chapterDao().getChapterById(first.id)?.content
    }

    override suspend fun enqueue(job: AudioExportJobEntity, rows: List<AudioExportChapterEntity>): String =
        AudioExportQueue.get(app).enqueue(job, rows)

    override suspend fun preview(voice: VoiceSpec, text: String) = player.play(voice, text)
    override fun stopPreview() = player.stop()

    private companion object { const val DEFAULT_CHARS = 5000L }
}
