package com.abhinavxt.novelforge.data.audiobook

/** Pure playback arithmetic for [AudiobookPlayer]; no Android types. Positions are within a track unless noted. */
object AudiobookMath {
    const val SKIP_BACK_MS = 10_000L
    const val SKIP_FORWARD_MS = 30_000L
    const val RESTART_THRESHOLD_MS = 3_000L
    const val TICK_MS = 500L
    const val SAVE_INTERVAL_MS = 15_000L

    /** Index of the last chapter starting at or before the position; 0 when before the first or the list is empty. */
    fun chapterAt(chapters: List<AudioChapter>, trackIndex: Int, positionMs: Long): Int {
        val i = chapters.indexOfLast { it.trackIndex < trackIndex || (it.trackIndex == trackIndex && it.startMs <= positionMs) }
        return i.coerceAtLeast(0)
    }

    /** End of chapter [index] within its track: the next chapter's start in the same track, else the track duration. */
    fun chapterEndMs(chapters: List<AudioChapter>, index: Int, trackDurationMs: Long): Long {
        val next = chapters.getOrNull(index + 1)
        return if (next != null && next.trackIndex == chapters[index].trackIndex) next.startMs else trackDurationMs
    }

    /** Chapter to jump to on "previous": restart the current one when more than 3 s in, else the one before. */
    fun previousChapterTarget(chapters: List<AudioChapter>, index: Int, positionMs: Long): Int {
        val c = chapters.getOrNull(index) ?: return 0
        return if (positionMs - c.startMs > RESTART_THRESHOLD_MS) index else (index - 1).coerceAtLeast(0)
    }

    /** True once the position is within one ticker step of the chapter end (the 500 ms ticker cannot hit it exactly). */
    fun reachedChapterEnd(positionMs: Long, chapterEndMs: Long): Boolean =
        chapterEndMs > 0 && positionMs >= chapterEndMs - TICK_MS

    fun sleepRemainingMs(deadlineMs: Long, nowMs: Long): Long = (deadlineMs - nowMs).coerceAtLeast(0)

    /** Whole-book position from a track position; unknown (negative) durations count as 0. */
    fun globalPositionMs(trackDurationsMs: List<Long>, trackIndex: Int, positionMs: Long): Long =
        trackDurationsMs.take(trackIndex).sumOf { it.coerceAtLeast(0) } + positionMs

    /** Inverse of [globalPositionMs]: (track index, position in track); past the end clamps to the last track's end. */
    fun locate(trackDurationsMs: List<Long>, globalMs: Long): Pair<Int, Long> {
        var rest = globalMs.coerceAtLeast(0)
        for ((i, d) in trackDurationsMs.withIndex()) {
            val len = d.coerceAtLeast(0)
            if (rest < len || i == trackDurationsMs.lastIndex) return i to minOf(rest, len)
            rest -= len
        }
        return 0 to 0
    }
}
