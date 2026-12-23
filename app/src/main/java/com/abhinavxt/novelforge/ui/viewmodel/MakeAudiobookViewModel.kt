package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.database.AudioBookSettingsEntity
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.tts.export.ChapterSelection
import com.abhinavxt.novelforge.data.tts.export.CleanupOptions
import com.abhinavxt.novelforge.data.tts.export.ExportEngine
import com.abhinavxt.novelforge.data.tts.export.ExportEstimate
import com.abhinavxt.novelforge.data.tts.export.ExportEstimator
import com.abhinavxt.novelforge.data.tts.export.ExportFormat
import com.abhinavxt.novelforge.data.tts.export.ExportMeta
import com.abhinavxt.novelforge.data.tts.export.ExportSpec
import com.abhinavxt.novelforge.data.tts.export.NamingPattern
import com.abhinavxt.novelforge.data.tts.export.NamingSpec
import com.abhinavxt.novelforge.data.tts.export.OutputKind
import com.abhinavxt.novelforge.data.tts.export.OutputSpec
import com.abhinavxt.novelforge.data.tts.export.PolishOptions
import com.abhinavxt.novelforge.data.tts.export.SelectionMode
import com.abhinavxt.novelforge.data.tts.export.StoragePermissionRequired
import com.abhinavxt.novelforge.data.tts.export.VoiceSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/** One installed voice the screen can offer. [key] is unique across engines. */
data class VoiceOption(
    val key: String,
    val label: String,
    val engine: ExportEngine,
    /** Sherpa model id, or the system voice name. */
    val id: String,
    val speakerId: Int = 0,
)

data class ChapterRef(val id: String, val title: String)

data class BookInfo(
    val title: String,
    val author: String,
    /** In reading order; list position (1-based) is what the range uses. */
    val chapters: List<ChapterRef>,
    val readingChapterId: String?,
    /** Average text length of a chapter, for the estimate. */
    val avgChars: Long,
)

data class VoiceDefaults(
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val sentencePauseMs: Int = 0,
    val paragraphPauseMs: Int = 500,
)

data class CastSnapshot(val key: String, val json: String)

/** Everything the screen needs from the app; faked in tests. */
interface MakeAudiobookGateway {
    suspend fun loadBook(novelId: String): BookInfo?
    suspend fun savedSettings(novelId: String): AudioBookSettingsEntity?
    suspend fun saveSettings(settings: AudioBookSettingsEntity)
    suspend fun voices(): List<VoiceOption>
    fun currentVoiceKey(): String?
    fun voiceDefaults(): VoiceDefaults
    /** The book's enabled character voices when [voice] is the voice the reader uses; null otherwise. */
    fun castFor(novelId: String, voice: VoiceOption): CastSnapshot?
    fun mp3Available(): Boolean
    /** True when writing to [output] needs a runtime storage permission that is not granted yet (API < 29). */
    fun needsStoragePermission(output: OutputSpec): Boolean
    fun treeAccessible(treeUri: String): Boolean
    fun freeBytes(output: OutputSpec): Long?
    /** Text of the first downloaded chapter, or null. */
    suspend fun firstChapterText(novelId: String): String?
    suspend fun enqueue(job: AudioExportJobEntity, rows: List<AudioExportChapterEntity>): String
    /** Speaks [text] with [voice] until it ends; throws on failure; cancelling stops it. */
    suspend fun preview(voice: VoiceSpec, text: String)
    fun stopPreview()
}

enum class ChapterScope { ALL, FROM_READING, RANGE }

enum class AudiobookPreset(val speed: Float, val paragraphPauseMs: Int, val polish: PolishOptions) {
    STANDARD(1.0f, 500, PolishOptions()),
    BEDTIME(0.9f, 900, PolishOptions(trimSilence = false, normalizeLoudness = true, peakLimiter = true)),
    COMMUTE(1.15f, 500, PolishOptions(trimSilence = true, normalizeLoudness = true, peakLimiter = true)),
}

