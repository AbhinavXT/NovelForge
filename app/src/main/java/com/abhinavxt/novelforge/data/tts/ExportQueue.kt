package com.abhinavxt.novelforge.data.tts

import kotlinx.coroutines.CancellationException

/**
 * Picks the chapters a bulk audio export has to produce. [range] holds 1-based list positions, as the Range dialog shows them (not chapter numbers, which can repeat, skip or start elsewhere).
 * Pure and instant: it must never fetch chapter text, because the export screen shows no progress until the first chapter starts, and
 * fetching a long book's chapters over the network first looked like the Export button did nothing.
 */
fun <T> selectChaptersToExport(
    chapters: List<T>,
    idOf: (T) -> String,
    alreadyExported: Set<String>,
    range: IntRange? = null
): List<T> = chapters.filterIndexed { index, chapter ->
    idOf(chapter) !in alreadyExported && (range == null || index + 1 in range)
}

/** What a Range dialog tells the user: how many chapters the span holds and how many of them have audio already. */
data class RangeExportCounts(val toExport: Int, val alreadyExported: Int)

/** Counts the chapters at 1-based list positions [from]..[to]. Positions outside the list are ignored. */
fun <T> countRangeExport(chapters: List<T>, idOf: (T) -> String, alreadyExported: Set<String>, from: Int, to: Int): RangeExportCounts {
    val inRange = chapters.filterIndexed { index, _ -> index + 1 in from..to }
    val done = inRange.count { idOf(it) in alreadyExported }
    return RangeExportCounts(inRange.size - done, done)
}

/** 1-based list position of the chapter numbered [number], or null when there is none (or no reading progress). */
fun <T> positionOfChapterNumber(chapters: List<T>, numberOf: (T) -> Int, number: Int, hasProgress: Boolean): Int? {
    if (!hasProgress) return null
    val index = chapters.indexOfFirst { numberOf(it) == number }
    return if (index < 0) null else index + 1
}

/** Why a bulk export has nothing to run, so the tap can say so instead of doing nothing. */
enum class NothingToExport { NONE_IN_RANGE, ALL_DONE }

/** Null when [queueSize] chapters will run; otherwise the reason to show the user. */
fun nothingToExportReason(queueSize: Int, chaptersInRange: Int): NothingToExport? = when {
    queueSize > 0 -> null
    chaptersInRange == 0 -> NothingToExport.NONE_IN_RANGE
    else -> NothingToExport.ALL_DONE
}

/**
 * Text to synthesize for one chapter: [inline] when present, otherwise whatever [load] returns
 * (downloaded or fetched from the source). Returns null when there is no usable text or loading
 * failed, so the caller can tell the user; cancellation is never swallowed.
 */
