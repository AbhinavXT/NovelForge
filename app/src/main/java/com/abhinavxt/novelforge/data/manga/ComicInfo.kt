package com.abhinavxt.novelforge.data.manga

import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** The parts of a ComicInfo.xml (ComicRack/Anansi schema) the app uses. */
data class ComicInfo(
    val title: String? = null,
    val series: String? = null,
    val writer: String? = null,
    val summary: String? = null,
    val language: String? = null,
    /** True for Manga="YesAndRightToLeft". */
    val rightToLeft: Boolean = false,
    /** Index (in page order) of the page marked Type="FrontCover", if any. */
    val coverPage: Int? = null,
    /** ComicInfo Genre and Tags, comma separated in the file; the app stores them as the book's tags. */
    val tags: List<String> = emptyList()
) {
    /** Reader mode this metadata asks for, or null for the app default. */
    val readerMode: String? get() = if (rightToLeft) "PAGED_RTL" else null

    companion object {
        /** Returns null for unreadable XML. DOCTYPE declarations are refused (XXE, entity bombs). */
        fun parse(bytes: ByteArray): ComicInfo? = try {
            val text = decodeXml(bytes)
            if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)) {
                null
            } else {
                val factory = DocumentBuilderFactory.newInstance()
                fun feature(name: String, value: Boolean) {
                    try { factory.setFeature(name, value) } catch (e: Exception) { /* unsupported on this parser */ }
                }
                feature("http://apache.org/xml/features/disallow-doctype-decl", true)
                feature("http://xml.org/sax/features/external-general-entities", false)
                feature("http://xml.org/sax/features/external-parameter-entities", false)
                runCatching { factory.isXIncludeAware = false }
                runCatching { factory.isExpandEntityReferences = false }
                val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
                val root = doc.documentElement
                if (root == null || root.tagName != "ComicInfo") null else fromElement(root)
            }
        } catch (e: Exception) {
            null
        }

        /** Decodes XML bytes honouring a BOM (UTF-8/16) and BOM-less UTF-16, so text checks see real characters. */
        internal fun decodeXml(bytes: ByteArray): String {
            fun b(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
            return when {
                b(0) == 0xEF && b(1) == 0xBB && b(2) == 0xBF -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
                b(0) == 0xFE && b(1) == 0xFF -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
                b(0) == 0xFF && b(1) == 0xFE -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
                b(0) == 0 && b(1) == 0x3C -> String(bytes, Charsets.UTF_16BE)
                b(0) == 0x3C && b(1) == 0 -> String(bytes, Charsets.UTF_16LE)
                else -> String(bytes, Charsets.UTF_8)
            }
        }

        /**
         * Maps a ComicInfo page index (position in the archive's image order) to the page
         * path, or null when [index] is null or out of range (caller falls back to page one).
         */
        fun resolveCoverPath(index: Int?, orderedPaths: List<String>): String? =
            index?.let { orderedPaths.getOrNull(it) }

        private fun fromElement(root: Element): ComicInfo {
            fun text(tag: String): String? {
                for (i in 0 until root.childNodes.length) {
                    val n = root.childNodes.item(i)
                    if (n is Element && n.tagName == tag) {
                        return n.textContent?.trim()?.takeIf { it.isNotEmpty() }
                    }
                }
                return null
            }

            var cover: Int? = null
            for (i in 0 until root.childNodes.length) {
                val n = root.childNodes.item(i)
                if (n is Element && n.tagName == "Pages") {
                    for (j in 0 until n.childNodes.length) {
                        val page = n.childNodes.item(j)
                        if (page is Element && page.tagName == "Page" &&
                            page.getAttribute("Type").equals("FrontCover", ignoreCase = true)
                        ) {
                            cover = page.getAttribute("Image").toIntOrNull()
                            break
                        }
                    }
                }
            }
            return ComicInfo(
                title = text("Title"),
                series = text("Series"),
                writer = text("Writer"),
                summary = text("Summary"),
                language = text("LanguageISO"),
                rightToLeft = text("Manga").equals("YesAndRightToLeft", ignoreCase = true),
                coverPage = cover,
                tags = listOfNotNull(text("Genre"), text("Tags")).flatMap { it.split(',', ';') }.map { it.trim() }.filter { it.isNotEmpty() }
            )
        }
    }
}

/** Escapes text for XML element content and attribute values; drops characters XML 1.0 forbids. */
internal fun xmlEscape(text: String): String {
    val sb = StringBuilder(text.length + 8)
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        i += Character.charCount(cp)
        val legal = cp == 0x9 || cp == 0xA || cp == 0xD || cp in 0x20..0xD7FF ||
            cp in 0xE000..0xFFFD || cp in 0x10000..0x10FFFF
        if (!legal) continue
        when (cp) {
            '&'.code -> sb.append("&amp;")
            '<'.code -> sb.append("&lt;")
            '>'.code -> sb.append("&gt;")
            '"'.code -> sb.append("&quot;")
            '\''.code -> sb.append("&apos;")
            else -> sb.appendCodePoint(cp)
        }
    }
    return sb.toString()
}

/**
 * Writes a ComicInfo.xml document. [number] is the chapter number; [pages] are (width, height)
 * pairs in page order, the first marked as the front cover. Blank optional fields are omitted.
 */
fun comicInfoXml(
    series: String,
    title: String,
    number: String?,
    writer: String? = null,
    summary: String? = null,
    pageCount: Int,
    rtl: Boolean,
    web: String? = null,
    pages: List<Pair<Int, Int>> = emptyList()
): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
    append("<ComicInfo>\n")
    fun tag(name: String, value: String?) {
        if (!value.isNullOrBlank()) {
            append("  <").append(name).append('>').append(xmlEscape(value)).append("</").append(name).append(">\n")
        }
    }
    tag("Title", title)
    tag("Series", series)
    tag("Number", number)
    tag("Summary", summary)
    tag("Writer", writer)
    tag("Web", web)
    append("  <PageCount>").append(pageCount).append("</PageCount>\n")
    append("  <Manga>").append(if (rtl) "YesAndRightToLeft" else "Yes").append("</Manga>\n")
    if (pages.isNotEmpty()) {
        append("  <Pages>\n")
        pages.forEachIndexed { i, (w, h) ->
            append("    <Page Image=\"").append(i).append('"')
            if (i == 0) append(" Type=\"FrontCover\"")
            append(" ImageWidth=\"").append(w).append("\" ImageHeight=\"").append(h).append("\" />\n")
        }
        append("  </Pages>\n")
    }
    append("</ComicInfo>\n")
}
