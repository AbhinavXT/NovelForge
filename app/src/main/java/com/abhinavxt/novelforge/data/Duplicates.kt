package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.model.Novel
import java.text.Normalizer

private val TRAILING_TAG = Regex("""\s*[(\[{][^)\]}]*[)\]}]\s*$""")
private val COMBINING_MARKS = Regex("\\p{Mn}+")
private val NOT_WORD = Regex("[^\\p{L}\\p{N}\\s]")
private val SPACES = Regex("\\s+")

/**
 * A title reduced to what identifies the book: case, accents, punctuation, a leading "the" and
 * trailing tags such as "(Novel)" or "[Official]" do not count. Blank in, blank out.
 */
fun normalizeTitle(title: String): String {
    var t = title.trim()
    // Tags first, while the brackets are still there. A title that is only a tag is kept whole.
    while (true) {
        val stripped = t.replace(TRAILING_TAG, "")
        if (stripped.isBlank() || stripped == t) break
        t = stripped
    }
    t = Normalizer.normalize(t, Normalizer.Form.NFKD).replace(COMBINING_MARKS, "").lowercase()
    t = t.replace("&", " and ").replace(NOT_WORD, " ").replace(SPACES, " ").trim()
    if (t.startsWith("the ")) t = t.removePrefix("the ").trim()
    return t
}

/**
 * Library titles that look like [candidate]: same normalized title and same content type (a manhwa
 * and its source novel are not duplicates), a different id. Blank titles never match.
 */
fun findDuplicates(candidate: Novel, library: List<Novel>): List<Novel> {
    val key = normalizeTitle(candidate.title)
    if (key.isEmpty()) return emptyList()
    return library.filter {
        it.id != candidate.id && it.contentType == candidate.contentType && normalizeTitle(it.title) == key
    }
}
