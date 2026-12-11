package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.epub.EpubToc
import org.jsoup.Jsoup
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Decides whether an EPUB is really a comic (fixed-layout, or nothing but one picture per
 * page) and, if so, lists its pages. Only the container, the OPF, the navigation document
 * and the spine XHTML files are read, each size-capped; image bytes are never touched, so
 * the check is cheap enough to run on every EPUB import.
 *
 * A pre-paginated book is a comic when at least [FIXED_IMAGE_SHARE] of its spine documents are
 * image-only (at most [MAX_PAGE_TEXT] characters of text and exactly one image), so a fixed-layout
 * picture book with real paragraphs stays a text book. A flowable book is a comic when at least
 * [IMAGE_ONLY_SHARE] are image-only and the whole book holds under [MAX_BOOK_TEXT] characters.
 * An illustrated light novel (real paragraphs between pictures) stays a text book.
 */
object MangaEpubProbe {

    const val MAX_PAGE_TEXT = 40
    const val MAX_BOOK_TEXT = 2000
    const val IMAGE_ONLY_SHARE = 0.8
    const val FIXED_IMAGE_SHARE = 0.5
    private const val MAX_DOC_BYTES = 2 * 1024 * 1024
    private const val MAX_XML_BYTES = 4 * 1024 * 1024
    private const val MAX_ENTRIES = 20_000
    private const val MAX_SPINE = 20_000

    class Result(
        val title: String?,
        val author: String?,
        val description: String?,
        val language: String?,
        val rightToLeft: Boolean,
        /** A zip entry name that is also one of the pages, or null. */
        val coverPath: String?,
        /** Chapters in reading order; paths are zip entry names. Never empty. */
        val chapters: List<ComicChapterPlan>,
        /** dc:subject entries. */
        val subjects: List<String> = emptyList()
    ) {
        val readerMode: String? get() = if (rightToLeft) "PAGED_RTL" else null
    }

    private class Item(val id: String, val href: String, val mediaType: String, val properties: String)

    /** Null when the file is not a comic EPUB, or is not readable as an EPUB at all. */
    fun probe(zip: ZipFile): Result? = try {
        probeUnsafe(zip)
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    } catch (e: StackOverflowError) {
        null
    }

    /** The comic decision, kept pure so it can be tested on its own. */
    internal fun isComic(prePaginated: Boolean, imageOnlyDocs: Int, readable: Int, totalText: Long): Boolean {
        if (readable == 0) return false
        val share = imageOnlyDocs.toDouble() / readable
        return if (prePaginated) share >= FIXED_IMAGE_SHARE
        else share >= IMAGE_ONLY_SHARE && totalText < MAX_BOOK_TEXT
    }

