package com.abhinavxt.novelforge.data.tts.export

/**
 * Expands file-name patterns. Tokens: `{book} {author} {n} {n:000} {chapter} {voice} {part} {date} {range}`.
 * `[ ... ]` is an optional group, dropped entirely when every token inside it is empty (used for the part suffix).
 *
 * Token *values* are sanitised exactly like the legacy exporter (`AudioExporter.sanitizeName`); literal text in the
 * pattern is kept except for characters illegal in file names. Defaults reproduce legacy names:
 * chapter `{chapter}_{voice}` and book `{book}_audiobook[ - Part {part}]`.
 */
object NamingPattern {
    const val DEFAULT_CHAPTER = "{chapter}_{voice}"
    const val DEFAULT_BOOK = "{book}_audiobook[ - Part {part}]"

    /** Default book name of a partial-range export: the range keeps it from overwriting another export of the book. */
    const val DEFAULT_BOOK_RANGE = "{book}_ch{range}_audiobook[ - Part {part}]"

    val KNOWN_TOKENS = setOf("book", "author", "n", "chapter", "voice", "part", "date", "range")

    /** "20-21", or "21" for one chapter. */
    fun rangeText(first: Int, last: Int): String = if (first == last) "$first" else "$first-$last"

    private val TOKEN = Regex("\\{([a-zA-Z]+)(?::(0+))?\\}")
    private val GROUP = Regex("\\[([^\\[\\]]*)\\]")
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
        val range: String = "",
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
        return clean(out.toString()).ifEmpty { clean(sanitize(values.book)).ifEmpty { "audio" } }
    }

    /** Max UTF-8 bytes of a base name; leaves room for ".ext" and " (nn)" inside the 255-byte file-name limit. */
    const val MAX_BASE_BYTES = 240

    /** Trims, strips trailing dots/spaces, guards "."/"..", caps at [maxBytes] UTF-8 bytes. */
    private fun clean(raw: String, maxBytes: Int = MAX_BASE_BYTES): String {
        val t = truncateUtf8(raw.trim(), maxBytes).trimEnd('.', ' ')
        return if (t.isEmpty() || t.all { it == '.' }) "" else avoidDeviceName(t)
    }

    private val DEVICE_NAME = Regex("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])")

    /** Windows/FAT reject device names (with or without extension): "CON", "nul.txt" become "CON_", "nul_.txt". */
    private fun avoidDeviceName(name: String): String {
        val dot = name.indexOf('.')
        val stem = if (dot < 0) name else name.substring(0, dot)
        return if (DEVICE_NAME.matches(stem.trimEnd(' '))) stem + "_" + name.substring(stem.length) else name
    }

    /** Truncates to at most [maxBytes] UTF-8 bytes without splitting a code point. */
    fun truncateUtf8(s: String, maxBytes: Int): String {
        var bytes = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val len = if (cp < 0x80) 1 else if (cp < 0x800) 2 else if (cp < 0x10000) 3 else 4
            if (bytes + len > maxBytes) break
            bytes += len
            i += Character.charCount(cp)
        }
        return s.substring(0, i)
    }

    /** Replaces characters illegal in file names and drops invisible format characters (bidi overrides, zero-width). */
    private fun literal(s: String) = ILLEGAL_LITERAL.replace(s, "_").filter { Character.getType(it) != Character.FORMAT.toInt() }

    private fun value(m: MatchResult, v: Values): String {
        val width = m.groupValues[2].length
        return when (m.groupValues[1]) {
            "book" -> sanitize(v.book)
            "author" -> sanitize(v.author)
            "chapter" -> sanitize(v.chapter)
            "voice" -> sanitize(v.voice)
            "date" -> sanitize(v.date)
            "range" -> sanitize(v.range)
            "n" -> v.n?.toString()?.padStart(width, '0') ?: ""
            "part" -> v.part?.toString() ?: ""
            else -> ""
        }
    }

    /**
     * Returns [name] if not in [taken] (compared case-insensitively), else `name (2)`, `name (3)`, ...
     * [taken] holds names without extension (see [OutputTarget.existingNames]). The result stays within
     * [MAX_BASE_BYTES] bytes including the suffix (the base is truncated).
     */
    fun uniqueName(name: String, taken: Set<String>): String {
        val lower = taken.mapTo(HashSet()) { it.lowercase() }
        if (name.lowercase() !in lower) return name
        var i = 2
        while (true) {
            val suffix = " ($i)"
            val base = clean(truncateUtf8(name, MAX_BASE_BYTES - suffix.length)).ifEmpty { "audio" }
            val candidate = base + suffix
            if (candidate.lowercase() !in lower) return candidate
            i++
        }
    }
}
