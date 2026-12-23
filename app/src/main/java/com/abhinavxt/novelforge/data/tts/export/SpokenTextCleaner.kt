package com.abhinavxt.novelforge.data.tts.export

/**
 * Cleans a chapter for narration (audiobook export). Pure function, paragraph based, no Android types.
 *
 * The stored chapter text is never modified: this only decides what is *spoken*. Every deletion is
 * reported in [CleanResult.removed] with offsets into the ORIGINAL paragraph, and every spoken paragraph
 * keeps its [SpokenParagraph.sourceIndex], so a caller can map spoken text back to the original
 * (for resume / highlight) by re-inserting the removed spans.
 *
 * Bracketed notes are matched by bracket depth, so an emoticon like `:)` inside a note closes it early.
 * Rules are deliberately conservative: a false positive deletes story text.
 */
object SpokenTextCleaner {

    enum class Rule { TITLE_REPEAT, SEPARATOR, NOTE, URL, WATERMARK }

    enum class Kind { TEXT, PAUSE, ANNOUNCEMENT }

    /** [sourceIndex] is the index in the input list, or -1 for an inserted announcement. */
    data class SpokenParagraph(val text: String, val sourceIndex: Int, val kind: Kind = Kind.TEXT)

    /** A deleted range [start, end) of original paragraph [paragraphIndex]; [text] is what was removed. */
    data class Span(val paragraphIndex: Int, val start: Int, val end: Int, val rule: Rule, val text: String)

    data class CleanResult(val spokenParagraphs: List<SpokenParagraph>, val removed: List<Span>)

    data class Options(
        val dropRepeatedTitle: Boolean = true,
        val announceTitle: Boolean = true,
        val separatorsToPause: Boolean = true,
        val dropNotes: Boolean = true,
        val dropUrls: Boolean = true,
        val dropWatermarks: Boolean = true,
        /** Word spoken before the number in the announcement; the caller passes a localised value. */
        val chapterWord: String = "Chapter",
    )

    fun clean(
        paragraphs: List<String>,
        chapterTitle: String? = null,
        chapterNumber: Int? = null,
        novelTitle: String? = null,
        options: Options = Options(),
    ): CleanResult {
        val out = ArrayList<SpokenParagraph>()
        val removed = ArrayList<Span>()

        if (options.announceTitle) {
            announcement(chapterTitle, chapterNumber, options.chapterWord)?.let { out += SpokenParagraph(it, -1, Kind.ANNOUNCEMENT) }
        }

        var leading = options.dropRepeatedTitle
        var leadingSeen = 0
        for ((i, raw) in paragraphs.withIndex()) {
            if (raw.isBlank()) continue

            if (leading) {
                leadingSeen++
                if (leadingSeen <= MAX_LEADING_TITLE_PARAGRAPHS && isTitleRepeat(raw, chapterTitle, chapterNumber, novelTitle, firstParagraph = leadingSeen == 1)) {
                    removed += Span(i, 0, raw.length, Rule.TITLE_REPEAT, raw)
                    continue
                }
                leading = false
            }

            if (options.separatorsToPause && isSeparator(raw)) {
                removed += Span(i, 0, raw.length, Rule.SEPARATOR, raw)
                if (out.lastOrNull()?.kind != Kind.PAUSE) out += SpokenParagraph("", i, Kind.PAUSE)
                continue
            }

            if (options.dropNotes && NOTE_PARAGRAPH.matcher(raw).find()) {
                removed += Span(i, 0, raw.length, Rule.NOTE, raw)
                continue
            }

            if (options.dropWatermarks) {
                val rule = WATERMARK_RULES.firstOrNull { it.matches(raw) }
                if (rule != null) {
                    removed += Span(i, 0, raw.length, Rule.WATERMARK, raw)
                    continue
                }
            }

            val ranges = ArrayList<Pair<IntRange, Rule>>()
            if (options.dropNotes) findBracketNotes(raw, ranges)
            if (options.dropUrls) findUrls(raw, ranges)
            if (ranges.isEmpty()) {
                out += SpokenParagraph(raw, i)
                continue
            }
            val merged = widenFully(raw, merge(ranges))
            val text = deleteRanges(raw, merged.map { it.first })
            for ((r, rule) in merged) removed += Span(i, r.first, r.last + 1, rule, raw.substring(r.first, r.last + 1))
            if (text.any { it.isLetterOrDigit() }) {
                out += SpokenParagraph(text, i)
            } else {
                // Nothing speakable left: the paragraph is dropped entirely.
            }
        }
        return CleanResult(out, removed)
    }

    // ---------------------------------------------------------------- title

