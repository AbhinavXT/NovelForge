package com.abhinavxt.novelforge.data.tts.export

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.Closeable
import java.io.File
import java.io.OutputStream

// Contracts between the parallel export tasks. No Android types: locations are opaque URI strings
// (content:// or file://) so every implementation is unit-testable with fakes. Keep these stable.
//
// Staging rule: encoders and the book assembler always work on LOCAL Files (MediaMuxer/MediaExtractor and WAV/MP4
// header patching need seekable files). Only the finished file is streamed into a [TempOutput] and committed.
// Free-space preflight must therefore count local staging (segments + one volume) AND the destination.
// Durations: ChapterEntity/row durationMs EXCLUDES the 500 ms chapter gap; chapter-marker math adds the gap itself.
// M4B is written with MIME audio/mp4 and a .m4b name (MediaStore acceptance still to be checked on a device).

/** Why a job is parked. Persisted as the enum name in `audio_export_jobs.waitReason`. */
enum class ExportWaitReason { USER, TIME_LIMIT, STORAGE_FULL, LOW_MEMORY, CONTENT, CONSTRAINTS, VOICE_MISSING, NETWORK }

/** A finished output file (chapter file or M4B/WAV volume). `outputsJson` is a list of these. */
data class ExportOutput(
    val uri: String,
    /** 1-based volume number for books; 0 for single chapter files. */
    val volume: Int,
    /** Reading-order positions covered (inclusive). */
    val firstOrd: Int,
    val lastOrd: Int,
    val bytes: Long,
) {
    companion object {
        private val GSON = Gson()
        private val LIST = object : TypeToken<List<ExportOutput>>() {}.type

        /** `outputsJson` column format. */
        fun listToJson(outputs: List<ExportOutput>): String = GSON.toJson(outputs, LIST)

        /** Tolerant: blank/malformed input gives an empty list; entries with a null uri are dropped. */
        fun listFromJson(json: String?): List<ExportOutput> {
            if (json.isNullOrBlank()) return emptyList()
            return try {
                (GSON.fromJson<List<ExportOutput?>>(json, LIST) ?: emptyList()).filterNotNull()
                    .filter { (it.uri as String?) != null }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

/** Metadata written into the output container (M4A `ilst`, WAV `LIST/INFO`, ID3, M4B tags). */
data class AudioTags(
    val title: String = "",
    val album: String = "",
    val artist: String = "",
    val narrator: String = "",
    val trackNumber: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    /** JPEG bytes, already scaled (<= 1000 px); null = no cover. */
    val coverJpeg: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean = other is AudioTags && title == other.title && album == other.album &&
        artist == other.artist && narrator == other.narrator && trackNumber == other.trackNumber &&
        year == other.year && genre == other.genre && coverJpeg.contentEquals(other.coverJpeg)

    override fun hashCode(): Int {
        var h = title.hashCode()
        h = 31 * h + album.hashCode(); h = 31 * h + artist.hashCode(); h = 31 * h + narrator.hashCode()
        h = 31 * h + (trackNumber ?: 0); h = 31 * h + (year ?: 0); h = 31 * h + (genre?.hashCode() ?: 0)
        return 31 * h + coverJpeg.contentHashCode()
    }
}

/**
 * A voice opened from a [VoiceSpec]. Owns its own model instance; never touches the reader's engines.
 * Not thread-safe: one caller at a time.
 */
interface ExportSynth : Closeable {
    /** Sample rate of every PCM block returned by [synthesize]. Constant for the object's lifetime. */
    val sampleRate: Int

    /**
     * Synthesises [text] to mono 16-bit PCM at [sampleRate]. Speed/pitch/pauses come from the [VoiceSpec]; pauses
     * between sentences are included in the result. [text] is at most ONE paragraph, <= [MAX_SYNTH_CHARS] chars; the
     * caller splits longer text. The result is ALWAYS at [sampleRate], also for cast voices whose model uses another
     * rate (implementations resample). [castKey] selects a character voice from the snapshotted cast;
     * null/unknown = the narrator voice. Suspends cooperatively and throws [kotlin.coroutines.cancellation.CancellationException]
     * on cancellation. Returns an empty array for text with nothing speakable. Throws [ExportSynthException] on engine failure.
     */
    suspend fun synthesize(text: String, castKey: String? = null): ShortArray

    /** Releases the model. Idempotent. */
    override fun close()

    companion object {
        /** Upper bound for one [synthesize] call. */
        const val MAX_SYNTH_CHARS = 4000
    }
}

/** Opens a synthesiser from a voice spec (own model instance). Throws [VoiceMissingException] if the voice is gone. */
fun interface SynthFactory {
    suspend fun open(voice: VoiceSpec): ExportSynth
}

open class ExportSynthException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The model/voice named by the spec is not installed. The runner parks the job as WAITING(VOICE_MISSING). */
class VoiceMissingException(message: String, cause: Throwable? = null) : ExportSynthException(message, cause)

/** A missing chapter must be downloaded but the network is off, or metered while downloads are Wi-Fi only. */
class NetworkRequiredException(message: String) : Exception(message)

/** Wait reason a thrown error maps to, or null if it is not a parkable condition. No string matching of messages. */
fun Throwable.toWaitReason(): ExportWaitReason? = when {
    this is VoiceMissingException -> ExportWaitReason.VOICE_MISSING
    this is NetworkRequiredException -> ExportWaitReason.NETWORK
    isNoSpace(this) -> ExportWaitReason.STORAGE_FULL
    else -> null
}

/** Handle to a not-yet-visible output. Nothing is visible to other apps until [OutputTarget.commit]. */
interface TempOutput {
    /** Opaque identifier used by commit/replace/abort. */
    val id: String

    /** The stream to write into; call once. Caller closes it before commit. */
    fun stream(): OutputStream
}

/** Where finished files go (design D7). Implementations: MediaStore Music, SAF tree. */
interface OutputTarget {
    /** Free bytes at the destination, or null if unknown (callers warn but do not block). */
    fun freeBytes(): Long?

    /**
     * Creates a hidden temporary output for a file that will be named [displayName] (with extension) of type [mime].
     * Temp names are deterministic and start with "[jobId]-" (e.g. "<jobId>-<n>.part") so [sweepTemps] can find
     * leftovers of a killed run.
     */
    fun createTemp(jobId: String, displayName: String, mime: String): TempOutput

    /** Deletes every temp created for [jobId] that was never committed. Idempotent. */
    fun sweepTemps(jobId: String)

    /**
     * File names (without extension, lower-case compared by callers) already present in [folder] (the book's folder
     * for MediaStore, the tree for SAF), so [NamingPattern.uniqueName] sees real collisions.
     */
    fun existingNames(folder: String): Set<String>

    /** Copies the file behind [uri] into the local [dest] (append/remux needs a seekable file). Overwrites [dest]. */
    fun copyToLocal(uri: String, dest: File)

    /**
     * Makes [temp] visible as [finalName] (with extension) and returns its URI. Atomic: readers never see a partial file.
     * If a file with that name exists the implementation picks a unique name; the returned URI is authoritative.
     * Throws java.io.IOException (message contains "ENOSPC" semantics via [isNoSpace]) when storage is full.
     */
    fun commit(temp: TempOutput, finalName: String): String

    /** Discards [temp] and anything it wrote. Idempotent. */
    fun abort(temp: TempOutput)

    /** True if the file behind [uri] still exists (resume uses this). */
    fun exists(uri: String): Boolean

    /** Opens [uri] for reading (append/remux). Throws java.io.FileNotFoundException if missing. */
    fun openInput(uri: String): java.io.InputStream

    /** URI of the finished (non-temp) file named exactly [name] (with extension) in this target's folder, or null. */
    fun findByName(name: String): String?

    /** Deletes the file. Returns false if it did not exist. */
    fun delete(uri: String): Boolean

    /** Atomically replaces the content of [uri] with [temp] (append/update). Returns the (possibly new) URI. */
    fun replace(uri: String, temp: TempOutput): String
}

/**
 * Publishes [temp] as [finalName]. A file of that exact name left by an earlier attempt (e.g. a run killed between
 * commit and the job row update) is replaced, so a rerun never creates "name (2)". The old file stays until the
 * replacement exists.
 */
fun OutputTarget.commitOrReplace(temp: TempOutput, finalName: String): String {
    val existing = findByName(finalName)
    return if (existing != null) replace(existing, temp) else commit(temp, finalName)
}

/** True if [e] (or a cause) means the storage is full. Shared so the runner maps it to WAITING(STORAGE_FULL). */
fun isNoSpace(e: Throwable): Boolean {
    var t: Throwable? = e
    while (t != null) {
        val m = t.message.orEmpty()
        if (m.contains("ENOSPC") || m.contains("No space left", ignoreCase = true)) return true
        t = t.cause
    }
    return false
}

/** Streaming PCM -> container encoder for per-chapter files (design D8). */
interface AudioEncoder {
    val format: ExportFormat

    /**
     * Starts a LOCAL staging [file] (seekable; created/overwritten) that will hold the complete container (header,
     * tags, data). The caller later streams it into a [TempOutput]. The returned session is used by one thread;
     * [Session.finish] must be called exactly once.
     */
    fun open(sampleRate: Int, bitrateKbps: Int, tags: AudioTags, file: File): Session

    interface Session : Closeable {
        /** Appends [length] samples of mono 16-bit PCM from [pcm] starting at [offset]. */
        fun write(pcm: ShortArray, offset: Int = 0, length: Int = pcm.size - offset)

        /**
         * Finalises the container (patch headers, write trailers). Returns total duration in ms. Suspends: callers run it
         * on Dispatchers.IO and cancellation must stop encoding. On failure or cancellation the half-written staging
         * file is deleted and [finish] may be retried only by re-opening a session.
         */
        suspend fun finish(): Long

        /** Releases codec resources without finalising; safe after [finish]. */
        override fun close()
    }
}

/** One encoder per output format (MP3 via jump3r). Throws IllegalArgumentException for M4B_BOOK (assembler). */
fun interface EncoderFactory {
    fun forFormat(f: ExportFormat): AudioEncoder
}

/**
 * Per-job local directory for staged files (M4B segments, encoded chapters before upload). Must live in app storage
 * that the system does not purge (not cacheDir).
 */
interface SegmentStore {
    /** Local file for [chapterId]'s segment of [jobId]; parent directory is created. Not guaranteed to exist yet. */
    fun segmentFile(jobId: String, chapterId: String): File

    /** Removes everything staged for [jobId]. Idempotent. */
    fun delete(jobId: String)

    /** Removes staged directories of jobs not in [activeJobIds] (call at queue start). */
    fun sweepOrphans(activeJobIds: Set<String>)
}

/** [SegmentStore] backed by `<root>/<jobId>/<sanitised chapterId>.m4a`. */
class FileSegmentStore(private val root: File) : SegmentStore {
    override fun segmentFile(jobId: String, chapterId: String): File {
        val dir = File(root, safe(jobId)).apply { mkdirs() }
        return File(dir, safe(chapterId) + ".m4a")
    }

    override fun delete(jobId: String) {
        File(root, safe(jobId)).deleteRecursively()
    }

    override fun sweepOrphans(activeJobIds: Set<String>) {
        val keep = activeJobIds.mapTo(HashSet()) { safe(it) }
        root.listFiles()?.filter { it.isDirectory && it.name !in keep }?.forEach { it.deleteRecursively() }
    }

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "_" }.let { if (it == "." || it == "..") "_" else it }
}

/** Cooperative stop signal from the worker (WorkManager stop reasons, user pause). */
fun interface StopSignal {
    /** Non-null when the runner should finish/abandon the current chapter and return [JobOutcome.Stopped]. */
    fun stopRequested(): ExportWaitReason?

    /**
     * Like [stopRequested], called only BETWEEN chapters. Reasons that must never interrupt a chapter in progress
     * (low memory) are reported here only. Defaults to [stopRequested].
     */
    fun boundaryRequested(): ExportWaitReason? = stopRequested()
}

sealed interface JobOutcome {
    /** All chapters done and outputs assembled. [outputs] are the final files; the worker persists DONE and fires hooks. */
    data class Done(val outputs: List<ExportOutput> = emptyList()) : JobOutcome

    /** Parked with checkpoints kept. [reason] is persisted to `waitReason`; status becomes WAITING (PAUSED for USER). */
    data class Waiting(val reason: ExportWaitReason, val message: String? = null) : JobOutcome

    /** Unrecoverable (e.g. book removed, nothing to export). Persisted as FAILED with [message]. */
    data class Failed(val message: String) : JobOutcome
}

/** Progress snapshot handed to [ExportHooks.onProgress]; throttled by the runner to at most one call per ~2 s. */
data class JobProgress(
    val jobId: String,
    val title: String,
    val doneChapters: Int,
    val totalChapters: Int,
    val currentChapterTitle: String?,
    /** Null until enough data to extrapolate (see [ExportEstimator.remainingSeconds]). */
    val etaSeconds: Long?,
    /** True while remuxing/tagging volumes after all chapters are rendered. */
    val assembling: Boolean = false,
    val assemblyPart: Int = 0,
    val assemblyParts: Int = 0,
    /** 0..1 of the chapter being made, so the percentage moves inside a long chapter. */
    val chapterFraction: Float = 0f,
)

/**
 * Callbacks out of the runner. All methods have no-op defaults and are invoked from the runner's coroutine;
 * implementations must not block for long. Notification and library registration (LibraryRegistrar) plug in here.
 */
interface ExportHooks {
    suspend fun onProgress(progress: JobProgress) {}

    /** After a chapter's output is committed and its row marked DONE. */
    suspend fun onChapterDone(jobId: String, chapterId: String, ord: Int) {}

    /** After the job finished successfully, with its final outputs (library registration, "Ready" notification). */
    suspend fun onJobDone(jobId: String, title: String, spec: ExportSpec, outputs: List<ExportOutput>) {}

    /** After the job parked or failed ([outcome] is Waiting or Failed). */
    suspend fun onJobStopped(jobId: String, title: String, outcome: JobOutcome) {}
}

/** Runs one job from its persisted checkpoints to completion (design §4). Implemented by `ExportJobRunner` (T8a). */
interface JobRunner {
    /**
     * Runs job [jobId] until done, parked or failed. Resumes from persisted chapter rows. Must poll [stop] between
     * chapters (and inside long synthesis where possible) and park with the returned reason, keeping checkpoints.
     * Never throws for expected conditions (missing voice, storage full, missing content); those are [JobOutcome]s.
     * Rethrows CancellationException. Always closes its [ExportSynth] before returning.
     */
    suspend fun run(jobId: String, hooks: ExportHooks, stop: StopSignal): JobOutcome
}
