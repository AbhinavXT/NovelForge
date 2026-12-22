package com.abhinavxt.novelforge.data.tts.export

import java.io.Closeable
import java.io.OutputStream

// Contracts between the parallel export tasks. No Android types: locations are opaque URI strings
// (content:// or file://) so every implementation is unit-testable with fakes. Keep these stable.

/** Why a job is parked. Persisted as the enum name in `audio_export_jobs.waitReason`. */
enum class ExportWaitReason { USER, TIME_LIMIT, STORAGE_FULL, LOW_MEMORY, CONTENT, CONSTRAINTS, VOICE_MISSING }

/** A finished output file (chapter file or M4B/WAV volume). `outputsJson` is a list of these. */
data class ExportOutput(
    val uri: String,
    /** 1-based volume number for books; 0 for single chapter files. */
    val volume: Int,
    /** Reading-order positions covered (inclusive). */
    val firstOrd: Int,
    val lastOrd: Int,
    val bytes: Long,
)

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
)

/**
 * A voice opened from a [VoiceSpec]. Owns its own model instance; never touches the reader's engines.
 * Not thread-safe: one caller at a time.
 */
interface ExportSynth : Closeable {
    /** Sample rate of every PCM block returned by [synthesize]. Constant for the object's lifetime. */
    val sampleRate: Int

    /**
     * Synthesises [text] to mono 16-bit PCM at [sampleRate]. Speed/pitch/pauses come from the [VoiceSpec]; pauses
     * between sentences are included in the result. [castKey] selects a character voice from the snapshotted cast;
     * null/unknown = the narrator voice. Suspends cooperatively and throws [kotlin.coroutines.cancellation.CancellationException]
     * on cancellation. Returns an empty array for text with nothing speakable. Throws [ExportSynthException] on engine failure.
     */
    suspend fun synthesize(text: String, castKey: String? = null): ShortArray

    /** Releases the model. Idempotent. */
    override fun close()
}

class ExportSynthException(message: String, cause: Throwable? = null) : Exception(message, cause)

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

    /** Creates a hidden temporary output for a file that will be named [displayName] (with extension) of type [mime]. */
    fun createTemp(displayName: String, mime: String): TempOutput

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

    /** Deletes the file. Returns false if it did not exist. */
    fun delete(uri: String): Boolean

    /** Atomically replaces the content of [uri] with [temp] (append/update). Returns the (possibly new) URI. */
    fun replace(uri: String, temp: TempOutput): String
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
     * Starts a file. [out] receives the complete container (header, tags, data). The returned session is used by one
     * thread; [Session.finish] must be called exactly once, and flushes but does not close [out].
     */
    fun open(sampleRate: Int, bitrateKbps: Int, tags: AudioTags, out: OutputStream): Session

    interface Session : Closeable {
        /** Appends [length] samples of mono 16-bit PCM from [pcm] starting at [offset]. */
        fun write(pcm: ShortArray, offset: Int = 0, length: Int = pcm.size - offset)

        /** Finalises the container (patch headers, write trailers). Returns total duration in ms. */
        fun finish(): Long

        /** Releases codec resources without finalising; safe after [finish]. */
        override fun close()
    }
}

/** Cooperative stop signal from the worker (WorkManager stop reasons, user pause). */
fun interface StopSignal {
    /** Non-null when the runner should finish/abandon the current chapter and return [JobOutcome.Stopped]. */
    fun stopRequested(): ExportWaitReason?
}

sealed interface JobOutcome {
    /** All chapters done and outputs assembled; `outputsJson` and counters are already persisted. */
    data object Done : JobOutcome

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
