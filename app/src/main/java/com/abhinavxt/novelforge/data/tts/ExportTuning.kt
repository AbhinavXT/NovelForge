package com.abhinavxt.novelforge.data.tts

/** Pure helpers that make audio export faster; kept free of Android types so they unit-test. */

/** Cores faster than the slowest one (big/prime cluster); all of them when every core runs at one speed. */
internal fun fastCoreCount(maxFreqs: List<Long>): Int {
    val min = maxFreqs.minOrNull() ?: return 0
    return maxFreqs.count { it > min }.takeIf { it > 0 } ?: maxFreqs.size
}

/** Threads for an export: the fast cores, capped, never below what playback uses. Unreadable freqs: half the cores. */
internal fun exportThreadCount(maxFreqs: List<Long>, cores: Int, playbackThreads: Int, cap: Int = 6): Int {
    val fast = if (maxFreqs.isEmpty()) maxOf(2, cores / 2) else fastCoreCount(maxFreqs)
    return fast.coerceAtMost(cap).coerceAtLeast(playbackThreads)
}
