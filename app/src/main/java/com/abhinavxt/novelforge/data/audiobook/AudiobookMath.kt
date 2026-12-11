package com.abhinavxt.novelforge.data.audiobook

/** Pure playback arithmetic for [AudiobookPlayer]; no Android types. Positions are within a track unless noted. */
object AudiobookMath {
    const val SKIP_BACK_MS = 10_000L
    const val SKIP_FORWARD_MS = 30_000L
    const val RESTART_THRESHOLD_MS = 3_000L
    const val TICK_MS = 500L
    const val SAVE_INTERVAL_MS = 15_000L
    const val FINISHED_TAIL_MS = 30_000L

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

    /** Finished = on the last track and within the final 30 s (or past it); unknown duration never counts. */
    fun isFinished(trackIndex: Int, trackCount: Int, positionMs: Long, durationMs: Long): Boolean =
        trackCount > 0 && trackIndex == trackCount - 1 && durationMs > 0 && positionMs >= durationMs - FINISHED_TAIL_MS

    fun sleepRemainingMs(deadlineMs: Long, nowMs: Long): Long = (deadlineMs - nowMs).coerceAtLeast(0)

    /** END_OF_CHAPTER fires near the end, or when a late tick already landed in a later chapter. */
    fun endOfChapterTriggered(positionMs: Long, chapterEndMs: Long, prevChapter: Int, newChapter: Int): Boolean =
        newChapter > prevChapter || reachedChapterEnd(positionMs, chapterEndMs)

    /** Where a skip lands: [step] tracks away (0 = same track); for step != 0, [ms] is the overflow past the track edge. */
    data class SkipTarget(val step: Int, val ms: Long)

    fun skipTarget(positionMs: Long, deltaMs: Long, durationMs: Long): SkipTarget {
        val t = positionMs + deltaMs
        return when {
            durationMs <= 0 -> SkipTarget(0, t.coerceAtLeast(0)) // unknown duration: stay in this track
            t < 0 -> SkipTarget(-1, -t)
            t > durationMs -> SkipTarget(1, t - durationMs)
            else -> SkipTarget(0, t)
        }
    }
}
