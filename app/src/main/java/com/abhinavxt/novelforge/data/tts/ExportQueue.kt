package com.abhinavxt.novelforge.data.tts

import kotlinx.coroutines.CancellationException

/**
 * Picks the chapters a bulk audio export has to produce. Pure and instant: it must never fetch
 * chapter text, because the export screen shows no progress until the first chapter starts, and
 * fetching a long book's chapters over the network first looked like the Export button did nothing.
 */
fun <T> selectChaptersToExport(
    chapters: List<T>,
    idOf: (T) -> String,
    numberOf: (T) -> Int,
    alreadyExported: Set<String>,
    range: IntRange? = null
): List<T> = chapters.filter { chapter ->
    idOf(chapter) !in alreadyExported && (range == null || numberOf(chapter) in range)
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
    maxConsecutiveFailures: Int = MAX_CONSECUTIVE_LOAD_FAILURES
): BulkExportResult {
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
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One chapter failing to synthesize must not stop the rest; the exporter has already logged it.
            }
        } finally {
            setExporting(info.chapterId, false)
        }
    }
    return BulkExportResult(saved, unavailable, firstUnavailable, failure, aborted)
}
