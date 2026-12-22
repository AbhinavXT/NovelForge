package com.abhinavxt.novelforge.data.tts.export

import com.google.gson.Gson

/** Which synthesiser a job uses. The export never reads the reader's active engine (design D2). */
enum class ExportEngine { SHERPA, SYSTEM }

/** What the job produces. [MP3_CHAPTERS] is encoded by T14; the enum value exists from the start so specs stay stable. */
enum class ExportFormat(val extension: String, val mime: String, val perChapter: Boolean) {
    M4B_BOOK("m4b", "audio/mp4", false),
    M4A_CHAPTERS("m4a", "audio/mp4", true),
    WAV_CHAPTERS("wav", "audio/wav", true),
    MP3_CHAPTERS("mp3", "audio/mpeg", true),
}

enum class SelectionMode { ALL, RANGE, IDS }

/** Output location: [MEDIASTORE_MUSIC] = Music/NovelForge/<book>/ ; [SAF] = the persisted tree in [OutputSpec.treeUri]. */
enum class OutputKind { MEDIASTORE_MUSIC, SAF }

enum class CoverSource { NOVEL, NONE }

/**
 * The voice, resolved from the dialog at enqueue time and immutable afterwards. Cast is snapshotted ([castJson]) so
 * editing the cast later does not change a running job.
 */
data class VoiceSpec(
    val engine: ExportEngine = ExportEngine.SHERPA,
    val modelId: String? = null,
    val speakerId: Int = 0,
    val systemVoiceName: String? = null,
    val castKey: String? = null,
    val castJson: String? = null,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val sentencePauseMs: Int = 0,
    val paragraphPauseMs: Int = 500,
    /** Human label used for the `{voice}` naming token and the default narrator. */
    val label: String = "",
)

/** Flat (Gson-friendly) selection. [from]/[to] are 1-based inclusive reading-order positions for RANGE; [ids] for IDS. */
data class ChapterSelection(
    val mode: SelectionMode = SelectionMode.ALL,
    val from: Int = 1,
    val to: Int = Int.MAX_VALUE,
    val ids: List<String> = emptyList(),
) {
    /** True when the chapter at 1-based reading position [position] with id [chapterId] is selected. */
    fun includes(position: Int, chapterId: String): Boolean = when (mode) {
        SelectionMode.ALL -> true
        SelectionMode.RANGE -> position in from..to
        SelectionMode.IDS -> chapterId in ids
    }
}

/** Listening cleanup toggles (T3 `SpokenTextCleaner` reads these). */
data class CleanupOptions(
    val announceChapterTitles: Boolean = true,
    val skipRepeatedTitle: Boolean = true,
    val skipTranslatorNotes: Boolean = false,
    val skipLinksAndWatermarks: Boolean = false,
    val separatorsToPause: Boolean = true,
)

/** PCM polish toggles (T7 `PcmPolish`, feature F1). All off by default: a fresh spec changes nothing in the audio. */
data class PolishOptions(
    val trimSilence: Boolean = false,
    val maxInternalSilenceMs: Int = 1500,
    val normalizeLoudness: Boolean = false,
    val peakLimiter: Boolean = false,
)

data class OutputSpec(
    val kind: OutputKind = OutputKind.MEDIASTORE_MUSIC,
    val treeUri: String? = null,
)

/** Naming patterns; see [NamingPattern]. Defaults reproduce the legacy file names. */
data class NamingSpec(
    val bookPattern: String = NamingPattern.DEFAULT_BOOK,
    val chapterPattern: String = NamingPattern.DEFAULT_CHAPTER,
)

data class ExportMeta(
    val title: String = "",
    val author: String = "",
    val narrator: String = "",
    val year: Int? = null,
    val genre: String? = null,
    val coverSource: CoverSource = CoverSource.NOVEL,
)

/**
 * Everything a job needs, serialised into `audio_export_jobs.specJson` / `audio_book_settings.specJson`.
 * [v] is the schema version; [fromJson] refuses other versions and invalid content.
 * Output sizes: M4B uses MIME audio/mp4 with a .m4b file name (to be confirmed on device).
 */
