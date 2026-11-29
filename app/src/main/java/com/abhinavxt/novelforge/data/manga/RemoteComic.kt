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
