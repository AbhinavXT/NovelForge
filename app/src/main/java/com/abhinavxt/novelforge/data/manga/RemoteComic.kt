package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.database.ContentType

/**
 * A MANGA book that came from a source plugin. Local comic imports always have a `local_` id
 * (the same test the detail screen uses for [isLocalNovel]); anything else with MANGA is remote.
 */
fun isRemoteComic(novelId: String, contentType: String?): Boolean =
    contentType == ContentType.MANGA && !novelId.startsWith("local_")

/** Only a local comic can be rebuilt from its file; a remote one re-downloads its chapters instead. */
fun needsComicReimport(isArchived: Boolean, contentType: String?, isLocalNovel: Boolean): Boolean =
    isArchived && contentType == ContentType.MANGA && isLocalNovel

/** The stored type wins; a book with no row yet (opened from Browse) takes its source's type. */
fun resolveContentType(rowType: String?, sourceIsManga: Boolean): String =
    rowType ?: if (sourceIsManga) ContentType.MANGA else ContentType.NOVEL

/** Row type, else the source's: may compile the plugin script, so it runs off the main thread. */
suspend fun contentTypeFor(novelId: String, rowType: String?): String =
    if (rowType != null) rowType else resolveContentType(
        null,
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            (com.abhinavxt.novelforge.data.source.SourceManager.getSourceFromNovelId(novelId)
                as? com.abhinavxt.novelforge.data.source.plugin.JsPluginSource)?.isManga == true
        }
    )
