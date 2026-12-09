package com.abhinavxt.novelforge.data.epub.mobi

import java.nio.charset.Charset

/**
 * Turns the raw MOBI6 text (HTML-ish markup, byte offsets as link targets) into a [VirtualBook].
 *
 * The text is handled as an ISO-8859-1 string so that a char index equals a byte offset, which is what
 * `filepos` values and NCX positions are. Anchors and split markers are inserted in one pass, then the
 * result is cut into parts and each part is decoded with the book's own encoding.
 */
object Mobi6Converter {
    private const val SPLIT = "<!--NFSPLIT-->"
    private const val FALLBACK_PART_BYTES = 40_000
    const val MAX_IMAGE_BYTES = 80L * 1024 * 1024

    private val FILEPOS = Regex("filepos\\s*=\\s*[\"']?0*(\\d+)[\"']?", RegexOption.IGNORE_CASE)
    private val RECINDEX = Regex("(?<![A-Za-z])recindex\\s*=\\s*[\"']?0*(\\d+)[\"']?", RegexOption.IGNORE_CASE)
    private val HI_LO_RECINDEX = Regex("(?<![A-Za-z])(hi|lo)recindex\\s*=\\s*[\"']?\\d+[\"']?", RegexOption.IGNORE_CASE)
    private val IMG_TAG = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val WRAPPER_TAGS = Regex("</?(html|body)\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val PAGEBREAK = Regex("<mbp:pagebreak", RegexOption.IGNORE_CASE)
    private val HEADING = Regex("<h[12][\\s>/]", RegexOption.IGNORE_CASE)
    private val ANCHOR_ID = Regex("id=\"fp(\\d+)\"")
    private val ANCHOR_HREF = Regex("href=\"#fp(\\d+)\"")

    private class Insert(val at: Int, val order: Int, val text: String)

    /**
     * @param record returns the file record with the given index, or null when it does not exist
     *   (a missing or unreadable image is dropped, never fatal)
     */
    fun convert(
        raw: ByteArray,
        charset: Charset,
        ncx: List<MobiNcxEntry>,
        firstImage: Int?,
        coverOffset: Int?,
        record: (Int) -> ByteArray?,
    ): VirtualBook {
        val s = String(raw, Charsets.ISO_8859_1)
        val len = s.length

        // Split points (original offsets), first rule that applies.
        val ncxEntries = ncx.filter { it.filePos != null && it.filePos in 0 until len.toLong() }
        val splits: List<Int> = run {
            val top = ncxEntries.minOfOrNull { it.depth }
            val byNcx = ncxEntries.filter { it.depth == top }.map { it.filePos!!.toInt() }.distinct().sorted()
            if (byNcx.size >= 2) return@run byNcx
            val breaks = PAGEBREAK.findAll(s).map { it.range.first }.toList()
            if (breaks.isNotEmpty()) return@run breaks
            val headings = HEADING.findAll(s).map { it.range.first }.toList()
            if (headings.size >= 2) return@run headings
            val sized = ArrayList<Int>()
            var last = 0
            while (true) {
                val p = s.indexOf("</p>", last + FALLBACK_PART_BYTES, ignoreCase = true)
                if (p < 0) break
                last = p + 4
                sized.add(last)
            }
            sized
        }

        // Anchor targets: NCX positions and every filepos link.
        val targets = sortedSetOf<Int>()
        ncxEntries.forEach { targets.add(it.filePos!!.toInt()) }
        for (a in FILEPOS.findAll(s)) a.groupValues[1].toIntOrNull()?.takeIf { it < len }?.let { targets.add(it) }

        val inserts = ArrayList<Insert>(splits.size + targets.size)
        val tags = TagIndex(s)
        for (p in splits) inserts.add(Insert(tags.outsideTag(p), 0, SPLIT))
        for (p in targets) {
            val at = tags.outsideTag(p)
            // Inside the element that starts here, so a note's anchor lands in the note's own block.
            inserts.add(Insert(openingTagEnd(s, at, tags), 1, "<a id=\"fp$p\"></a>"))
        }
        inserts.sortWith(compareBy({ it.at }, { it.order }))
        val sb = StringBuilder(len + inserts.size * 24)
        var pos = 0
        for (ins in inserts) {
            sb.append(s, pos, ins.at).append(ins.text)
            pos = ins.at
        }
        sb.append(s, pos, len)

        // Head and the whole-document wrappers go; positions have been used up by now.
        var text = stripHead(sb.toString())
        text = WRAPPER_TAGS.replace(text, "")
        text = FILEPOS.replace(text) { "href=\"#fp${it.groupValues[1]}\"" }

        // Images.
        val images = LinkedHashMap<String, ByteArray>()
        val nameFor = HashMap<Int, String?>()
        var imageBytes = 0L
        fun image(n: Int): String? = nameFor.getOrPut(n) {
            val idx = (firstImage ?: return@getOrPut null) + n - 1
            val bytes = try { record(idx) } catch (e: MobiParseException) { null } ?: return@getOrPut null
            val ext = imageExtension(bytes) ?: return@getOrPut null
            if (imageBytes + bytes.size > MAX_IMAGE_BYTES) return@getOrPut null
            imageBytes += bytes.size
            "images/%05d.%s".format(java.util.Locale.ROOT, n, ext).also { images[it] = bytes }
        }
        text = IMG_TAG.replace(text) { tag ->
            val m = RECINDEX.find(tag.value) ?: return@replace tag.value
            val name = m.groupValues[1].toIntOrNull()?.let { image(it) } ?: return@replace ""
            val cleaned = tag.value.replace(RECINDEX, "").replace(HI_LO_RECINDEX, "")
            "<img src=\"$name\"" + cleaned.substring(4)
        }
        val cover = coverOffset?.let { image(it + 1) }

        // Cut into parts.
        val pieces = text.split(SPLIT).filter { it.isNotEmpty() }.ifEmpty { listOf(text) }
        val partOf = HashMap<Int, Int>()
        pieces.forEachIndexed { i, piece ->
            for (m in ANCHOR_ID.findAll(piece)) m.groupValues[1].toIntOrNull()?.let { partOf.putIfAbsent(it, i) }
        }
        val parts = pieces.map { piece ->
            val linked = ANCHOR_HREF.replace(piece) { m ->
                val target = m.groupValues[1].toIntOrNull()?.let { partOf[it] }
                if (target == null) m.value else "href=\"${VirtualEpub.partName(target)}#fp${m.groupValues[1]}\""
            }
            val decoded = String(linked.toByteArray(Charsets.ISO_8859_1), charset)
            "<html><head></head><body>$decoded</body></html>".toByteArray(Charsets.UTF_8)
        }

        // Contents list. An entry at the start of a part points at the file itself, so the chapter
        // gets the entry's title; any other entry points at its anchor.
        val splitSet = splits.toSet()
        val toc = ncxEntries.mapNotNull { e ->
            val p = e.filePos!!.toInt()
            val part = partOf[p] ?: return@mapNotNull null
            val href = if (p in splitSet) VirtualEpub.partName(part) else "${VirtualEpub.partName(part)}#fp$p"
            VirtualTocItem(e.label, e.depth, href)
        }
        return VirtualBook(parts, images, toc = toc, cover = cover)
    }

    /** Removes every `<head ...>...</head>` block. Linear: no regex backtracking on unterminated tags. */
    internal fun stripHead(s: String): String {
        var from = 0
        var sb: StringBuilder? = null
        var copied = 0
        while (true) {
            val start = s.indexOf("<head", from, ignoreCase = true)
            if (start < 0) break
            val after = start + 5
            if (after < s.length && (s[after].isLetterOrDigit() || s[after] == '_')) { from = after; continue }
            var end = -1
            var search = after
            while (true) {
                val close = s.indexOf("</head", search, ignoreCase = true)
                if (close < 0) break
                var k = close + 6
                while (k < s.length && s[k].isWhitespace()) k++
                if (k < s.length && s[k] == '>') { end = k + 1; break }
                search = close + 6
            }
            if (end < 0) break // no closing tag anywhere after this point
            if (sb == null) sb = StringBuilder(s.length)
            sb.append(s, copied, start)
            copied = end
            from = end
        }
        if (sb == null) return s
        sb.append(s, copied, s.length)
        return sb.toString()
    }

    /** If an opening tag starts at [at], the offset just after it; else [at]. */
    private fun openingTagEnd(s: String, at: Int, tags: TagIndex): Int {
        if (at + 1 >= s.length || s[at] != '<' || s[at + 1] in "/!?") return at
        val end = tags.gtFrom(at)
        return if (end < 0) at else end + 1
    }

    fun imageExtension(b: ByteArray): String? = when {
        b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() -> "jpg"
        b.size >= 4 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte() -> "png"
        b.size >= 4 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte() && b[3] == '8'.code.toByte() -> "gif"
        b.size >= 2 && b[0] == 'B'.code.toByte() && b[1] == 'M'.code.toByte() -> "bmp"
        else -> null
    }
}