enum class MakeError {
    NO_BOOK, NO_VOICE, NO_CHAPTERS, BAD_RANGE, BAD_NAMING, NO_FOLDER, PERMISSION_DENIED, ENQUEUE_FAILED, PREVIEW_FAILED, FOLDER_ACCESS,
}

data class MakeAudiobookState(
    val loading: Boolean = true,
    val title: String = "",
    val author: String = "",
    val chapterCount: Int = 0,
    val readingPosition: Int = 1,
    val voices: List<VoiceOption> = emptyList(),
    val voiceKey: String? = null,
    val castAvailable: Boolean = false,
    val useCast: Boolean = true,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val sentencePauseMs: Int = 0,
    val paragraphPauseMs: Int = 500,
    val scope: ChapterScope = ChapterScope.ALL,
    val rangeFrom: Int = 1,
    val rangeTo: Int = 1,
    val format: ExportFormat = ExportFormat.M4B_BOOK,
    val bitrateKbps: Int = ExportSpec.DEFAULT_BITRATE_KBPS,
    val mp3Available: Boolean = false,
    val cleanup: CleanupOptions = CleanupOptions(
        announceChapterTitles = true, skipRepeatedTitle = true, skipTranslatorNotes = true,
        skipLinksAndWatermarks = true, separatorsToPause = true,
    ),
    val polish: PolishOptions = PolishOptions(),
    val outputKind: OutputKind = OutputKind.MEDIASTORE_MUSIC,
    val treeUri: String? = null,
    val bookPattern: String = NamingPattern.DEFAULT_BOOK,
    val chapterPattern: String = NamingPattern.DEFAULT_CHAPTER,
    val remember: Boolean = true,
    val estimate: ExportEstimate? = null,
    val freeBytes: Long? = null,
    val previewing: Boolean = false,
    val working: Boolean = false,
    val queued: Boolean = false,
    val permissionNeeded: Boolean = false,
    val error: MakeError? = null,
    val errorDetail: String? = null,
) {
    /** The chosen chapters as 1-based list positions, or null when the range is invalid. */
    fun selectedPositions(): IntRange? = when {
        chapterCount <= 0 -> null
        scope == ChapterScope.ALL -> 1..chapterCount
        scope == ChapterScope.FROM_READING -> readingPosition.coerceIn(1, chapterCount)..chapterCount
        rangeFrom in 1..chapterCount && rangeTo in rangeFrom..chapterCount -> rangeFrom..rangeTo
        else -> null
    }

    val perChapter: Boolean get() = format.perChapter
}

