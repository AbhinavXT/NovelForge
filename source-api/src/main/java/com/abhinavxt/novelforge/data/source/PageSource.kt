package com.abhinavxt.novelforge.data.source

/** One manga page: where to fetch it and the headers (Referer, etc.) it needs. */
data class PageRequest(val url: String, val headers: Map<String, String> = emptyMap())

/** A source whose chapters are images. */
interface PageSource : Source {
    /** The chapter's pages in reading order; null if the chapter is not an image chapter or failed to load. */
    suspend fun getChapterPages(chapterUrl: String): List<PageRequest>?
}
