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