class MakeAudiobookViewModel(
    private val novelId: String,
    private val gateway: MakeAudiobookGateway,
    scopeOverride: CoroutineScope? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {
    private val scope: CoroutineScope by lazy { scopeOverride ?: viewModelScope }
    private val _state = MutableStateFlow(MakeAudiobookState())
    val state: StateFlow<MakeAudiobookState> = _state.asStateFlow()

    private var book: BookInfo? = null
    private var previewJob: Job? = null
    private var savedSettings: AudioBookSettingsEntity? = null

    fun load() { scope.launch { loadNow() } }

    suspend fun loadNow() {
        val b = gateway.loadBook(novelId)
        if (b == null) {
            _state.value = MakeAudiobookState(loading = false, error = MakeError.NO_BOOK)
            return
        }
        book = b
        val voices = gateway.voices()
        val defaults = gateway.voiceDefaults()
        val saved = gateway.savedSettings(novelId)
        savedSettings = saved
        val spec = ExportSpec.fromJson(saved?.specJson)
        val readingPos = b.chapters.indexOfFirst { it.id == b.readingChapterId }.let { if (it < 0) 1 else it + 1 }
        var s = MakeAudiobookState(
            loading = false, title = b.title, author = b.author, chapterCount = b.chapters.size,
            readingPosition = readingPos, voices = voices, mp3Available = gateway.mp3Available(),
            speed = defaults.speed, pitch = defaults.pitch, sentencePauseMs = defaults.sentencePauseMs,
            paragraphPauseMs = defaults.paragraphPauseMs, rangeFrom = 1, rangeTo = b.chapters.size.coerceAtLeast(1),
            voiceKey = voices.firstOrNull { it.key == gateway.currentVoiceKey() }?.key ?: voices.firstOrNull()?.key,
        )
        if (spec != null) s = applySaved(s, spec, voices)
        _state.value = recompute(s)
    }

    private fun applySaved(s: MakeAudiobookState, spec: ExportSpec, voices: List<VoiceOption>): MakeAudiobookState {
        val key = voices.firstOrNull { matches(it, spec.voice) }?.key
        val treeOk = spec.output.kind == OutputKind.SAF && spec.output.treeUri?.let { gateway.treeAccessible(it) } == true
        return s.copy(
            voiceKey = key ?: s.voiceKey,
            // The saved voice's own speed etc. only make sense when that voice is still there.
            speed = if (key != null) spec.voice.speed else s.speed,
            pitch = if (key != null) spec.voice.pitch else s.pitch,
            sentencePauseMs = if (key != null) spec.voice.sentencePauseMs else s.sentencePauseMs,
            paragraphPauseMs = if (key != null) spec.voice.paragraphPauseMs else s.paragraphPauseMs,
            format = spec.format.takeIf { it != ExportFormat.MP3_CHAPTERS || s.mp3Available } ?: s.format,
            bitrateKbps = spec.bitrateKbps,
            cleanup = spec.cleanup,
            polish = spec.polish,
            outputKind = if (treeOk) OutputKind.SAF else OutputKind.MEDIASTORE_MUSIC,
            treeUri = if (treeOk) spec.output.treeUri else null,
            bookPattern = spec.naming.bookPattern,
            chapterPattern = spec.naming.chapterPattern,
        )
    }

    private fun matches(o: VoiceOption, v: VoiceSpec): Boolean = o.engine == v.engine &&
        o.id == (if (v.engine == ExportEngine.SHERPA) v.modelId else v.systemVoiceName)

    // ── edits ────────────────────────────────────────────────────

    private fun edit(f: (MakeAudiobookState) -> MakeAudiobookState) {
        _state.value = recompute(f(_state.value).copy(error = null, errorDetail = null, queued = false))
    }

    fun selectVoice(key: String) { stopPreview(); edit { it.copy(voiceKey = key) } }
    fun setUseCast(on: Boolean) = edit { it.copy(useCast = on) }
    fun setSpeed(v: Float) = edit { it.copy(speed = v.coerceIn(0.5f, 2f)) }
    fun setScope(v: ChapterScope) = edit { it.copy(scope = v) }
    fun setRange(from: Int, to: Int) = edit { it.copy(rangeFrom = from, rangeTo = to) }
    fun setFormat(f: ExportFormat) = edit {
        if (f == ExportFormat.MP3_CHAPTERS && !it.mp3Available) it else it.copy(format = f)
    }
    fun setBitrate(k: Int) = edit { it.copy(bitrateKbps = k) }
    fun setCleanup(c: CleanupOptions) = edit { it.copy(cleanup = c) }
    fun setPolish(p: PolishOptions) = edit { it.copy(polish = p) }
    fun setBookPattern(p: String) = edit { it.copy(bookPattern = p) }
    fun setChapterPattern(p: String) = edit { it.copy(chapterPattern = p) }
    fun setRemember(on: Boolean) = edit { it.copy(remember = on) }
    fun useDefaultFolder() = edit { it.copy(outputKind = OutputKind.MEDIASTORE_MUSIC, treeUri = null) }
    fun setFolder(treeUri: String) = edit { it.copy(outputKind = OutputKind.SAF, treeUri = treeUri) }
    fun folderAccessFailed(detail: String? = null) {
        _state.value = _state.value.copy(error = MakeError.FOLDER_ACCESS, errorDetail = detail)
    }

    fun applyPreset(p: AudiobookPreset) = edit {
        it.copy(speed = p.speed, paragraphPauseMs = p.paragraphPauseMs, polish = p.polish)
    }

    // ── spec ─────────────────────────────────────────────────────

    private fun voiceSpec(s: MakeAudiobookState, withCast: Boolean): VoiceSpec? {
        val v = s.voices.firstOrNull { it.key == s.voiceKey } ?: return null
        val cast = if (withCast && s.useCast) gateway.castFor(novelId, v) else null
        return VoiceSpec(
            engine = v.engine,
            modelId = if (v.engine == ExportEngine.SHERPA) v.id else null,
            speakerId = v.speakerId,
            systemVoiceName = if (v.engine == ExportEngine.SYSTEM) v.id else null,
            castKey = cast?.key, castJson = cast?.json,
            speed = s.speed, pitch = s.pitch,
            sentencePauseMs = s.sentencePauseMs, paragraphPauseMs = s.paragraphPauseMs,
            label = v.label,
        )
    }

    /** The spec for the current form, or the reason it cannot be built. */
    internal fun buildSpec(s: MakeAudiobookState = _state.value): Pair<ExportSpec?, MakeError?> {
        val voice = voiceSpec(s, withCast = true) ?: return null to MakeError.NO_VOICE
        if (s.chapterCount == 0) return null to MakeError.NO_CHAPTERS
        val range = s.selectedPositions() ?: return null to MakeError.BAD_RANGE
        if (NamingPattern.unknownTokens(s.bookPattern).isNotEmpty() || NamingPattern.unknownTokens(s.chapterPattern).isNotEmpty()) {
            return null to MakeError.BAD_NAMING
        }
        if (s.outputKind == OutputKind.SAF && s.treeUri.isNullOrBlank()) return null to MakeError.NO_FOLDER
        val selection = if (s.scope == ChapterScope.ALL) ChapterSelection()
        else ChapterSelection(SelectionMode.RANGE, range.first, range.last)
        val spec = ExportSpec(
            voice = voice,
            chapters = selection,
            format = s.format,
            bitrateKbps = s.bitrateKbps,
            cleanup = s.cleanup,
            polish = s.polish,
            output = OutputSpec(s.outputKind, if (s.outputKind == OutputKind.SAF) s.treeUri else null),
            naming = NamingSpec(
                s.bookPattern.ifBlank { NamingPattern.DEFAULT_BOOK },
                s.chapterPattern.ifBlank { NamingPattern.DEFAULT_CHAPTER },
            ),
            meta = ExportMeta(title = s.title, author = s.author, narrator = voice.label),
        )
        return spec to null
    }

    private fun recompute(s: MakeAudiobookState): MakeAudiobookState {
        val voice = s.voices.firstOrNull { it.key == s.voiceKey }
        val castAvail = voice != null && gateway.castFor(novelId, voice) != null
        val range = s.selectedPositions()
        val avg = book?.avgChars ?: 0L
        val spec = ExportSpec(
            voice = VoiceSpec(engine = voice?.engine ?: ExportEngine.SHERPA, speed = s.speed),
            format = s.format, bitrateKbps = s.bitrateKbps,
        )
        val est = range?.let { ExportEstimator.estimate((it.last - it.first + 1) * avg, it.last - it.first + 1, spec) }
        val output = OutputSpec(s.outputKind, s.treeUri)
        return s.copy(
            castAvailable = castAvail, estimate = est,
            freeBytes = if (s.outputKind == OutputKind.SAF && s.treeUri.isNullOrBlank()) null else gateway.freeBytes(output),
        )
    }

    // ── create ───────────────────────────────────────────────────

    fun create() { scope.launch { createNow() } }

    suspend fun createNow() {
        val b = book ?: return
        if (_state.value.working) return
        stopPreview()
        val s = _state.value
        val (spec, err) = buildSpec(s)
        if (spec == null) { fail(err ?: MakeError.NO_VOICE); return }
        if (gateway.needsStoragePermission(spec.output)) {
            _state.value = s.copy(permissionNeeded = true, error = null, errorDetail = null)
            return
        }
        _state.value = s.copy(working = true, error = null, errorDetail = null, permissionNeeded = false)
        try {
            val range = s.selectedPositions() ?: run { fail(MakeError.BAD_RANGE); return }
            val rows = range.map { pos ->
                val ch = b.chapters[pos - 1]
                AudioExportChapterEntity(jobId = "", chapterId = ch.id, ord = pos, title = ch.title)
            }
            val jobId = newId()
            val job = AudioExportJobEntity(
                id = jobId, novelId = novelId, title = b.title, kind = AudioExportJobEntity.KIND_MANUAL,
                status = AudioExportJobEntity.STATUS_QUEUED, position = 0, specJson = spec.toJson(),
                totalChapters = rows.size, totalChars = rows.size * b.avgChars, createdAt = clock(),
            )
            gateway.enqueue(job, rows.map { it.copy(jobId = jobId) })
            if (s.remember) {
                val old = savedSettings
                val entity = AudioBookSettingsEntity(
                    novelId = novelId, specJson = spec.toJson(), autoExport = old?.autoExport ?: false,
                    lastOutputsJson = old?.lastOutputsJson, updatedAt = clock(),
                )
                // The job is already queued; a failure to remember must not turn that into an error.
                try { gateway.saveSettings(entity); savedSettings = entity } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            }
            _state.value = _state.value.copy(working = false, queued = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: StoragePermissionRequired) {
            _state.value = _state.value.copy(working = false, permissionNeeded = true)
        } catch (e: Exception) {
            _state.value = _state.value.copy(working = false, error = MakeError.ENQUEUE_FAILED, errorDetail = e.message)
        }
    }

    private fun fail(e: MakeError, detail: String? = null) {
        _state.value = _state.value.copy(working = false, error = e, errorDetail = detail)
    }

    /** The screen asked for WRITE_EXTERNAL_STORAGE; continue when granted, otherwise say why nothing happened. */
    fun onStoragePermissionResult(granted: Boolean) {
        _state.value = _state.value.copy(permissionNeeded = false)
        if (granted) create() else fail(MakeError.PERMISSION_DENIED)
    }

    fun dismissError() { _state.value = _state.value.copy(error = null, errorDetail = null) }

    // ── preview ──────────────────────────────────────────────────

    fun togglePreview() { if (_state.value.previewing) stopPreview() else startPreview() }

    fun startPreview() {
        if (_state.value.previewing) return
        previewJob = scope.launch { previewNow() }
    }

    suspend fun previewNow() {
        val s = _state.value
        val voice = voiceSpec(s, withCast = false) ?: run { fail(MakeError.NO_VOICE); return }
        _state.value = s.copy(previewing = true, error = null, errorDetail = null)
        try {
            val text = previewSnippet(gateway.firstChapterText(novelId))
            gateway.preview(voice, text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.value = _state.value.copy(error = MakeError.PREVIEW_FAILED, errorDetail = e.message)
        } finally {
            _state.value = _state.value.copy(previewing = false)
        }
    }

    fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        gateway.stopPreview()
        if (_state.value.previewing) _state.value = _state.value.copy(previewing = false)
    }

    override fun onCleared() { stopPreview() }

    companion object {
        const val FALLBACK_PREVIEW = "This is a preview of how this voice will read your book."
        private const val PREVIEW_MAX_CHARS = 240

        /** The first paragraph of [text], cut at a sentence (or word) end so it is about ten seconds of speech. */
        fun previewSnippet(text: String?): String {
            val first = text?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() } ?: return FALLBACK_PREVIEW
            if (first.length <= PREVIEW_MAX_CHARS) return first
            val head = first.take(PREVIEW_MAX_CHARS)
            val end = head.indexOfLast { it == '.' || it == '!' || it == '?' }
            if (end > PREVIEW_MAX_CHARS / 3) return head.substring(0, end + 1)
            val sp = head.lastIndexOf(' ')
            return if (sp > 0) head.substring(0, sp) else head
        }

        fun factory(novelId: String, gateway: MakeAudiobookGateway) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = MakeAudiobookViewModel(novelId, gateway) as T
        }
    }
}
