package com.abhinavxt.novelforge.data.epub.mobi

import com.abhinavxt.novelforge.data.epub.EpubBook

/**
 * Calibre appends an HTML "Table of Contents" page to the books it converts. It arrives as a
 * chapter whose only content is the titles of the other chapters. Dropped here, since the app has
 * its own contents list.
 *
 * Deliberately narrow: only the LAST chapter is considered (so no chapter numbers shift), it must
 * have no title of its own in the book's contents, and every one of its non-blank lines must be
 * the title of some other contents entry, covering at least two entries. Anything else is kept.
 */
object MobiTocPage {

    fun dropGeneratedTocPage(book: EpubBook): EpubBook {
        val last = book.chapters.lastOrNull() ?: return book
        if (book.chapters.size < 2 || last.tocTitle != null || book.toc.size < 2) return book
        if (book.toc.any { it.chapter == last.order }) return book
        val titles = book.toc.map { it.title.trim() }.toSet()
        val lines = last.content.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size < 2 || !lines.all { it in titles }) return book
        return book.copy(chapters = book.chapters.dropLast(1))
    }
}
