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
    val coverPage: Int? = null
) {
    /** Reader mode this metadata asks for, or null for the app default. */
    val readerMode: String? get() = if (rightToLeft) "PAGED_RTL" else null

    companion object {
        /** Returns null for unreadable XML. DOCTYPE declarations are refused (XXE, entity bombs). */
        fun parse(bytes: ByteArray): ComicInfo? = try {
            val text = String(bytes, Charsets.UTF_8)
            if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)) {
                null
            } else {
                val factory = DocumentBuilderFactory.newInstance()
                runCatching { factory.isExpandEntityReferences = false }
                val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
                val root = doc.documentElement
                if (root == null || root.tagName != "ComicInfo") null else fromElement(root)
            }
        } catch (e: Exception) {
            null
        }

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
                coverPage = cover
            )
        }
    }
}
