package com.abhinavxt.novelforge.data.tts.export

/**
 * Cleans a chapter for narration (audiobook export). Pure function, paragraph based, no Android types.
 *
 * The stored chapter text is never modified: this only decides what is *spoken*. Every deletion is
 * reported in [CleanResult.removed] with offsets into the ORIGINAL paragraph, and every spoken paragraph
 * keeps its [SpokenParagraph.sourceIndex], so a caller can map spoken text back to the original
 * (for resume / highlight) by re-inserting the removed spans.
 *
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
            announcement(chapterTitle, chapterNumber)?.let { out += SpokenParagraph(it, -1, Kind.ANNOUNCEMENT) }
        }

        var leading = options.dropRepeatedTitle
        var leadingSeen = 0
        for ((i, raw) in paragraphs.withIndex()) {
            if (raw.isBlank()) continue

            if (leading) {
                leadingSeen++
                if (leadingSeen <= MAX_LEADING_TITLE_PARAGRAPHS && isTitleRepeat(raw, chapterTitle, chapterNumber, novelTitle)) {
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
            val merged = merge(ranges)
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

    internal fun announcement(title: String?, number: Int?): String? {
        val t = title?.trim().orEmpty()
        val n = number
        return when {
            t.isEmpty() && n == null -> null
            t.isEmpty() -> "Chapter $n."
            n == null || norm(t).startsWith("chapter") -> if (t.last() in ".!?") t else "$t."
            else -> "Chapter $n. ${if (t.last() in ".!?") t else "$t."}"
        }
    }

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

    internal fun isTitleRepeat(paragraph: String, title: String?, number: Int?, novelTitle: String?): Boolean {
        if (paragraph.length > 200) return false
        val p = norm(paragraph)
        if (p.isEmpty()) return false
        val t = title?.let(::norm).orEmpty()
        val nt = novelTitle?.let(::norm).orEmpty()
        if (t.isNotEmpty() && p == t) return true
        if (nt.isNotEmpty() && p == nt) return true
        val m = CHAPTER_HEAD.find(p) ?: return false
        val n = m.groupValues[1].toIntOrNull() ?: return false
        if (number != null && n != number) return false
        val rest = m.groupValues[2].trim()
        if (rest.isEmpty()) return true
        if (t.isNotEmpty() && rest == t) return true
        if (nt.isNotEmpty() && rest == nt) return true
        return false
    }

    // ------------------------------------------------------------ separators

    private const val SEPARATOR_CHARS = "*-—–_=~#◇◆◈◊•·●○■□★☆♦❖✦✧+"
    private val HR_TAG = Regex("""^<\s*/?\s*hr\s*/?\s*>$""", RegexOption.IGNORE_CASE)

    internal fun isSeparator(paragraph: String): Boolean {
        val s = paragraph.trim()
        if (HR_TAG.matches(s)) return true
        var symbols = 0
        for (c in s) {
            if (c.isWhitespace()) continue
            if (c !in SEPARATOR_CHARS) return false
            symbols++
        }
        // A lone dash or "..." is a character's silence, not a scene break.
        return symbols >= 3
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
            "|(?:ED|PR)\\s*[:：]" +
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

    private val URL = Regex("""(?i)\b(?:https?://|www\.)[^\s<>"'“”）)\]]+""")
    private const val TLDS = "com|net|org|info|xyz|site|club"
    private val DOMAIN = Regex("""(?i)\b[a-z0-9][a-z0-9-]*(?:\.[a-z0-9-]+)*\.(?:$TLDS)\b(?:/[^\s<>"'“”）)\]]*)?""")
    private val TRAILING_PUNCT = charArrayOf('.', ',', ';', ':', '!', '?')

    private fun findUrls(s: String, into: MutableList<Pair<IntRange, Rule>>) {
        for (re in listOf(URL, DOMAIN)) {
            for (m in re.findAll(s)) {
                var end = m.range.last + 1
                while (end > m.range.first && s[end - 1] in TRAILING_PUNCT) end--
                if (end > m.range.first) into += (m.range.first until end) to Rule.URL
            }
        }
    }

    private fun hasDomainLike(s: String) = URL.containsMatchIn(s) || DOMAIN.containsMatchIn(s)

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
        WatermarkRule("promo-start", """^\W*(?:support|join|follow|visit|donate|subscribe|check out|like|love)\b.*\b(?:$PROMO_SITES)\b""", false, 200),
        WatermarkRule("promo-label", """^\W*(?:$PROMO_SITES)\s*[:\-–—]""", false, 200),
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

    /** Deletes [ranges] and tidies the joints (no double spaces, no space before punctuation, trimmed ends). */
    private fun deleteRanges(s: String, ranges: List<IntRange>): String {
        val sb = StringBuilder()
        var pos = 0
        for (r in ranges) {
            sb.append(s, pos, r.first)
            val next = r.last + 1
            val before = sb.lastOrNull()
            val after = s.getOrNull(next)
            if (before != null && before.isWhitespace() && after != null && (after.isWhitespace() || after in ".,;:!?")) {
                sb.setLength(sb.length - 1)
            } else if (after != null && after.isWhitespace() && (before == null || before.isWhitespace())) {
                pos = next + 1
                continue
            }
            pos = next
        }
        sb.append(s, pos, s.length)
        return sb.toString().trim()
    }
}
