package com.abhinavxt.novelforge.data

// Roman numerals only after Volume/Vol and only when followed by a separator, the end or "Chapter"/"Ch" ("Book I Am Back" is not a volume); arabic capped at 3 digits.
private val VOLUME_PREFIX = Regex(
    """^\s*(?:(?:volume|vol\.?)\s*(?:(\d{1,3})(?![\p{L}\p{N}])|([ivx]{1,5})(?=\s*(?:[:\-\u2013.,]|$)|\s+ch(?:apter)?(?![\p{L}])))|book\s*(\d{1,3})(?![\p{L}\p{N}]))""",
    RegexOption.IGNORE_CASE
)

private val ROMAN = listOf("", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI", "XII", "XIII", "XIV", "XV", "XVI", "XVII", "XVIII", "XIX", "XX")

/** "Vol. 2: Chapter 5" -> 2, "Vol. IV - ..." -> 4; null when the title does not start with a volume marker. Roman numerals I-XX only. */
fun volumeOf(title: String): Int? {
    val g = VOLUME_PREFIX.find(title)?.groupValues ?: return null
    val token = g[1].ifEmpty { g[2] }.ifEmpty { g[3] }
    token.toIntOrNull()?.let { return it }
    val n = ROMAN.indexOf(token.uppercase())
    return if (n > 0) n else null
}

/**
 * Where volume headers go in a list shown in this order: index -> volume, at the first chapter of each volume.
 * Titles with no volume belong to the previous group. Empty unless two or more volumes appear in a strictly ascending or descending run.
 */
fun volumeHeaders(titles: List<String>): Map<Int, Int> {
    val headers = LinkedHashMap<Int, Int>()
    var current: Int? = null
    titles.forEachIndexed { i, t ->
        val v = volumeOf(t) ?: return@forEachIndexed
        if (v != current) { headers[i] = v; current = v }
    }
    val seq = headers.values.toList()
    // Mixed order (sorted by number/date) would repeat headers: only group when volumes never return to an earlier one.
    val monotonic = seq.zipWithNext().all { (a, b) -> a < b } || seq.zipWithNext().all { (a, b) -> a > b }
    return if (seq.size >= 2 && monotonic) headers else emptyMap()
}