    private const val MAX_LEADING_TITLE_PARAGRAPHS = 3

    internal fun announcement(title: String?, number: Int?, chapterWord: String = "Chapter"): String? {
        val t = title?.trim().orEmpty()
        val n = number
        fun sentence(x: String) = if (x.last() in ".!?") x else "$x."
        return when {
            t.isEmpty() && n == null -> null
            t.isEmpty() -> "$chapterWord $n."
            // A number-only title ("12") is just the chapter number; don't read it twice.
            t.all { it.isDigit() } -> "$chapterWord ${n ?: t}."
            // "1. Good Morning": the title already carries its number; "Chapter 1. 1. Good Morning" would double it.
            t.first().isDigit() -> sentence(t)
            n == null || norm(t).startsWith(norm(chapterWord)) || norm(t).startsWith("chapter") -> sentence(t)
            else -> "$chapterWord $n. ${sentence(t)}"
        }
    }

    private val LEADING_NUMBER = Regex("""^0*\d+\s+""")
    private val CHAPTER_HEAD = Regex("""^(?:chapter|chap|ch|episode|ep)\s*0*(\d+)\b\s*(.*)$""")

    private fun norm(s: String): String {
        val sb = StringBuilder()
        var lastSpace = true
        for (c in s.lowercase()) {
            if (c.isLetterOrDigit()) { sb.append(c); lastSpace = false }
            else if (!lastSpace) { sb.append(' '); lastSpace = true }
        }
        return sb.toString().trim()
    }

    private val QUOTE_START = setOf('"', '“', '”', '‘', '’', '\'', '「', '『', '«', '„')

    /** Titles shorter than this many words must match exactly (not fuzzily): "Run" must not eat `"Run!"`. */
    private const val FUZZY_MIN_WORDS = 3

    internal fun isTitleRepeat(
        paragraph: String, title: String?, number: Int?, novelTitle: String?, firstParagraph: Boolean = false,
    ): Boolean {
        if (paragraph.length > 200) return false
        val raw = paragraph.trim()
        if (raw.isEmpty() || raw.first() in QUOTE_START) return false
        val p = norm(raw)
        if (p.isEmpty()) return false
        val t = title?.let(::norm).orEmpty()
        val nt = novelTitle?.let(::norm).orEmpty()
        fun same(candidateRaw: String?, candidateNorm: String): Boolean {
            if (candidateNorm.isEmpty() || p != candidateNorm) return false
            val words = candidateNorm.split(' ').size
            return words >= FUZZY_MIN_WORDS || raw.equals(candidateRaw?.trim(), ignoreCase = true)
        }
        if (same(title, t) || same(novelTitle, nt)) return true
        val m = CHAPTER_HEAD.find(p) ?: return false
        val n = m.groupValues[1].toIntOrNull() ?: return false
        // The first paragraph is the heading even when its number disagrees with the stored one.
        if (number != null && n != number && !firstParagraph) return false
        val rest = m.groupValues[2].trim()
        if (rest.isEmpty()) return true
        // The stored title may carry its own number ("1. Good Morning") that the heading line spells as "Chapter 001 ...".
        val tBare = t.replace(LEADING_NUMBER, "")
        if (tBare.isNotEmpty() && rest == tBare) return true
        return (t.isNotEmpty() && rest == t) || (nt.isNotEmpty() && rest == nt)
    }

    // ------------------------------------------------------------ separators

    private const val SEPARATOR_CHARS = "*-—–_=~#◇◆◈◊•·●○■□★☆♦❖✦✧+"
    private const val LINE_CHARS = "-—–_=~"
    private val HR_TAG = Regex("""^<\s*/?\s*hr\s*/?\s*>$""", RegexOption.IGNORE_CASE)

    internal fun isSeparator(paragraph: String): Boolean {
        val s = paragraph.trim()
        if (HR_TAG.matches(s)) return true
        val symbols = ArrayList<Char>()
        for (c in s) {
            if (c.isWhitespace()) continue
            if (c !in SEPARATOR_CHARS) return false
            symbols += c
        }
        // A lone dash or "..." is a character's silence, not a scene break.
        if (symbols.size < 3) return false
        // One repeated symbol, or a mix of line characters. Mixed marks ("■■■□□", a health bar) stay speech.
        return symbols.toSet().size == 1 || symbols.all { it in LINE_CHARS }
    }

    // ----------------------------------------------------------------- notes

    private const val APOS = "['’]"
    private fun longNote(who: String) = "$who(?:${APOS}s|s$APOS)?\\s*note"

