package com.abhinavxt.novelforge.data.export

import com.abhinavxt.novelforge.data.database.HighlightEntity

/** Formats one book's highlights as an Obsidian-friendly Markdown note. Pure, so it is unit-tested on the JVM. */
object HighlightMarkdown {

    fun format(
        title: String,
        author: String,
        source: String,
        exportedDate: String,
        highlights: List<HighlightEntity>,
    ): String = buildString {
        appendLine("---")
        appendLine("title: ${yaml(title)}")
        appendLine("author: ${yaml(author)}")
        appendLine("source: ${yaml(source)}")
        appendLine("exported: ${yaml(exportedDate)}")
        appendLine("---")
        appendLine()
        appendLine("# ${oneLine(title)}")
        val sorted = highlights.sortedWith(compareBy({ it.chapterNumber }, { it.paragraphIndex }, { it.startOffset }))
        var lastChapter: Int? = null
        for (h in sorted) {
            if (h.chapterNumber != lastChapter) {
                lastChapter = h.chapterNumber
                appendLine()
                appendLine("## ${oneLine(h.chapterTitle).ifBlank { "Chapter ${h.chapterNumber}" }}")
            }
            appendLine()
            h.selectedText.trim().lines().forEach { line ->
                appendLine(if (line.isBlank()) ">" else "> ${escapeLead(line)}")
            }
            if (!h.note.isNullOrBlank()) {
                appendLine()
                appendLine(h.note.trim().lines().joinToString("\n") { escapeLead(it) })
            }
            if (h.color.isNotBlank()) {
                appendLine()
                appendLine("#highlight/${h.color.lowercase()}")
            }
        }
    }

    /** A safe file name (with extension) for a book's note. */
    fun fileName(title: String): String =
        title.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), " ").replace(Regex("\\s+"), " ").trim()
            .trimStart('.', ' ').take(100).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
            .trim().ifBlank { "Highlights" } + ".md"

    private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()

    /** A leading `>` or `#` would turn note or quote text into a nested quote or heading. */
    private fun escapeLead(line: String): String {
        val t = line.trimStart()
        val num = Regex("""^(\d+)([.)])""").find(t)
        return when {
            num != null -> t.replaceFirst(num.value, num.groupValues[1] + "\\" + num.groupValues[2])
            t.startsWith("[[") || t.startsWith("#") || t.startsWith(">") || t.startsWith("-") ||
                t.startsWith("*") || t.startsWith("+") || (t.isNotEmpty() && t.all { it == '=' }) -> "\\" + t
            else -> line
        }
    }

    private fun yaml(s: String): String =
        "\"" + oneLine(s).replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
