package com.abhinavxt.novelforge.data.discovery

import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.normalizeTitle

/** Same key shape as `rec_dismissals`: content type, then the normalized title. */
fun titleKey(contentType: String, title: String): String = "$contentType|${normalizeTitle(title)}"

/** Same title key and compatible authors (either blank, or equal once normalized). */
fun sameBook(a: NovelPreview, b: NovelPreview, contentType: String = "", otherContentType: String = contentType): Boolean {
    if (titleKey(contentType, a.title) != titleKey(otherContentType, b.title)) return false
    val x = normalizeTitle(a.author)
    val y = normalizeTitle(b.author)
    return x.isEmpty() || y.isEmpty() || x == y
}

enum class BookStatus { COMPLETED, ONGOING, HIATUS, CANCELLED }

/** Maps a source's free-text status to [BookStatus]; null when unknown. */
fun bookStatusOf(raw: String?): BookStatus? {
    val s = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        "complet" in s || "ended" in s || "finished" in s -> BookStatus.COMPLETED
        "ongoing" in s || "publishing" in s || "releasing" in s -> BookStatus.ONGOING
        "hiatus" in s -> BookStatus.HIATUS
        "cancel" in s || "abandon" in s || "dropped" in s -> BookStatus.CANCELLED
        else -> null
    }
}