    private fun probeUnsafe(zip: ZipFile): Result? {
        if (zip.size() > MAX_ENTRIES) return null
        val names = HashSet<String>()
        zip.entries().asSequence().filter { !it.isDirectory }.forEach { names.add(it.name) }

        val container = readEntry(zip, "META-INF/container.xml", MAX_XML_BYTES)?.let(::parseXml) ?: return null
        val rootPath = descendants(container, "rootfile").firstOrNull()?.getAttribute("full-path")
            ?.takeIf { it.isNotBlank() }?.let { percentDecode(it) } ?: return null
        val opfKey = resolve(names, "", rootPath) ?: return null
        val opf = readEntry(zip, opfKey, MAX_XML_BYTES)?.let(::parseXml) ?: return null
        val opfDir = opfKey.substringBeforeLast('/', "")

        val manifest = descendants(opf, "item").mapNotNull {
            val id = it.getAttribute("id")
            val href = it.getAttribute("href")
            if (id.isEmpty() || href.isEmpty()) null
            else Item(id, href, it.getAttribute("media-type"), it.getAttribute("properties"))
        }
        val byId = manifest.associateBy { it.id }
        val spineEl = descendants(opf, "spine").firstOrNull() ?: return null
        val spineItems = descendants(spineEl, "itemref").mapNotNull { byId[it.getAttribute("idref")] }
        if (spineItems.isEmpty() || spineItems.size > MAX_SPINE) return null
        val rtl = spineEl.getAttribute("page-progression-direction").equals("rtl", ignoreCase = true)

        val metas = descendants(opf, "meta")
        val prePaginated = metas.any { m ->
            val v = (if (m.getAttribute("property") == "rendition:layout") m.textContent else
                if (m.getAttribute("name") == "rendition:layout") m.getAttribute("content") else "").trim()
            v.equals("pre-paginated", ignoreCase = true)
        } || metas.any {
            it.getAttribute("name") == "fixed-layout" && it.getAttribute("content").equals("true", ignoreCase = true)
        }

        // Spine documents: text length and the images they show, in order.
        class Doc(val key: String, val images: List<String>)
        val docs = ArrayList<Doc>()
        var totalText = 0L
        var imageOnlyDocs = 0
        var readable = 0
        // Readable docs are those whose entry exists; counted up front so the bail-out can use the total.
        val spineKeys = spineItems.mapNotNull { resolve(names, opfDir, it.href) }
        for (key in spineKeys) {
            if (!prePaginated) {
                // Early bail-out: too many text documents, or too much text, can no longer be a comic.
                val textDocs = readable - imageOnlyDocs
                if (totalText >= MAX_BOOK_TEXT || textDocs * 5 > spineKeys.size) return null
            }
            val bytes = readEntry(zip, key, MAX_DOC_BYTES)
            readable++
            if (bytes == null) { totalText += MAX_DOC_BYTES; docs.add(Doc(key, emptyList())); continue }
            val html = try {
                Jsoup.parse(ComicInfo.decodeXml(bytes))
            } catch (e: OutOfMemoryError) {
                return null
            } catch (e: StackOverflowError) {
                return null
            }
            val root = html.body()
            val textLen = root.text().trim().length
            totalText += textLen
            val dir = key.substringBeforeLast('/', "")
            val refs = root.getAllElements().mapNotNull { el ->
                when (el.normalName().substringAfterLast(':')) {
                    "img" -> el.attr("src")
                    "image" -> el.attr("xlink:href").ifEmpty { el.attr("href") }
                    else -> null
                }
            }
            val images = refs.mapNotNull { href -> resolve(names, dir, href) }
            if (textLen <= MAX_PAGE_TEXT && refs.size == 1) imageOnlyDocs++
            docs.add(Doc(key, images))
        }
        if (readable == 0) return null

        if (!isComic(prePaginated, imageOnlyDocs, readable, totalText)) return null

        // Pages in spine order; a picture shown twice is one page.
        val pagePaths = ArrayList<String>()
        val firstPageOfDoc = HashMap<String, Int>()
        val seen = HashSet<String>()
        for (doc in docs) {
            firstPageOfDoc.putIfAbsent(doc.key, pagePaths.size)
            for (img in doc.images) {
                if (ComicLayout.isPage(img) && ComicLayout.safePath(img) == img && seen.add(img)) pagePaths.add(img)
            }
        }
        if (pagePaths.isEmpty()) return null

        // Chapters from the book's own contents, else one chapter.
        val title = firstText(opf, "title")
        val starts = chapterStarts(zip, names, opfDir, manifest, spineEl, firstPageOfDoc, pagePaths.size)
        val chapters = ArrayList<ComicChapterPlan>()
        if (starts.isEmpty()) {
            chapters.add(ComicChapterPlan(title ?: "Chapter 1", pagePaths))
        } else {
            val bounds = if (starts.first().first > 0) listOf(0 to "Start") + starts else starts
            bounds.forEachIndexed { i, (from, name) ->
                val to = bounds.getOrNull(i + 1)?.first ?: pagePaths.size
                if (to > from) chapters.add(ComicChapterPlan(name, pagePaths.subList(from, to).toList()))
            }
            if (chapters.isEmpty()) chapters.add(ComicChapterPlan(title ?: "Chapter 1", pagePaths))
        }

        val coverId = manifest.firstOrNull { it.properties.split(' ').contains("cover-image") }?.id
            ?: metas.firstOrNull { it.getAttribute("name") == "cover" }?.getAttribute("content")?.takeIf { it.isNotEmpty() }
        val cover = coverId?.let { byId[it] }?.let { resolve(names, opfDir, it.href) }?.takeIf { it in seen }

        return Result(
            title = title,
            author = firstText(opf, "creator"),
            description = firstText(opf, "description"),
            language = firstText(opf, "language"),
            rightToLeft = rtl,
            coverPath = cover,
            chapters = chapters,
            subjects = descendants(opf, "subject").map { it.textContent.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }
        )
    }

