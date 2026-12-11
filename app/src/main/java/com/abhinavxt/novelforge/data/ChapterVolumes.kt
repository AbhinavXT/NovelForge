package com.abhinavxt.novelforge.data

private val VOLUME_PREFIX = Regex("""^\s*(?:volume|vol\.?|book)\s*(\d+|[ivx]{1,5})(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)

private val ROMAN = listOf("", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI", "XII", "XIII", "XIV", "XV", "XVI", "XVII", "XVIII", "XIX", "XX")

/** "Vol. 2: Chapter 5" -> 2, "Book IV - ..." -> 4; null when the title does not start with a volume marker. Roman numerals I-XX only. */
fun volumeOf(title: String): Int? {
    val token = VOLUME_PREFIX.find(title)?.groupValues?.get(1) ?: return null
    token.toIntOrNull()?.let { return it }
    val n = ROMAN.indexOf(token.uppercase())
    return if (n > 0) n else null
}

/**
 * Where volume headers go in a list shown in this order: index -> volume, at the first chapter of each volume.
 * Titles with no volume belong to the previous group. Empty unless two or more distinct volumes appear.
 */
fun volumeHeaders(titles: List<String>): Map<Int, Int> {
    val headers = LinkedHashMap<Int, Int>()
    var current: Int? = null
    titles.forEachIndexed { i, t ->
        val v = volumeOf(t) ?: return@forEachIndexed
        if (v != current) { headers[i] = v; current = v }
    }
    return if (headers.values.toSet().size >= 2) headers else emptyMap()
}
