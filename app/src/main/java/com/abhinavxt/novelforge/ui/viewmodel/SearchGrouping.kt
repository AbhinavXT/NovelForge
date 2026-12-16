package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.discovery.titleKey
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.normalizeTitle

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
 * [aliases] maps a normalized alternative title to the normalized title it stands for (see [aliasMap]); two
 * titles that map to the same canonical title count as equal, so a result found under an alternative title joins
 * the group of the main title. The group keeps the title it was first seen with.
 *
 * [typeOf] gives a source's content type ("NOVEL" or "MANGA"), so a novel and a comic with the
 * same title stay apart.
 */
fun buildTitleGroups(
    sources: List<SourceResults>,
    typeOf: (sourceId: String) -> String = { "NOVEL" },
): List<TitleGroup> = buildTitleGroups(sources, emptyMap(), typeOf)

/** [buildTitleGroups] with an [aliases] map (see [aliasMap]). */
fun buildTitleGroups(
    sources: List<SourceResults>,
    aliases: Map<String, String>,
    typeOf: (sourceId: String) -> String = { "NOVEL" },
    memo: MutableMap<String, String> = HashMap(),
): List<TitleGroup> {
    // Normalizing a title runs several regexes, so it is done once per distinct string, and groups are found by
    // key instead of by comparing every group (this runs on every result that arrives, with hundreds of books).
    val norm = memo
    if (norm.size > 50_000) norm.clear()
    fun n(s: String): String = norm.getOrPut(s) { normalizeTitle(s) }
    fun keyOf(type: String, title: String): String = "$type|" + n(n(title).let { aliases[it] ?: title })

    val groups = ArrayList<TitleGroup>()
    val types = ArrayList<String>()
    val keys = ArrayList<String>()
    val byKey = HashMap<String, MutableList<Int>>()
    // True while a group's title came from a result found only under an alias title.
    val viaAlias = ArrayList<Boolean>()
    for (src in sources) {
        val type = typeOf(src.sourceId)
        for (novel in src.novels.distinctBy { it.id }) {
            val entry = GroupEntry(src.sourceId, src.sourceName, novel)
            val key = keyOf(type, novel.title)
            val author = n(novel.author)
            val at = byKey[key]?.firstOrNull { i ->
                val g = groups[i]
                val ga = n(g.author)
                g.entries.none { it.sourceId == src.sourceId } && (ga.isEmpty() || author.isEmpty() || ga == author)
            }
            if (at == null) {
                groups += TitleGroup(titleKey(type, novel.title), novel.title, novel.author, novel.coverUrl, listOf(entry))
                types += type
                keys += key
                byKey.getOrPut(key) { ArrayList() } += groups.size - 1
                viaAlias += (n(novel.title) in aliases)
            } else {
                val g = groups[at]
                val primary = viaAlias[at] && n(novel.title) !in aliases
                if (primary) viaAlias[at] = false
                groups[at] = g.copy(
                    key = if (primary) titleKey(type, novel.title) else g.key,
                    title = if (primary) novel.title else g.title,
                    author = g.author.ifBlank { novel.author },
                    cover = g.cover ?: novel.coverUrl,
                    entries = g.entries + entry,
                )
                if (primary) {
                    val newKey = keyOf(types[at], novel.title)
                    if (newKey != keys[at]) {
                        byKey[keys[at]]?.remove(at)
                        val list = byKey.getOrPut(newKey) { ArrayList() }
                        list.add(list.indexOfFirst { it > at }.let { if (it < 0) list.size else it }, at)
                        keys[at] = newKey
                    }
                }
            }
        }
    }
    return groups
}

/** Alias map for [buildTitleGroups]: every title in [alternatives] stands for [query] (all keys normalized). */
fun aliasMap(query: String, alternatives: List<String>): Map<String, String> {
    val main = normalizeTitle(query)
    if (main.isEmpty()) return emptyMap()
    return alternatives.map(::normalizeTitle).filter { it.isNotEmpty() && it != main }.associateWith { main }
}