    /** (first page index, title) per top-level contents entry, ascending, one per page index. */
    private fun chapterStarts(
        zip: ZipFile,
        names: Set<String>,
        opfDir: String,
        manifest: List<Item>,
        spineEl: Element,
        firstPageOfDoc: Map<String, Int>,
        pageCount: Int
    ): List<Pair<Int, String>> {
        fun read(item: Item?, parse: (String, (String) -> String?) -> List<EpubToc.RawEntry>): List<EpubToc.RawEntry> {
            val key = item?.let { resolve(names, opfDir, it.href) } ?: return emptyList()
            val bytes = readEntry(zip, key, MAX_XML_BYTES) ?: return emptyList()
            val dir = key.substringBeforeLast('/', "")
            return parse(ComicInfo.decodeXml(bytes)) { href -> resolve(names, dir, href) }
        }
        val nav = manifest.firstOrNull { it.properties.split(' ').contains("nav") }
        var raw = runCatching { read(nav, EpubToc::parseNav) }.getOrDefault(emptyList())
        if (raw.isEmpty()) {
            val tocId = spineEl.getAttribute("toc")
            val ncx = manifest.firstOrNull { it.id == tocId }
                ?: manifest.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
            raw = runCatching { read(ncx, EpubToc::parseNcx) }.getOrDefault(emptyList())
        }
        val topDepth = raw.minOfOrNull { it.depth } ?: return emptyList()
        val out = ArrayList<Pair<Int, String>>()
        val used = HashSet<Int>()
        raw.filter { it.depth == topDepth }.forEach { e ->
            val page = firstPageOfDoc[e.path] ?: return@forEach
            if (page < pageCount && used.add(page)) out.add(page to e.title)
        }
        return out.sortedBy { it.first }
    }

    // ---- helpers ----

    private fun readEntry(zip: ZipFile, name: String, max: Int): ByteArray? {
        val entry = zip.getEntry(name) ?: return null
        if (entry.size > max) return null
        zip.getInputStream(entry).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > max) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    /** Parses XML with DOCTYPE and external entities refused (same hardening as [ComicInfo]). */
    private fun parseXml(bytes: ByteArray): Element? = try {
        val text = ComicInfo.decodeXml(bytes)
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
            factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement
        }
    } catch (e: Exception) {
        null
    }

    private fun local(el: Element): String = el.tagName.substringAfterLast(':')

    private fun descendants(root: Element, name: String): List<Element> {
        val out = ArrayList<Element>()
        fun walk(e: Element) {
            val kids = e.childNodes
            for (i in 0 until kids.length) {
                val n = kids.item(i)
                if (n is Element) {
                    if (local(n) == name) out.add(n)
                    walk(n)
                }
            }
        }
        if (local(root) == name) out.add(root)
        walk(root)
        return out
    }

    private fun firstText(root: Element, name: String): String? =
        descendants(root, name).firstOrNull()
            ?.textContent?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }

    private fun normalize(path: String): String {
        val parts = ArrayDeque<String>()
        for (s in path.split('/')) when (s) {
            "", "." -> Unit
            ".." -> parts.removeLastOrNull()
            else -> parts.addLast(s)
        }
        return parts.joinToString("/")
    }

    /** An href relative to [baseDir] -> an existing zip entry name, or null. */
    private fun resolve(names: Set<String>, baseDir: String, href: String): String? {
        val clean = href.substringBefore('#').substringBefore('?').trim()
        if (clean.isEmpty() || clean.contains("://") || clean.startsWith("data:")) return null
        for (raw in linkedSetOf(clean, percentDecode(clean))) {
            val joined = if (raw.startsWith("/") || baseDir.isEmpty()) raw.removePrefix("/") else "$baseDir/$raw"
            val n = normalize(joined)
            if (n in names) return n
        }
        return null
    }

    private fun percentDecode(value: String): String {
        if ('%' !in value) return value
        return try {
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < value.length) {
                val c = value[i]
                val hex = if (c == '%' && i + 3 <= value.length) value.substring(i + 1, i + 3).toIntOrNull(16) else null
                if (hex != null) { out.write(hex); i += 3 } else { out.write(c.toString().toByteArray(Charsets.UTF_8)); i++ }
            }
            out.toString("UTF-8")
        } catch (e: Exception) {
            value
        }
    }
}
