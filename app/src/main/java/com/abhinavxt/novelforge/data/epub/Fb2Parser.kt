package com.abhinavxt.novelforge.data.epub

import android.util.Base64
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Thrown for input that is not a readable FictionBook 2 document. */
class Fb2ParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Converts FictionBook 2 (.fb2, .fb2.zip) into the [EpubBook] shape the
 * importer already persists, so FB2 needs no storage of its own.
 *
 * Chapter text is plain paragraphs joined by a blank line, exactly like
 * [TextDocumentParser]; no markup survives. Uses the platform pull parser
 * with DOCTYPE processing off, so no entity is ever expanded or fetched.
 * The encoding comes from the XML declaration (windows-1251 is common), which
 * is why the parser is handed the raw stream rather than a Reader.
 */
object Fb2Parser {

    /** Largest .fb2 (or .fb2 entry inside a zip) read, in bytes. */
    const val MAX_BYTES = 50L * 1024 * 1024

    /** Most entries and inflated bytes a .fb2.zip may cost before its .fb2 is found. */
    private const val MAX_ZIP_ENTRIES = 1000
    private const val MAX_ZIP_SKIPPED_BYTES = 200L * 1024 * 1024

    private const val MAX_BINARY_CHARS = 20_000_000
    private const val MAX_SECTION_DEPTH = 64

    private val PARAGRAPH_TAGS = setOf("p", "subtitle", "v", "text-author", "th", "td")
    private val NAME_PARTS = setOf("first-name", "middle-name", "last-name", "nickname")
    private val WHITESPACE = Regex("\\s+")

    private class Node {
        var title: String? = null

        /** Paragraph strings and child [Node]s, in document order. */
        val items = mutableListOf<Any>()
    }

    /** Parses a plain .fb2 stream. [fileName] is only the fallback title. */
    fun parse(input: InputStream, fileName: String): EpubBook {
        try {
            return doParse(CappedInputStream(input, MAX_BYTES), fileName)
        } catch (e: Fb2ParseException) {
            throw e
        } catch (e: XmlPullParserException) {
            throw Fb2ParseException("This FB2 file is malformed.", e)
        } catch (e: IOException) {
            throw Fb2ParseException("This FB2 file could not be read.", e)
        } catch (e: RuntimeException) {
            throw Fb2ParseException("This FB2 file is malformed.", e)
        }
    }