    /** Unbracketed note paragraphs: needs a strong delimiter so prose like "Author's note is brief" survives. */
    private val NOTE_PARAGRAPH = java.util.regex.Pattern.compile(
        "^[*_\\s]*(?:" +
            "(?i:t\\s?/\\s?n|a\\s?/\\s?n)(?=[\\s:：\\-–—]|$)" +
            "|(?i:tl\\s*note|t/l\\s*note|tn\\s*note|${longNote("translator")}|${longNote("author")}|${longNote("editor")})\\s*[:：\\-–—]" +
            "|(?i:tn|editor)\\s*[:：]" +
            ")",
    )

    /** Marker right after an opening bracket; whitespace is a fine delimiter here because of the bracket. */
    private val BRACKET_MARKER = java.util.regex.Pattern.compile(
        "(?:" +
            "(?i:t\\s?/\\s?n|a\\s?/\\s?n|tl\\s*note|t/l\\s*note|tn\\s*note|${longNote("translator")}|${longNote("author")}|${longNote("editor")})(?=[\\s:：\\-–—\\]\\)】）]|$)" +
            "|(?i:tl|tn|editor)\\s*[:：]" +
            "|(?:ED|PR)\\s*[:：]" +
            ")",
    )

    private const val MAX_NOTE_LENGTH = 1500
    private val OPEN_TO_CLOSE = mapOf('[' to ']', '(' to ')', '【' to '】', '（' to '）')

    private fun findBracketNotes(s: String, into: MutableList<Pair<IntRange, Rule>>) {
        var i = 0
        while (i < s.length) {
            val close = OPEN_TO_CLOSE[s[i]]
            if (close == null) { i++; continue }
            var j = i + 1
            while (j < s.length && s[j] == ' ') j++
            val m = BRACKET_MARKER.matcher(s).region(j, s.length)
            if (m.lookingAt()) {
                var depth = 1
                var k = i + 1
                while (k < s.length && depth > 0) {
                    if (s[k] == s[i]) depth++ else if (s[k] == close) depth--
                    k++
                }
                if (depth == 0 && k - i <= MAX_NOTE_LENGTH) {
                    into += (i until k) to Rule.NOTE
                    i = k
                    continue
                }
            }
            i++
        }
    }

    // ------------------------------------------------------------- URLs etc.

    // URL bodies are ASCII only, so a link never swallows CJK/fullwidth text or an em-dash that follows it.
    private const val URL_CHARS = "A-Za-z0-9._~:/?#@!\\$&'*+,;=%-"
    private val URL = Regex("""(?i)\b(?:https?://|www\.)[$URL_CHARS]+""")
    private val TLDS = setOf("com", "net", "org", "info", "xyz", "site", "club")
    private const val MAX_DOMAIN_TOKEN = 253
    private const val TRAILING_PUNCT = ".,;:!?'*)]\"-，。；：！？"
    private val DOMAIN_CHARS = Regex("""[A-Za-z0-9.-]+""")
    private val PROMO_CUE = Regex("""(?i)\b(?:read|visit|find|support|join|follow|check|go to|translated|source|latest|more)\b""")

