package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.recs.Recommender

/** One tag across the library: [key] is [Recommender.genreKey], [name] the display spelling. */
data class TagCount(val key: String, val name: String, val count: Int)

/** Tags are a book's stored genres ('\n'-joined in the database), compared by [Recommender.genreKey]. */
object Tags {
    const val MAX_SHOWN = 12
    private val WHITESPACE = Regex("\\s+")

    fun key(tag: String) = Recommender.genreKey(tag)

    /** Trimmed, single-spaced, first letter upper-cased. */
    fun display(tag: String): String =
        tag.trim().replace(WHITESPACE, " ").replaceFirstChar { it.uppercase() }

    /** Distinct by key (first spelling wins), blanks dropped, order kept. */
    fun distinct(raw: List<String>): List<String> =
        raw.map(::display).filter { key(it).isNotEmpty() }.distinctBy(::key)

    fun parse(stored: String?): List<String> = distinct(stored.orEmpty().split('\n'))

    fun join(tags: List<String>): String? = distinct(tags).joinToString("\n").ifEmpty { null }

    fun has(genres: List<String>, key: String) = genres.any { key(it) == key }

    /** Every tag over [books] with how many books carry it, most used first. */
    fun counts(books: List<List<String>>): List<TagCount> {
        val names = LinkedHashMap<String, String>()
        val n = HashMap<String, Int>()
        books.forEach { g -> distinct(g).forEach { names.putIfAbsent(key(it), it); n.merge(key(it), 1, Int::plus) } }
        return names.map { (k, v) -> TagCount(k, v, n.getValue(k)) }
            .sortedWith(compareByDescending<TagCount> { it.count }.thenBy { it.name.lowercase() })
    }
}
