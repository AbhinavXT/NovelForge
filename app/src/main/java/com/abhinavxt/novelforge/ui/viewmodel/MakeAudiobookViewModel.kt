package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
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
import com.abhinavxt.novelforge.data.tts.export.SpokenTextCleaner
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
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
    /** How many chapters have stored text (the estimate's average is taken from these). */
    val downloadedChapters: Int = chapters.size,
    /** Ids of the chapters with stored text; null when unknown (the estimate then uses [downloadedChapters]). */
    val downloadedIds: Set<String>? = null,
    val year: Int? = null,
)

/** The first chapter's stored text, for the cleaned-text view. */
data class FirstChapter(val title: String, val number: Int, val text: String)

data class CleanedSegment(val text: String, val removed: Boolean)

/** One paragraph of the cleaned-text view; [announcement] marks the inserted "Chapter N." line. */
data class CleanedLine(val segments: List<CleanedSegment>, val announcement: Boolean = false)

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
    /** Cancels the book's queued / waiting / paused auto-export job and asks a running one to stop. */
    suspend fun cancelAutoExport(novelId: String)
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
    /** The first downloaded chapter, or null. */
    suspend fun firstChapter(novelId: String): FirstChapter?
    /** The first downloaded chapter at or after the 1-based list [position]; defaults to [firstChapter]. */
    suspend fun firstChapterFrom(novelId: String, position: Int): FirstChapter? = firstChapter(novelId)
    /** The word spoken before the chapter number in announcements (localised). */
    fun chapterWord(): String
    /** True when opening [voice] next to the reader's playing model would not fit in memory. */
    fun previewBlockedByMemory(voice: VoiceSpec): Boolean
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
    LOAD_FAILED, PREVIEW_NEEDS_PAUSE, FOLDER_LOST, BAD_YEAR, NO_BOOK, NO_VOICE, NO_CHAPTERS, BAD_RANGE, BAD_NAMING, NO_FOLDER, PERMISSION_DENIED, ENQUEUE_FAILED, SAVE_FAILED, PREVIEW_FAILED, FOLDER_ACCESS,
}