    private fun isUrlChar(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "._~:/?#@!$&'*+,;=%-"

    /**
     * Linear scan for bare domains (`site.com`, optional ASCII path). Tokens longer than 253 chars are never
     * domains. [lowercaseOnly] keeps story mentions such as "Amazon.com" or "I know.Net".
     */
    private fun findDomains(s: String, lowercaseOnly: Boolean): List<IntRange> {
        val found = ArrayList<IntRange>()
        for (m in DOMAIN_CHARS.findAll(s)) {
            if (m.value.length > MAX_DOMAIN_TOKEN) continue
            var start = m.range.first
            var end = m.range.last + 1
            while (start < end && s[start] in ".-") start++
            while (end > start && s[end - 1] in ".-") end--
            val tok = s.substring(start, end)
            if (tok.isEmpty() || (lowercaseOnly && tok.any { it.isUpperCase() })) continue
            val labels = tok.split('.')
            if (labels.size < 2 || labels.any { it.isEmpty() || it.startsWith("-") || it.endsWith("-") }) continue
            if (labels.last().lowercase() !in TLDS || (lowercaseOnly && labels.last() != labels.last().lowercase())) continue
            var stop = end
            if (stop < s.length && s[stop] == '/') {
                while (stop < s.length && isUrlChar(s[stop])) stop++
                while (stop > end && s[stop - 1] in TRAILING_PUNCT) stop--
            }
            found += start until stop
        }
        return found
    }

    private fun findUrls(s: String, into: MutableList<Pair<IntRange, Rule>>) {
        for (m in URL.findAll(s)) {
            var end = m.range.last + 1
            while (end > m.range.first && s[end - 1] in TRAILING_PUNCT) end--
            if (end > m.range.first) into += (m.range.first until end) to Rule.URL
        }
        // Bare domains only when lowercase and the paragraph reads like a promo ("visit site.com").
        if (PROMO_CUE.containsMatchIn(s)) for (r in findDomains(s, lowercaseOnly = true)) into += r to Rule.URL
    }

    private fun hasDomainLike(s: String) = URL.containsMatchIn(s) || findDomains(s, lowercaseOnly = false).isNotEmpty()

    // ------------------------------------------------------------ watermarks

    /** One table so the list can grow. [requireDomain] guards rules whose wording could occur in prose. */
    internal class WatermarkRule(val name: String, pattern: String, val requireDomain: Boolean, val maxLength: Int = 400) {
        private val regex = Regex(pattern, setOf(RegexOption.IGNORE_CASE))
        fun matches(p: String): Boolean {
            val s = p.trim()
            if (s.length > maxLength) return false
            if (s.firstOrNull() in QUOTES) return false
            if (!regex.containsMatchIn(s)) return false
            return !requireDomain || hasDomainLike(s)
        }
    }

    private val QUOTES = setOf('"', '“', '”', '‘', '「', '『', '«')
    private const val PROMO_SITES = "patreon|discord|ko-?fi|buymeacoffee|buy me a coffee|paypal"

    internal val WATERMARK_RULES: List<WatermarkRule> = listOf(
        WatermarkRule("read-latest", """^\W*(?:please\s+)?read\s+(?:the\s+)?(?:latest|newest|more|full|updated|all)?\s*(?:chapters?|novels?|stories|translations?)\b.*\b(?:at|on)\b""", true),
        WatermarkRule("find-novels", """^\W*find\s+(?:this|more)\b.*\b(?:novels?|stories)\b.*\b(?:on|at)\b""", true),
        WatermarkRule("visit-for-best", """^\W*(?:please\s+)?visit\b.*\bfor\s+the\s+(?:best|latest|fastest|newest)\b""", true),
        WatermarkRule("report-errors", """if you find any errors.*(?:broken links|non-standard content).*let us know""", false),
        // Promos need an explicit "on/at <site>" phrase or a real URL/domain; "Join the Discord call" is prose.
        WatermarkRule("promo-start", """^\W*(?:support|join|follow|visit|donate to|subscribe|check out)\b.*\b(?:on|at)\s+(?:my\s+|our\s+|the\s+)?(?:$PROMO_SITES)\b""", false, 200),
        WatermarkRule("promo-label", """^\W*(?:$PROMO_SITES)\s*[:\-–—]""", true, 200),
        WatermarkRule("promo-url", """\b(?:$PROMO_SITES)\b""", true, 200),
    )

    // --------------------------------------------------------------- helpers

    private fun merge(ranges: List<Pair<IntRange, Rule>>): List<Pair<IntRange, Rule>> {
        val sorted = ranges.sortedBy { it.first.first }
        val out = ArrayList<Pair<IntRange, Rule>>()
        for (r in sorted) {
            val last = out.lastOrNull()
            if (last != null && r.first.first <= last.first.last + 1) {
                if (r.first.last > last.first.last) out[out.lastIndex] = (last.first.first..r.first.last) to last.second
            } else out += r
        }
        return out
    }

    private const val CLOSING_PUNCT = ".,;:!?，。；：！？"

    /**
     * Widens each range so deleting it leaves no double space, no space before punctuation and no dangling
     * edge space. The widened ranges are what [Span] reports, so spoken text + spans always rebuild the original.
     */
    private fun widen(s: String, merged: List<Pair<IntRange, Rule>>): List<Pair<IntRange, Rule>> {
        val widened = merged.map { (r, rule) ->
            var a = r.first
            var b = r.last + 1
            val beforeSpace = a == 0 || s[a - 1].isWhitespace()
            if (beforeSpace) {
                while (b < s.length && s[b].isWhitespace()) b++
            }
            if (b >= s.length || s[b] in CLOSING_PUNCT) {
                while (a > 0 && s[a - 1].isWhitespace()) a--
            }
            (a until b) to rule
        }
        return merge(widened)
    }

    private fun widenFully(s: String, merged: List<Pair<IntRange, Rule>>) = widen(s, widen(s, merged))

    private fun deleteRanges(s: String, ranges: List<IntRange>): String {
        val sb = StringBuilder()
        var pos = 0
        for (r in ranges) {
            sb.append(s, pos, r.first)
            pos = r.last + 1
        }
        sb.append(s, pos, s.length)
        return sb.toString()
    }
}
