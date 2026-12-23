package com.abhinavxt.novelforge.data.tts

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
enum class NothingToExport { NONE_IN_RANGE, ALL_DONE, ALREADY_QUEUED }

/** Null when [queueSize] chapters will run; otherwise the reason to show the user. */
fun nothingToExportReason(queueSize: Int, chaptersInRange: Int): NothingToExport? = when {
    queueSize > 0 -> null
    chaptersInRange == 0 -> NothingToExport.NONE_IN_RANGE
    else -> NothingToExport.ALL_DONE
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
