package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.model.Chapter

/**
 * A series' scanlator group choices. [hidden] groups' chapters are dropped; with [dedupe], one chapter is kept
 * per chapter number, taken from the first group in [preferred] that has it.
 */
data class GroupPrefs(
    val hidden: Set<String> = emptySet(),
    val preferred: List<String> = emptyList(),
    val dedupe: Boolean = false
) {
    val isDefault: Boolean get() = hidden.isEmpty() && preferred.isEmpty() && !dedupe
}

private val GROUP_REGEX = Regex("""\[([^\[\]]+)\]\s*$""")
private val NUMBER_REGEX = Regex("""(?i)\bch(?:apter)?\.?\s*(\d+(?:\.\d+)?)""")

/** The scanlator group in a title's trailing brackets ("Ch. 12 - Title [Group]"), or null. */
fun chapterGroup(title: String): String? =
    GROUP_REGEX.find(title.trim())?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

/** The chapter number in a title, normalised ("012" -> "12", "12.50" -> "12.5"); null for "Oneshot" and the like. */
fun chapterNumberKey(title: String): String? {
    val raw = NUMBER_REGEX.find(title)?.groupValues?.get(1) ?: return null
    val parts = raw.split('.')
    val whole = parts[0].trimStart('0').ifEmpty { "0" }
    val fraction = parts.getOrNull(1)?.trimEnd('0').orEmpty()
    return if (fraction.isEmpty()) whole else "$whole.$fraction"
}

/** Each parsed group with how many chapters carry it, most chapters first. */
fun chapterGroups(chapters: List<Chapter>): List<Pair<String, Int>> =
    chapters.mapNotNull { chapterGroup(it.title) }
        .groupingBy { it }.eachCount()
        .entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .map { it.key to it.value }

/**
 * [chapters] without hidden groups and, with [GroupPrefs.dedupe], one per chapter number: the first whose group
 * is in [GroupPrefs.preferred] (earliest preferred group wins), else the first in source order. Chapters with no
 * group are never hidden; chapters with no parsable number (title or declared) are never deduplicated. Order is preserved.
 */
fun visibleChapters(chapters: List<Chapter>, prefs: GroupPrefs): List<Chapter> {
    if (prefs.isDefault) return chapters
    val shown = chapters.filter { chapterGroup(it.title)?.let { g -> g in prefs.hidden } != true }
    if (!prefs.dedupe) return shown
    val chosen = HashMap<String, Chapter>()
    for (chapter in shown) {
        val key = dedupeKey(chapter) ?: continue
        val current = chosen[key]
        if (current == null || rank(chapter, prefs) < rank(current, prefs)) chosen[key] = chapter
    }
    return shown.filter { c ->
        val key = dedupeKey(c)
        key == null || chosen[key] === c
    }
}

private fun dedupeKey(chapter: Chapter): String? =
    chapterNumberKey(chapter.title) ?: formatChapterNumber(chapter.chapterNumber)

private fun rank(chapter: Chapter, prefs: GroupPrefs): Int {
    val index = chapterGroup(chapter.title)?.let { prefs.preferred.indexOf(it) } ?: -1
    return if (index >= 0) index else Int.MAX_VALUE
}
