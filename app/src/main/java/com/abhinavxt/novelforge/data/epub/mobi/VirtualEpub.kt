package com.abhinavxt.novelforge.data.epub.mobi

/** One line of the book's contents list. [href] is a part file name, optionally with a #fragment. */
data class VirtualTocItem(val label: String, val depth: Int, val href: String)

/** What a MOBI/KF8 converter produces; [VirtualEpub] turns it into EPUB zip entries. */
class VirtualBook(
    /** HTML documents in reading order, UTF-8. Part i is named [VirtualEpub.partName]. */
    val parts: List<ByteArray>,
    /** Images by entry name ("images/00012.jpg"). */
    val images: Map<String, ByteArray>,
    /** Stylesheets by entry name ("styles/flow1.css"). */
    val styles: Map<String, ByteArray> = emptyMap(),
    val toc: List<VirtualTocItem> = emptyList(),
    /** Entry name in [images] of the cover, or null. */
    val cover: String? = null,
)

class VirtualMeta(
    val title: String,
    val authors: List<String>,
    val description: String?,
    val language: String?,
)

/** Writes container.xml, content.opf and toc.ncx around a [VirtualBook]. Everything from the file is XML-escaped. */
object VirtualEpub {
    fun partName(index: Int) = "part%04d.html".format(java.util.Locale.ROOT, index + 1)

    fun mediaType(name: String): String = when (name.substringAfterLast('.').lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "css" -> "text/css"
        else -> "application/octet-stream"
    }

    fun escape(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (c in s) {
            when {
                c == '&' -> sb.append("&amp;")
                c == '<' -> sb.append("&lt;")
                c == '>' -> sb.append("&gt;")
                c == '"' -> sb.append("&quot;")
                c == '\'' -> sb.append("&apos;")
                c.code < 0x20 && c != '\n' && c != '\t' && c != '\r' -> {} // illegal in XML 1.0
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    fun build(meta: VirtualMeta, book: VirtualBook): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        entries["META-INF/container.xml"] = (
            "<?xml version=\"1.0\"?><container version=\"1.0\" " +
                "xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles>" +
                "<rootfile full-path=\"content.opf\" media-type=\"application/oebps-package+xml\"/>" +
                "</rootfiles></container>"
            ).toByteArray()

        val manifest = StringBuilder()
        val spine = StringBuilder()
        book.parts.forEachIndexed { i, bytes ->
            val name = partName(i)
            entries[name] = bytes
            manifest.append("<item id=\"p$i\" href=\"$name\" media-type=\"application/xhtml+xml\"/>")
            spine.append("<itemref idref=\"p$i\"/>")
        }
        var coverId: String? = null
        book.images.entries.forEachIndexed { i, (name, bytes) ->
            entries[name] = bytes
            if (name == book.cover) coverId = "img$i"
            manifest.append("<item id=\"img$i\" href=\"${escape(name)}\" media-type=\"${mediaType(name)}\"/>")
        }
        book.styles.entries.forEachIndexed { i, (name, bytes) ->
            entries[name] = bytes
            manifest.append("<item id=\"css$i\" href=\"${escape(name)}\" media-type=\"text/css\"/>")
        }
        manifest.append("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>")
        entries["toc.ncx"] = ncx(meta.title, book.toc).toByteArray()

        val md = StringBuilder()
        md.append("<dc:title>${escape(meta.title)}</dc:title>")
        // EpubParser keeps one creator, so the authors go in as a single credit.
        if (meta.authors.isNotEmpty()) md.append("<dc:creator>${escape(meta.authors.joinToString(", "))}</dc:creator>")
        meta.description?.let { md.append("<dc:description>${escape(it)}</dc:description>") }
        meta.language?.let { md.append("<dc:language>${escape(it)}</dc:language>") }
        coverId?.let { md.append("<meta name=\"cover\" content=\"$it\"/>") }

        entries["content.opf"] = (
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"2.0\" unique-identifier=\"id\">" +
                "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:opf=\"http://www.idpf.org/2007/opf\">" +
                "$md<dc:identifier id=\"id\">novelforge-mobi</dc:identifier></metadata>" +
                "<manifest>$manifest</manifest><spine toc=\"ncx\">$spine</spine></package>"
            ).toByteArray()
        return entries
    }

    private fun ncx(title: String, toc: List<VirtualTocItem>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">")
        sb.append("<head/><docTitle><text>${escape(title)}</text></docTitle><navMap>")
        // Nest by depth: an item deeper than the previous one opens a child list.
        val levels = ArrayList<Int>() // depths of the open navPoints
        var order = 1
        for (item in toc) {
            val depth = item.depth.coerceIn(0, if (levels.isEmpty()) 0 else levels.last() + 1)
            while (levels.isNotEmpty() && levels.last() >= depth) {
                levels.removeAt(levels.size - 1)
                sb.append("</navPoint>")
            }
            sb.append("<navPoint id=\"n$order\" playOrder=\"$order\"><navLabel><text>${escape(item.label)}</text></navLabel>")
            sb.append("<content src=\"${escape(item.href)}\"/>")
            levels.add(depth)
            order++
        }
        repeat(levels.size) { sb.append("</navPoint>") }
        sb.append("</navMap></ncx>")
        return sb.toString()
    }
}
