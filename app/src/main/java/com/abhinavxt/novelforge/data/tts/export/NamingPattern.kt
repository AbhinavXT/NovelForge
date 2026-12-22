package com.abhinavxt.novelforge.data.tts.export

/**
 * Expands file-name patterns. Tokens: `{book} {author} {n} {n:000} {chapter} {voice} {part} {date}`.
 * `[ ... ]` is an optional group, dropped entirely when every token inside it is empty (used for the part suffix).
 *
 * Token *values* are sanitised exactly like the legacy exporter (`AudioExporter.sanitizeName`); literal text in the
 * pattern is kept except for characters illegal in file names. Defaults reproduce legacy names:
 * chapter `{chapter}_{voice}` and book `{book}_audiobook[ - Part {part}]`.
 */
object NamingPattern {
    const val DEFAULT_CHAPTER = "{chapter}_{voice}"
    const val DEFAULT_BOOK = "{book}_audiobook[ - Part {part}]"

    val KNOWN_TOKENS = setOf("book", "author", "n", "chapter", "voice", "part", "date")

    private val TOKEN = Regex("\\{([a-zA-Z]+)(?::(0+))?}")
    private val GROUP = Regex("\\[([^\\[\\]]*)]")
    private val ILLEGAL_LITERAL = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")

    /** Same rule as `AudioExporter.sanitizeName`. */
    fun sanitize(name: String): String =
        name.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").replace(Regex("\\s+"), "_").take(100)

    /** Values for one file. Blank/null values render as empty; [n] is the 1-based chapter number. */
    data class Values(
        val book: String = "",
        val author: String = "",
        val n: Int? = null,
        val chapter: String = "",
        val voice: String = "",
        val part: Int? = null,
        val date: String = "",
    )

    /** Returns the unknown token names used in [pattern] (for live validation in the dialog). */
    fun unknownTokens(pattern: String): List<String> =
        TOKEN.findAll(pattern).map { it.groupValues[1] }.filter { it !in KNOWN_TOKENS }.distinct().toList()

    /** Renders [pattern] without extension. Never returns blank: falls back to the sanitised book or "audio". */
    fun render(pattern: String, values: Values): String {
        val withGroups = GROUP.replace(pattern) { m ->
            val inner = m.groupValues[1]
            val tokens = TOKEN.findAll(inner).toList()
            if (tokens.isNotEmpty() && tokens.all { value(it, values).isEmpty() }) "" else inner
        }
        val out = StringBuilder()
        var last = 0
        for (m in TOKEN.findAll(withGroups)) {
            out.append(literal(withGroups.substring(last, m.range.first)))
            out.append(value(m, values))
            last = m.range.last + 1
        }
        out.append(literal(withGroups.substring(last)))
        return out.toString().trim().ifEmpty { sanitize(values.book).ifEmpty { "audio" } }
    }

    private fun literal(s: String) = ILLEGAL_LITERAL.replace(s, "_")

    private fun value(m: MatchResult, v: Values): String {
        val width = m.groupValues[2].length
        return when (m.groupValues[1]) {
            "book" -> sanitize(v.book)
            "author" -> sanitize(v.author)
            "chapter" -> sanitize(v.chapter)
            "voice" -> sanitize(v.voice)
            "date" -> sanitize(v.date)
            "n" -> v.n?.toString()?.padStart(width, '0') ?: ""
            "part" -> v.part?.toString() ?: ""
            else -> ""
        }
    }

    /**
     * Returns [name] if not in [taken] (compared case-insensitively), else `name (2)`, `name (3)`, ...
     * [taken] holds names without extension.
     */
    fun uniqueName(name: String, taken: Set<String>): String {
        val lower = taken.mapTo(HashSet()) { it.lowercase() }
        if (name.lowercase() !in lower) return name
        var i = 2
        while ("$name ($i)".lowercase() in lower) i++
        return "$name ($i)"
    }
}