    /** Parses a .fb2.zip: the first .fb2 entry is read. */
    fun parseZip(input: InputStream, fileName: String): EpubBook {
        try {
            ZipInputStream(input).use { zip ->
                var entries = 0
                var skipped = 0L
                val buf = ByteArray(8192)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (++entries > MAX_ZIP_ENTRIES) {
                        throw Fb2ParseException("This archive has too many files.")
                    }
                    if (entry.isDirectory || !entry.name.endsWith(".fb2", ignoreCase = true)) {
                        // Never buffered; drained in chunks so the total can be capped.
                        while (true) {
                            val n = zip.read(buf)
                            if (n < 0) break
                            skipped += n
                            if (skipped > MAX_ZIP_SKIPPED_BYTES) {
                                throw Fb2ParseException("This archive is too large.")
                            }
                        }
                        continue
                    }
                    return parse(zip, fileName)
                }
            }
        } catch (e: Fb2ParseException) {
            throw e
        } catch (e: IOException) {
            throw Fb2ParseException("This archive could not be read.", e)
        } catch (e: RuntimeException) {
            throw Fb2ParseException("This archive could not be read.", e)
        }
        throw Fb2ParseException("No .fb2 file found in this archive.")
    }

    private fun doParse(input: InputStream, fileName: String): EpubBook {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        // Off by default in the platform parser; stated so it stays that way.
        runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
        parser.setInput(input, null)

        var title = ""
        val authorParts = mutableMapOf<String, String>()
        var language: String? = null
        val annotation = mutableListOf<String>()
        var coverId: String? = null
        var cover: ByteArray? = null

        val bodies = mutableListOf<Node>()
        var notes: Node? = null

        val path = ArrayList<String>()
        val sections = ArrayList<Node>()
        var currentBody: Node? = null
        var bodyIsNotes = false
        var sawRoot = false

        // What the text currently being buffered is for, and at which depth it started.
        val text = StringBuilder()
        var collectKind: String? = null
        var collectDepth = 0
        var titleDepth = 0          // path size of an open section/body <title>, 0 when none
        val titleParts = mutableListOf<String>()
        var binaryId: String? = null
        var binaryWanted = false
        val binary = StringBuilder()
        var firstAuthorDone = false
        var inAuthor = false

        fun clean(s: CharSequence) = s.toString().replace(WHITESPACE, " ").trim()
        fun inTitleInfo() = path.size >= 3 && path[1] == "description" && path[2] == "title-info"
        fun target(): Node = sections.lastOrNull() ?: currentBody!!

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.substringAfter(':')
                    if (!sawRoot) {
                        if (name != "FictionBook") throw Fb2ParseException("Not an FB2 file.")
                        sawRoot = true
                    }
                    path.add(name)
                    val parent = path.getOrNull(path.size - 2)
                    when {
                        name == "binary" && path.size == 2 -> {
                            // Only the cover is buffered; other images are streamed past.
                            binaryId = attr(parser, "id")
                            binaryWanted = binaryId != null && binaryId == coverId
                            binary.setLength(0)
                        }
                        name == "body" && path.size == 2 -> {
                            currentBody = Node()
                            bodyIsNotes = attr(parser, "name").equals("notes", ignoreCase = true)
                        }
                        currentBody != null -> when {
                            name == "section" -> {
                                if (sections.size >= MAX_SECTION_DEPTH) {
                                    throw Fb2ParseException("This FB2 file is nested too deeply.")
                                }
                                sections.add(Node())
                            }
                            // Poem and table titles are ordinary paragraphs, not chapter titles.
                            name == "title" && (parent == "section" || parent == "body") -> {
                                titleDepth = path.size
                                titleParts.clear()
                            }
                            name in PARAGRAPH_TAGS && collectKind == null -> {
                                collectKind = "body"; collectDepth = path.size; text.setLength(0)
                            }
                        }
                        inTitleInfo() && collectKind == null -> when {
                            name == "book-title" || name == "lang" -> {
                                collectKind = name; collectDepth = path.size; text.setLength(0)
                            }
                            name == "author" && !firstAuthorDone -> inAuthor = true
                            inAuthor && name in NAME_PARTS -> {
                                collectKind = name; collectDepth = path.size; text.setLength(0)
                            }
                            name == "p" && path.contains("annotation") -> {
                                collectKind = "annotation"; collectDepth = path.size; text.setLength(0)
                            }
                            name == "image" && path.getOrNull(3) == "coverpage" && coverId == null -> {
                                coverId = attrLocal(parser, "href")?.removePrefix("#")
                            }
                        }
                    }
                }

                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                    if (binaryId != null) {
                        if (binaryWanted && binary.length < MAX_BINARY_CHARS) binary.append(parser.text)
                    } else if (collectKind != null) {
                        text.append(parser.text)
                    }
                }

                XmlPullParser.END_TAG -> {
                    val name = parser.name.substringAfter(':')
                    if (collectKind != null && path.size == collectDepth) {
                        val value = clean(text)
                        when (collectKind) {
                            "book-title" -> if (title.isEmpty()) title = value
                            "lang" -> language = value.ifEmpty { null }
                            "annotation" -> if (value.isNotEmpty()) annotation.add(value)
                            "body" -> if (value.isNotEmpty()) {
                                if (titleDepth > 0) titleParts.add(value) else target().items.add(value)
                            }
                            else -> authorParts[collectKind!!] = value
                        }
                        collectKind = null
                    }
                    when {
                        name == "binary" && path.size == 2 -> {
                            val id = binaryId
                            if (id != null && id == coverId && cover == null) {
                                cover = runCatching { Base64.decode(binary.toString(), Base64.DEFAULT) }
                                    .getOrNull()?.takeIf { it.isNotEmpty() }
                            }
                            binaryId = null
                            binaryWanted = false
                            binary.setLength(0)
                        }
                        name == "author" && inAuthor -> { inAuthor = false; firstAuthorDone = true }
                        name == "title" && titleDepth == path.size -> {
                            val t = titleParts.joinToString(" ")
                            if (t.isNotEmpty()) target().title = t
                            titleDepth = 0
                        }
                        name == "section" && currentBody != null && sections.isNotEmpty() -> {
                            val done = sections.removeAt(sections.lastIndex)
                            target().items.add(done)
                        }
                        name == "body" && path.size == 2 -> {
                            currentBody?.let { if (bodyIsNotes) notes = it else bodies.add(it) }
                            currentBody = null
                            sections.clear()
                        }
                    }
                    path.removeAt(path.lastIndex)
                }
            }
            event = parser.next()
        }
        if (!sawRoot) throw Fb2ParseException("Not an FB2 file.")

        val chapters = buildChapters(bodies, notes, title)
        if (chapters.isEmpty()) throw Fb2ParseException("No readable text found in this FB2 file.")

        val author = listOf("first-name", "middle-name", "last-name")
            .mapNotNull { authorParts[it]?.takeIf { s -> s.isNotEmpty() } }
            .joinToString(" ")
            .ifEmpty { authorParts["nickname"].orEmpty() }
            .ifEmpty { "Unknown Author" }

        return EpubBook(
            title = title.ifEmpty { titleFromFileName(fileName) },
            author = author,
            description = annotation.joinToString("\n\n"),
            coverImage = cover,
            chapters = chapters,
            language = language
        )
    }

    private fun buildChapters(bodies: List<Node>, notes: Node?, bookTitle: String): List<EpubChapter> {
        val chapters = mutableListOf<EpubChapter>()
        fun add(title: String?, paragraphs: List<String>) {
            if (paragraphs.isEmpty()) return
            chapters.add(
                EpubChapter(
                    title = title?.takeIf { it.isNotBlank() } ?: "Chapter ${chapters.size + 1}",
                    content = paragraphs.joinToString("\n\n"),
                    order = chapters.size + 1
                )
            )
        }

        // Top level of every main body: loose paragraphs (epigraphs, intro) and sections.
        var units: List<Any> = bodies.flatMap { it.items }
        val topSections = units.filterIsInstance<Node>()
        // A single wrapper section: its children are the chapters.
        if (topSections.size == 1 && units.none { it is String } && topSections[0].items.any { it is Node }) {
            units = topSections[0].items.toList()
        }

        val loose = mutableListOf<String>()
        fun flushLoose() {
            add(if (chapters.isEmpty()) bookTitle else null, loose.toList())
            loose.clear()
        }
        for (unit in units) {
            when (unit) {
                is String -> loose.add(unit)
                is Node -> { flushLoose(); add(unit.title, flatten(unit, false)) }
            }
        }
        flushLoose()

        if (notes != null) {
            val paragraphs = mutableListOf<String>()
            for (item in notes.items) {
                when (item) {
                    is String -> paragraphs.add(item)
                    is Node -> {
                        val body = flatten(item, false).joinToString(" ")
                        val line = listOfNotNull(item.title, body.takeIf { it.isNotEmpty() }).joinToString(" ")
                        if (line.isNotEmpty()) paragraphs.add(line)
                    }
                }
            }
            add("Notes", paragraphs)
        }
        return chapters
    }

    /** All paragraphs of [node] in order; nested section titles become paragraphs. */
    private fun flatten(node: Node, includeTitle: Boolean): List<String> {
        val out = mutableListOf<String>()
        val t = node.title
        if (includeTitle && !t.isNullOrEmpty()) out.add(t)
        for (item in node.items) {
            when (item) {
                is String -> out.add(item)
                is Node -> out.addAll(flatten(item, true))
            }
        }
        return out
    }

    private fun attr(parser: XmlPullParser, name: String): String? =
        (0 until parser.attributeCount).firstOrNull { parser.getAttributeName(it) == name }
            ?.let { parser.getAttributeValue(it) }

    private fun attrLocal(parser: XmlPullParser, name: String): String? =
        (0 until parser.attributeCount).firstOrNull { parser.getAttributeName(it).substringAfter(':') == name }
            ?.let { parser.getAttributeValue(it) }

    private fun titleFromFileName(fileName: String): String =
        fileName.removeSuffix(".zip").substringBeforeLast('.')
            .replace('_', ' ').replace('-', ' ')
            .trim()
            .ifBlank { "Imported Document" }

    private class CappedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var count = 0L
        override fun read(): Int {
            val b = super.read()
            if (b >= 0 && ++count > limit) throw IOException("File too large")
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                count += n
                if (count > limit) throw IOException("File too large")
            }
            return n
        }

        /** Ends the parse without closing a zip stream that has more entries. */
        override fun close() = Unit
    }
}