data class ExportSpec(
    val v: Int = CURRENT_VERSION,
    val voice: VoiceSpec = VoiceSpec(),
    val chapters: ChapterSelection = ChapterSelection(),
    val format: ExportFormat = ExportFormat.M4B_BOOK,
    /** M4B only: keep the per-chapter AAC files next to the book. */
    val keepChapterFiles: Boolean = false,
    /** WAV only: merge chapter WAVs into parts (existing <= 3.8 GB behaviour). */
    val mergeWav: Boolean = false,
    /** AAC/MP3 bitrate in kbps. 64 is the default for mono speech; 128 is the high option. */
    val bitrateKbps: Int = DEFAULT_BITRATE_KBPS,
    val cleanup: CleanupOptions = CleanupOptions(),
    val polish: PolishOptions = PolishOptions(),
    val output: OutputSpec = OutputSpec(),
    val naming: NamingSpec = NamingSpec(),
    val meta: ExportMeta = ExportMeta(),
    val addToLibrary: Boolean = true,
) {
    fun toJson(): String = GSON.toJson(this)

    companion object {
        const val CURRENT_VERSION = 1
        const val DEFAULT_BITRATE_KBPS = 64
        private val GSON = Gson()

        /**
         * Parses and validates [json]. Returns null for blank/malformed input, a version outside 1..[CURRENT_VERSION],
         * or content that cannot be made valid: explicit nulls in objects (absent fields take defaults), enums or lists, unknown enum names
         * (Gson yields null), null list items, RANGE with from > to (or from < 1), SAF without a tree URI.
         * Numbers are coerced: bitrate 8..320, speed/pitch finite and 0.25..4, pauses >= 0, year/genre untouched.
         * Null *strings* are coerced to "". The result never contains a null in a non-null field.
         */
        fun fromJson(json: String?): ExportSpec? {
            if (json.isNullOrBlank()) return null
            val raw = try {
                GSON.fromJson(json, ExportSpec::class.java)
            } catch (_: Exception) {
                null
            } ?: return null
            return try { validate(raw) } catch (_: Exception) { null }
        }

        private fun f(x: Float, def: Float) = if (x.isFinite()) x.coerceIn(0.25f, 4f) else def

        // Gson bypasses constructors, so every "non-null" field may be null at runtime: read through nullable views.
        private fun validate(raw: ExportSpec): ExportSpec? {
            if (raw.v !in 1..CURRENT_VERSION) return null
            val voice: VoiceSpec? = raw.voice
            val sel: ChapterSelection? = raw.chapters
            val format: ExportFormat? = raw.format
            val cleanup: CleanupOptions? = raw.cleanup
            val polish: PolishOptions? = raw.polish
            val out: OutputSpec? = raw.output
            val naming: NamingSpec? = raw.naming
            val meta: ExportMeta? = raw.meta
            if (voice == null || sel == null || format == null || cleanup == null || polish == null ||
                out == null || naming == null || meta == null
            ) return null
            val engine: ExportEngine? = voice.engine
            val mode: SelectionMode? = sel.mode
            val kind: OutputKind? = out.kind
            val cover: CoverSource? = meta.coverSource
            if (engine == null || mode == null || kind == null || cover == null) return null
            val ids: List<String?>? = sel.ids
            if (ids == null || ids.any { it == null }) return null
            if (mode == SelectionMode.RANGE && (sel.from < 1 || sel.from > sel.to)) return null
            if (kind == OutputKind.SAF && out.treeUri.isNullOrBlank()) return null
            val s = { x: String? -> x ?: "" }
            return ExportSpec(
                v = raw.v,
                voice = VoiceSpec(
                    engine, voice.modelId, voice.speakerId.coerceAtLeast(0), voice.systemVoiceName, voice.castKey,
                    voice.castJson, f(voice.speed, 1f), f(voice.pitch, 1f),
                    voice.sentencePauseMs.coerceAtLeast(0), voice.paragraphPauseMs.coerceAtLeast(0), s(voice.label),
                ),
                chapters = ChapterSelection(mode, sel.from, sel.to, ids.filterNotNull()),
                format = format,
                keepChapterFiles = raw.keepChapterFiles,
                mergeWav = raw.mergeWav,
                bitrateKbps = raw.bitrateKbps.coerceIn(8, 320),
                cleanup = cleanup,
                polish = PolishOptions(
                    polish.trimSilence, polish.maxInternalSilenceMs.coerceAtLeast(0),
                    polish.normalizeLoudness, polish.peakLimiter,
                ),
                output = OutputSpec(kind, out.treeUri),
                naming = NamingSpec(
                    (naming.bookPattern as String?)?.takeIf { it.isNotBlank() } ?: NamingPattern.DEFAULT_BOOK,
                    (naming.chapterPattern as String?)?.takeIf { it.isNotBlank() } ?: NamingPattern.DEFAULT_CHAPTER,
                ),
                meta = ExportMeta(s(meta.title), s(meta.author), s(meta.narrator), meta.year, meta.genre, cover),
                addToLibrary = raw.addToLibrary,
            )
        }
    }
}