data class MakeAudiobookState(
    val loading: Boolean = true,
    /** False when the book could not be loaded (the screen offers Retry). */
    val ready: Boolean = false,
    val title: String = "",
    val author: String = "",
    val chapterCount: Int = 0,
    val rangeFromTitle: String? = null,
    val rangeToTitle: String? = null,
    /** Downloaded chapters inside the chosen range. */
    val downloadedChapters: Int = 0,
    /** Chapters in the chosen range. */
    val rangeChapters: Int = 0,
    val estimateApprox: Boolean = false,
    val preset: AudiobookPreset? = null,
    /** null = the chosen voice's name. */
    val narratorOverride: String? = null,
    val yearText: String = "",
    val genre: String = "",
    val cleanedOpen: Boolean = false,
    val cleanedUnavailable: Boolean = false,
    val cleanedLines: List<CleanedLine> = emptyList(),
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
    /** Make audio for new chapters of this book automatically (saved in the book's audiobook settings). */
    val autoExport: Boolean = false,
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
    /** Keeps the form that matters across process death. */
    private val handle: SavedStateHandle = SavedStateHandle(),
    /** Edits made while auto-export is on are saved to the book's spec after this quiet period. */
    private val autoSaveDelayMs: Long = 800L,
    /** A range handed over by the caller (e.g. long-press selection), 1-based positions; null/invalid means whole book. */
    private val initialRange: IntRange? = null,
) : ViewModel() {
    private val scope: CoroutineScope by lazy { scopeOverride ?: viewModelScope }
    private val _state = MutableStateFlow(MakeAudiobookState())
    val state: StateFlow<MakeAudiobookState> = _state.asStateFlow()

    private var book: BookInfo? = null
    private var previewJob: Job? = null
    private var previewGen = 0
    private var savedSettings: AudioBookSettingsEntity? = null
    private var autoSaveJob: Job? = null
    private var cleanSource: FirstChapter? = null
    private var cleanSourcePos = 0

    fun load() {
        _state.value = _state.value.copy(loading = true, error = null, errorDetail = null)
        scope.launch { loadNow() }
    }

    suspend fun loadNow() {
        try {
            loadInternal()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            book = null
            _state.value = MakeAudiobookState(loading = false, ready = false, error = MakeError.LOAD_FAILED, errorDetail = e.message)
        }
    }

    private suspend fun loadInternal() {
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
            loading = false, ready = true, title = b.title, author = b.author, chapterCount = b.chapters.size,
            readingPosition = readingPos, voices = voices, mp3Available = gateway.mp3Available(),
            speed = defaults.speed, pitch = defaults.pitch, sentencePauseMs = defaults.sentencePauseMs,
            paragraphPauseMs = defaults.paragraphPauseMs, rangeFrom = 1, rangeTo = b.chapters.size.coerceAtLeast(1),
            voiceKey = voices.firstOrNull { it.key == gateway.currentVoiceKey() }?.key ?: voices.firstOrNull()?.key,
            yearText = b.year?.toString().orEmpty(),
            downloadedChapters = b.downloadedChapters,
            autoExport = saved?.autoExport == true,
        )
        s = s.copy(scope = defaultScope(readingPos, b.chapters.size))
        if (spec != null) s = applySaved(s, spec, voices)
        s = applyInitialRange(s)
        s = restoreHandle(s)
        _state.value = recompute(s)
    }

    private fun applyInitialRange(s: MakeAudiobookState): MakeAudiobookState {
        val r = initialRange ?: return s
        if (s.chapterCount <= 0 || r.first < 1 || r.last < r.first) return s
        return s.copy(scope = ChapterScope.RANGE, rangeFrom = r.first.coerceAtMost(s.chapterCount), rangeTo = r.last.coerceAtMost(s.chapterCount))
    }

    private fun applySaved(s: MakeAudiobookState, spec: ExportSpec, voices: List<VoiceOption>): MakeAudiobookState {
        val key = voices.firstOrNull { matches(it, spec.voice) }?.key
        val treeOk = spec.output.kind == OutputKind.SAF && spec.output.treeUri?.let { gateway.treeAccessible(it) } == true
        val voiceLabel = voices.firstOrNull { it.key == key }?.label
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
            title = spec.meta.title.ifBlank { s.title },
            author = spec.meta.author.ifBlank { s.author },
            narratorOverride = spec.meta.narrator.takeIf { it.isNotBlank() && it != voiceLabel },
            yearText = spec.meta.year?.toString() ?: s.yearText,
            genre = spec.meta.genre.orEmpty(),
        )
    }

    private fun matches(o: VoiceOption, v: VoiceSpec): Boolean = o.engine == v.engine &&
        o.id == (if (v.engine == ExportEngine.SHERPA) v.modelId else v.systemVoiceName)

    // ── process-death state ──────────────────────────────────────

    private fun restoreHandle(s: MakeAudiobookState): MakeAudiobookState {
        var r = s
        handle.get<String>(H_VOICE)?.takeIf { k -> s.voices.any { it.key == k } }?.let { r = r.copy(voiceKey = it) }
        handle.get<String>(H_SCOPE)?.let { n -> ChapterScope.entries.firstOrNull { it.name == n }?.let { r = r.copy(scope = it) } }
        handle.get<Int>(H_FROM)?.let { r = r.copy(rangeFrom = it) }
        handle.get<Int>(H_TO)?.let { r = r.copy(rangeTo = it) }
        handle.get<String>(H_FORMAT)?.let { n ->
            ExportFormat.entries.firstOrNull { it.name == n && (it != ExportFormat.MP3_CHAPTERS || s.mp3Available) }
                ?.let { r = r.copy(format = it) }
        }
        handle.get<String>(H_TREE)?.takeIf { gateway.treeAccessible(it) }?.let { r = r.copy(outputKind = OutputKind.SAF, treeUri = it) }
        return r
    }

    private fun persist(s: MakeAudiobookState) {
        handle[H_VOICE] = s.voiceKey
        handle[H_SCOPE] = s.scope.name
        handle[H_FROM] = s.rangeFrom
        handle[H_TO] = s.rangeTo
        handle[H_FORMAT] = s.format.name
        handle[H_TREE] = if (s.outputKind == OutputKind.SAF) s.treeUri else null
    }

    // ── edits ────────────────────────────────────────────────────

    /** Edits are ignored once the job is queued (the screen shows "Queued" until the user leaves) or while queueing. */
    private fun edit(f: (MakeAudiobookState) -> MakeAudiobookState) {
        val cur = _state.value
        if (cur.queued || cur.working) return
        val next = recompute(f(cur).copy(error = null, errorDetail = null))
        _state.value = next
        persist(next)
        if (next.autoExport) scheduleAutoSave()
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

    /**
     * Switches auto-export of new chapters for this book. Turning it on saves the current form as the book's spec (the
     * auto job needs one); turning it off keeps the saved spec and only clears the flag. The change is stored at once.
     */
    fun setAutoExport(on: Boolean) { scope.launch { setAutoExportNow(on) } }

    suspend fun setAutoExportNow(on: Boolean) {
        val s = _state.value
        if (s.working || s.autoExport == on || book == null) return
        autoSaveJob?.cancel()
        val old = freshSettings()
        val entity = if (on) {
            val (spec, err) = buildSpec(s)
            if (spec == null) { fail(err ?: MakeError.NO_VOICE); return }
            AudioBookSettingsEntity(
                novelId = novelId, specJson = spec.toJson(), autoExport = true,
                lastOutputsJson = old?.lastOutputsJson, updatedAt = clock(),
            )
        } else {
            old?.copy(autoExport = false, updatedAt = clock())
        }
        try {
            if (entity != null) { gateway.saveSettings(entity); savedSettings = entity }
            // Off means off: a waiting auto job goes away and a running one is asked to stop.
            if (!on) gateway.cancelAutoExport(novelId)
            _state.value = _state.value.copy(autoExport = on, error = null, errorDetail = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(MakeError.SAVE_FAILED, e.message)
        }
    }

    /** The stored row as it is now (the export worker may have recorded outputs since the screen loaded). */
    private suspend fun freshSettings(): AudioBookSettingsEntity? =
        try { gateway.savedSettings(novelId) ?: savedSettings } catch (e: CancellationException) { throw e } catch (_: Exception) { savedSettings }

    /** While auto-export is on, the form is the book's spec: save it once the user stops editing. */
    private fun scheduleAutoSave() {
        autoSaveJob?.cancel()
        autoSaveJob = scope.launch {
            delay(autoSaveDelayMs)
            saveAutoSpecNow()
        }
    }

    internal suspend fun saveAutoSpecNow() {
        val s = _state.value
        if (!s.autoExport || book == null) return
        val spec = buildSpec(s).first ?: return // an invalid form is not saved; the last good spec stays
        val old = freshSettings()
        val entity = AudioBookSettingsEntity(
            novelId = novelId, specJson = spec.toJson(), autoExport = true, lastOutputsJson = old?.lastOutputsJson, updatedAt = clock(),
        )
        try { gateway.saveSettings(entity); savedSettings = entity } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    }

    fun setTitle(v: String) = edit { it.copy(title = v) }
    fun setAuthor(v: String) = edit { it.copy(author = v) }
    fun setNarrator(v: String) = edit { it.copy(narratorOverride = v) }
    fun setYear(v: String) = edit { it.copy(yearText = v.filter { c -> c.isDigit() }.take(4)) }
    fun setGenre(v: String) = edit { it.copy(genre = v) }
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
        val year = if (s.yearText.isBlank()) null else s.yearText.toIntOrNull()?.takeIf { it in 1000..9999 } ?: return null to MakeError.BAD_YEAR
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
            meta = ExportMeta(
                title = s.title.trim().ifBlank { book?.title.orEmpty() },
                author = s.author.trim(),
                narrator = s.narratorOverride?.trim()?.takeIf { it.isNotEmpty() } ?: voice.label,
                year = year,
                genre = s.genre.trim().ifEmpty { null },
            ),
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
        val chapters = book?.chapters.orEmpty()
        val rangeSize = range?.let { it.last - it.first + 1 } ?: 0
        val ids = book?.downloadedIds
        val inRangeDownloaded = when {
            range == null -> 0
            ids != null -> range.count { chapters.getOrNull(it - 1)?.id in ids }
            else -> minOf(book?.downloadedChapters ?: s.downloadedChapters, rangeSize)
        }
        val lines = if (s.cleanedOpen) cleanSource?.let { buildCleanedLines(it, s.cleanup, s.title, gateway.chapterWord()) }.orEmpty() else s.cleanedLines
        return s.copy(
            castAvailable = castAvail, estimate = est,
            freeBytes = if (s.outputKind == OutputKind.SAF && s.treeUri.isNullOrBlank()) null else gateway.freeBytes(output),
            rangeFromTitle = chapters.getOrNull(s.rangeFrom - 1)?.title,
            rangeToTitle = chapters.getOrNull(s.rangeTo - 1)?.title,
            downloadedChapters = inRangeDownloaded,
            rangeChapters = rangeSize,
            estimateApprox = inRangeDownloaded < rangeSize,
            preset = AudiobookPreset.entries.firstOrNull {
                it.speed == s.speed && it.paragraphPauseMs == s.paragraphPauseMs && it.polish == s.polish
            },
            cleanedLines = lines,
        )
    }

    // ── cleaned text ─────────────────────────────────────────────

    fun toggleCleaned() {
        if (_state.value.cleanedOpen) {
            _state.value = _state.value.copy(cleanedOpen = false)
        } else scope.launch { openCleanedNow() }
    }

    suspend fun openCleanedNow() {
        // The first chapter of the chosen range, not of the book.
        val pos = _state.value.selectedPositions()?.first ?: 1
        if (cleanSource == null || cleanSourcePos != pos) {
            cleanSourcePos = pos
            cleanSource = try { gateway.firstChapterFrom(novelId, pos) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
        _state.value = recompute(_state.value.copy(cleanedOpen = true, cleanedUnavailable = cleanSource == null))
    }

    // ── create ───────────────────────────────────────────────────

    fun create() { scope.launch { createNow() } }

    suspend fun createNow(afterPermissionPrompt: Boolean = false) {
        val b = book ?: return
        if (_state.value.working || _state.value.queued) return
        stopPreview()
        val s = _state.value
        val (spec, err) = buildSpec(s)
        if (spec == null) { fail(err ?: MakeError.NO_VOICE); return }
        // Grants can be revoked while the screen is open: look again right before queueing.
        if (spec.output.kind == OutputKind.SAF && spec.output.treeUri?.let { gateway.treeAccessible(it) } != true) {
            val fixed = recompute(s.copy(treeUri = null, error = MakeError.FOLDER_LOST, errorDetail = null))
            _state.value = fixed
            persist(fixed)
            return
        }
        if (gateway.needsStoragePermission(spec.output)) {
            if (afterPermissionPrompt) { fail(MakeError.PERMISSION_DENIED); return }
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
                val old = freshSettings()
                val entity = AudioBookSettingsEntity(
                    novelId = novelId, specJson = spec.toJson(), autoExport = s.autoExport,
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
        if (granted) scope.launch { createNow(afterPermissionPrompt = true) } else fail(MakeError.PERMISSION_DENIED)
    }

    fun dismissError() { _state.value = _state.value.copy(error = null, errorDetail = null) }

    // ── preview ──────────────────────────────────────────────────

    fun togglePreview() { if (_state.value.previewing) stopPreview() else startPreview() }

    /** Marks the preview as running at once so a second tap cannot start another. Null when one is already running. */
    private fun beginPreview(): Int? {
        val s = _state.value
        if (s.previewing) return null
        _state.value = s.copy(previewing = true, error = null, errorDetail = null)
        return ++previewGen
    }

    fun startPreview() {
        val gen = beginPreview() ?: return
        val old = previewJob
        // The previous run must have released its model before another one opens.
        previewJob = scope.launch {
            old?.cancelAndJoin()
            if (gen == previewGen) runPreview(gen)
        }
    }

    suspend fun previewNow() {
        val gen = beginPreview() ?: return
        runPreview(gen)
    }

    private suspend fun runPreview(gen: Int) {
        try {
            val voice = voiceSpec(_state.value, withCast = false)
            if (voice == null) { fail(MakeError.NO_VOICE); return }
            if (gateway.previewBlockedByMemory(voice)) { fail(MakeError.PREVIEW_NEEDS_PAUSE); return }
            val text = previewSnippet(gateway.firstChapter(novelId)?.text)
            gateway.preview(voice, text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (gen == previewGen) _state.value = _state.value.copy(error = MakeError.PREVIEW_FAILED, errorDetail = e.message)
        } finally {
            if (gen == previewGen) _state.value = _state.value.copy(previewing = false)
        }
    }

    fun stopPreview() {
        previewGen++
        previewJob?.cancel()
        gateway.stopPreview()
        if (_state.value.previewing) _state.value = _state.value.copy(previewing = false)
    }

    override fun onCleared() { stopPreview() }

    companion object {
        const val FALLBACK_PREVIEW = "This is a preview of how this voice will read your book."
        private const val PREVIEW_MAX_CHARS = 240
        private const val H_VOICE = "voice"
        private const val H_SCOPE = "scope"
        private const val H_FROM = "from"
        private const val H_TO = "to"
        private const val H_FORMAT = "format"
        private const val H_TREE = "tree"
        private const val CLEANED_MAX_PARAGRAPHS = 60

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

        /**
         * What the export would speak for [chapter] with [c]: kept text plain, removed spans marked. Paragraphs are the
         * original ones (same split as the renderer); the announcement is shown first when enabled.
         */
        fun buildCleanedLines(chapter: FirstChapter, c: CleanupOptions, novelTitle: String, chapterWord: String): List<CleanedLine> {
            val paragraphs = chapter.text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.take(CLEANED_MAX_PARAGRAPHS)
            val result = SpokenTextCleaner.clean(
                paragraphs, chapter.title, chapter.number, novelTitle,
                SpokenTextCleaner.Options(
                    dropRepeatedTitle = c.skipRepeatedTitle, announceTitle = c.announceChapterTitles,
                    separatorsToPause = c.separatorsToPause, dropNotes = c.skipTranslatorNotes,
                    dropUrls = c.skipLinksAndWatermarks, dropWatermarks = c.skipLinksAndWatermarks,
                    chapterWord = chapterWord,
                ),
            )
            val lines = ArrayList<CleanedLine>()
            result.spokenParagraphs.firstOrNull { it.kind == SpokenTextCleaner.Kind.ANNOUNCEMENT }?.let {
                lines += CleanedLine(listOf(CleanedSegment(it.text, false)), announcement = true)
            }
            val spans = result.removed.groupBy { it.paragraphIndex }
            for ((i, p) in paragraphs.withIndex()) {
                val sp = spans[i].orEmpty().sortedBy { it.start }
                val segs = ArrayList<CleanedSegment>()
                var pos = 0
                for (s in sp) {
                    val start = s.start.coerceIn(pos, p.length)
                    val end = s.end.coerceIn(start, p.length)
                    if (start > pos) segs += CleanedSegment(p.substring(pos, start), false)
                    if (end > start) segs += CleanedSegment(p.substring(start, end), true)
                    pos = end
                }
                if (pos < p.length) segs += CleanedSegment(p.substring(pos), false)
                if (segs.isNotEmpty()) lines += CleanedLine(segs)
            }
            return lines
        }

        fun factory(novelId: String, gateway: MakeAudiobookGateway, initialRange: IntRange? = null) = viewModelFactory {
            initializer { MakeAudiobookViewModel(novelId, gateway, handle = createSavedStateHandle(), initialRange = initialRange) }
        }

        /** Starts from where the reader is when they are past chapter 1 (a whole book is a long job); otherwise the whole book. */
        fun defaultScope(readingPosition: Int, chapterCount: Int): ChapterScope =
            if (readingPosition in 2..chapterCount) ChapterScope.FROM_READING else ChapterScope.ALL

        /** Nav args to a range: both must be positive and ordered, otherwise null (whole book). */
        fun rangeOf(from: Int, to: Int): IntRange? = if (from >= 1 && to >= from) from..to else null

        /** The 1-based list positions covered by the selected chapter indices (0-based), min..max; null when empty. */
        fun rangeOfSelection(zeroBasedIndices: Collection<Int>): IntRange? =
            if (zeroBasedIndices.isEmpty()) null else (zeroBasedIndices.min() + 1)..(zeroBasedIndices.max() + 1)
    }
}