suspend fun loadExportText(inline: String, load: (suspend () -> String?)?): String? {
    if (inline.isNotBlank()) return inline
    if (load == null) return null
    return try {
        load()?.takeIf { it.isNotBlank() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

/** Why chapters of a bulk export could not be turned into audio. */
enum class ExportFailure { OFFLINE, SOURCE_ERROR, NO_TEXT }

data class BulkExportResult(
    val saved: Int,
    val unavailable: Int,
    val firstUnavailable: String?,
    val failure: ExportFailure?,
    /** Chapters whose text loaded but that could not be turned into audio. */
    val failedExports: Int = 0,
    /** True when the run stopped early after repeated load failures. */
    val aborted: Boolean
)

/** Consecutive chapters that may fail to load before a bulk export gives up. */
const val MAX_CONSECUTIVE_LOAD_FAILURES = 3

/**
 * The loop behind "Export" / "Range": for each chapter it marks the chapter as exporting (so the UI shows
 * progress while text is loading), loads its text, and hands it to [export]. Chapters whose text cannot be
 * loaded are counted; after [MAX_CONSECUTIVE_LOAD_FAILURES] in a row the run stops, because every further
 * chapter would just wait out its own network timeout. [export] returns whether the chapter was saved.
 * Cancellation propagates and stops further loads.
 */
suspend fun runBulkExport(
    chapters: List<AudioExporter.ExportChapterInfo>,
    alreadyExported: Set<String>,
    loadContent: (suspend (chapterId: String) -> String?)?,
    setExporting: (chapterId: String, exporting: Boolean) -> Unit,
    export: suspend (info: AudioExporter.ExportChapterInfo, text: String) -> Boolean,
    onEachComplete: ((String) -> Unit)? = null,
    maxConsecutiveFailures: Int = MAX_CONSECUTIVE_LOAD_FAILURES,
    /** Asked when a load returns nothing without an error: sources often swallow network errors and return null. */
    isOnline: () -> Boolean = { true }
): BulkExportResult {
    var failedExports = 0
    var saved = 0
    var unavailable = 0
    var firstUnavailable: String? = null
    var failure: ExportFailure? = null
    var consecutive = 0
    var aborted = false
    for (info in chapters) {
        if (info.chapterId in alreadyExported) continue
        setExporting(info.chapterId, true)
        try {
            var loadError: Throwable? = null
            val loader: (suspend () -> String?)? = loadContent?.let { load ->
                {
                    try {
                        load(info.chapterId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        loadError = e
                        throw e
                    }
                }
            }
            val text = loadExportText(info.content, loader)
            if (text == null) {
                unavailable++
                consecutive++
                if (firstUnavailable == null) firstUnavailable = info.chapterTitle
                val err = loadError
                failure = when {
                    err is java.io.IOException -> ExportFailure.OFFLINE
                    err != null -> ExportFailure.SOURCE_ERROR
                    !isOnline() -> ExportFailure.OFFLINE
                    else -> failure ?: ExportFailure.NO_TEXT
                }
                if (consecutive >= maxConsecutiveFailures) {
                    aborted = true
                    break
                }
                continue
            }
            consecutive = 0
            try {
                if (export(info, text)) {
                    saved++
                    onEachComplete?.invoke(info.chapterId)
                } else {
                    failedExports++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One chapter failing to synthesize must not stop the rest; the exporter has already logged it.
                failedExports++
            }
        } finally {
            setExporting(info.chapterId, false)
        }
    }
    return BulkExportResult(saved, unavailable, firstUnavailable, failure, failedExports, aborted)
}

/**
 * The voice shown as current. While the saved engine has not finished loading (a Piper model takes a moment,
 * and Google's engine is ready first), the active engine is still the default one; showing its voice made the
 * chosen Piper voice look replaced, and exports used it. The saved choice wins until its engine is active.
 */
fun resolveCurrentVoice(
    all: List<VoiceInfo>,
    activeCurrentId: String?,
    activeEngineId: String,
    savedEngineId: String,
    savedVoiceId: String?
): VoiceInfo? {
    if (activeEngineId != savedEngineId && savedVoiceId != null) {
        all.find { it.id == savedVoiceId && (it.engineId.isBlank() || it.engineId == savedEngineId) }?.let { return it }
    }
    return all.find { it.id == activeCurrentId }
}

enum class ExportVoiceStatus { READY, LOADING, FALLBACK }

/**
 * Whether an export may start with the user's chosen voice. Exports only ever use the chosen voice:
 * LOADING when it (or an engine switch) is still loading, FALLBACK when it could not be loaded and the
 * system voice stands in for read-aloud, READY when the chosen engine is the one that would speak.
 * A chosen engine that is not active yet with nothing loading and no fallback can only be the moment
 * between a load finishing and its engine being activated, so it is LOADING too, never a lasting refusal.
 */
fun exportVoiceStatus(
    preferredEngineId: String,
    activeEngineId: String,
    engineLoading: Boolean,
    inFallback: Boolean
): ExportVoiceStatus = when {
    engineLoading -> ExportVoiceStatus.LOADING
    inFallback -> ExportVoiceStatus.FALLBACK
    preferredEngineId == activeEngineId -> ExportVoiceStatus.READY
    else -> ExportVoiceStatus.LOADING
}

/**
 * Chapters saved per running bulk export, so cancelling can say how many were saved. Each job has its own
 * counter: a single-chapter export or a second bulk export started meanwhile cannot reset or change another's.
 */
class BulkSavedCounters {
    private val live = java.util.concurrent.ConcurrentHashMap<Any, java.util.concurrent.atomic.AtomicInteger>()

    fun open(key: Any): java.util.concurrent.atomic.AtomicInteger =
        java.util.concurrent.atomic.AtomicInteger(0).also { live[key] = it }

    fun close(key: Any) {
        live.remove(key)
    }

    /** Saved so far across the bulk exports still running. */
    fun total(): Int = live.values.sumOf { it.get() }
}

/**
 * One chapter of a bulk export, if the voice is still the one the export [pin]ned. If it changed, [onChanged]
 * runs and the whole run stops by cancellation. The check is made before the chapter only (the chapter checks
 * each line itself): a chapter that finished is always counted, even if the voice changed just after it.
 */
suspend fun exportWithPinnedVoice(
    pin: String,
    current: () -> String,
    onChanged: () -> Unit,
    export: suspend () -> Boolean
): Boolean {
    if (current() != pin) {
        onChanged()
        throw CancellationException("The voice changed during the export")
    }
    return export()
}
