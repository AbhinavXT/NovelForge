package com.abhinavxt.novelforge.worker

import com.abhinavxt.novelforge.data.model.Chapter

/** Auto-download settings. [maxPerTitle] and [unreadLimit] of 0 mean "no limit". */
data class AutoDownloadSettings(
    val enabled: Boolean,
    val include: Set<Long>,
    val exclude: Set<Long>,
    val maxPerTitle: Int,
    val unreadLimit: Int
)

/**
 * Which of a title's new chapters to queue. Exclude wins over include; an empty include means every
 * category, and a title with no category matches only then. A title with more than [AutoDownloadSettings.unreadLimit]
 * unread chapters is skipped. The oldest chapters are taken first so reading order is kept.
 */
fun autoDownloadChapters(
    s: AutoDownloadSettings,
    titleCategories: Set<Long>,
    unreadBefore: Int,
    newChapters: List<Chapter>
): List<Chapter> {
    if (!s.enabled) return emptyList()
    if (titleCategories.any { it in s.exclude }) return emptyList()
    if (s.include.isNotEmpty() && titleCategories.none { it in s.include }) return emptyList()
    if (s.unreadLimit > 0 && unreadBefore > s.unreadLimit) return emptyList()
    val ordered = newChapters.sortedBy { it.number }
    return if (s.maxPerTitle > 0) ordered.take(s.maxPerTitle) else ordered
}
