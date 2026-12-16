package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.discovery.sameBook
import com.abhinavxt.novelforge.data.discovery.titleKey
import com.abhinavxt.novelforge.data.model.NovelPreview

/** One source's copy of a book in a [TitleGroup]. */
data class GroupEntry(
    val sourceId: String,
    val sourceName: String,
    val preview: NovelPreview,
)

/** The same book found in one or more sources. [author] is the first non-blank author seen. */
data class TitleGroup(
    val key: String,
    val title: String,
    val author: String,
    val cover: String?,
    val entries: List<GroupEntry>,
) {
    val sourceCount: Int get() = entries.map { it.sourceId }.distinct().size
}

/**
 * Merges per-source results into one card per book.
 *
 * [sources] must already be in display order (pinned first, then arrival order). A book joins an
 * existing group only when [sameBook] holds (same type and normalized title, authors not in
 * conflict) and that group has no entry from the same source yet: two results from one source
 * are two books. Groups never move: a group's place is where its first copy was seen, later
 * sources only append entries to it or add new groups at the end.
 *
 * [typeOf] gives a source's content type ("NOVEL" or "MANGA"), so a novel and a comic with the
 * same title stay apart.
 */
fun buildTitleGroups(
    sources: List<SourceResults>,
    typeOf: (sourceId: String) -> String = { "NOVEL" },
): List<TitleGroup> {
    val groups = ArrayList<TitleGroup>()
    val types = ArrayList<String>()
    for (src in sources) {
        val type = typeOf(src.sourceId)
        for (novel in src.novels.distinctBy { it.id }) {
            val entry = GroupEntry(src.sourceId, src.sourceName, novel)
            val rep = NovelPreview(novel.id, novel.title, novel.author, null, "", "")
            val at = groups.indices.firstOrNull { i ->
                val g = groups[i]
                g.entries.none { it.sourceId == src.sourceId } &&
                    sameBook(NovelPreview(g.entries[0].preview.id, g.title, g.author, null, "", ""), rep, types[i], type)
            }
            if (at == null) {
                groups += TitleGroup(titleKey(type, novel.title), novel.title, novel.author, novel.coverUrl, listOf(entry))
                types += type
            } else {
                val g = groups[at]
                groups[at] = g.copy(
                    author = g.author.ifBlank { novel.author },
                    cover = g.cover ?: novel.coverUrl,
                    entries = g.entries + entry,
                )
            }
        }
    }
    return groups
}
