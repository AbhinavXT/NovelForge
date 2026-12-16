package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.discovery.sameBook
import com.abhinavxt.novelforge.data.discovery.titleKey
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** One book in a shared list. Only what identifies it: no progress, ratings or notes. */
data class ReadingListItem(
    val title: String,
    val author: String = "",
    /** "NOVEL" or "MANGA". */
    val type: String = "NOVEL",
    val sourceId: String? = null,
    val sourceName: String? = null,
    val url: String? = null,
)

data class ReadingList(val name: String, val items: List<ReadingListItem>)

/** How an imported item is looked up. */
sealed interface ResolutionPlan {
    /** The item's source is installed and it carries a url: build the id from the url. */
    data class ByUrl(val sourceId: String, val url: String) : ResolutionPlan

    /** Otherwise search sources of the item's type by title. */
    object BySearch : ResolutionPlan
}

/**
 * Shareable reading lists. File format (JSON, `.json`):
 *
 *     {"format":"novelforge-list","version":1,"name":"...","items":[
 *       {"title":"...","author":"...","type":"NOVEL|MANGA","sourceId":"...","sourceName":"...","url":"..."}]}
 *
 * `sourceId`, `sourceName` and `url` are optional. Local books and books from the user's own
 * Komga or Kavita server never carry them (their addresses are private).
 */
object ReadingLists {
    const val FORMAT = "novelforge-list"
    const val VERSION = 1
    const val MAX_ITEMS = 200
    const val MAX_TEXT_CHARS = 1_000_000
    const val MAX_FIELD_CHARS = 300
    const val MAX_LINE_CHARS = 500
    private const val MAX_LINES = 1_000

    /**
     * An export item. With [shareSource] false (local and server books) the source and url are left out.
     */
    fun itemOf(
        title: String,
        author: String,
        type: String,
        sourceId: String?,
        sourceName: String?,
        url: String?,
        shareSource: Boolean,
    ): ReadingListItem {
        val withSource = shareSource && !url.isNullOrBlank() && !sourceId.isNullOrBlank()
        return ReadingListItem(
            title = title.trim(),
            author = author.trim(),
            type = normalizeType(type),
            sourceId = if (withSource) sourceId else null,
            sourceName = if (withSource) sourceName else null,
            url = if (withSource) url else null,
        )
    }

    fun toJson(list: ReadingList): String {
        val root = JsonObject()
        root.addProperty("format", FORMAT)
        root.addProperty("version", VERSION)
        root.addProperty("name", list.name)
        val items = JsonArray()
        list.items.forEach { item ->
            val o = JsonObject()
            o.addProperty("title", item.title)
            o.addProperty("author", item.author)
            o.addProperty("type", item.type)
            item.sourceId?.let { o.addProperty("sourceId", it) }
            item.sourceName?.let { o.addProperty("sourceName", it) }
            item.url?.let { o.addProperty("url", it) }
            items.add(o)
        }
        root.add("items", items)
        return com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(root)
    }

    /** Plain text for chat apps: a heading, then "Title - Author (Novel) url" per line. */
    fun toText(list: ReadingList): String = buildString {
        appendLine(list.name)
        list.items.forEach { i ->
            append("- ").append(i.title)
            if (i.author.isNotBlank()) append(" - ").append(i.author)
            append(if (i.type == "MANGA") " (Comic)" else " (Novel)")
            if (!i.url.isNullOrBlank()) append(' ').append(i.url)
            appendLine()
        }
    }.trimEnd()

    /**
     * Reads a list from JSON or, failing that, from the plain text [toText] writes. Tolerant:
     * unknown fields are ignored, a bare array of items is accepted, items without a title are
     * dropped, missing types default to NOVEL, and at most [MAX_ITEMS] are kept. Returns null
     * when nothing usable is found.
     */
    fun parse(text: String, fallbackName: String = "Reading list"): ReadingList? {
        val trimmed = text.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty() || trimmed.length > MAX_TEXT_CHARS) return null
        val fromJson = if (trimmed.startsWith("{") || trimmed.startsWith("[")) parseJson(trimmed, fallbackName) else null
        return fromJson ?: parseText(trimmed, fallbackName)
    }

    private fun parseJson(text: String, fallbackName: String): ReadingList? {
        val root = runCatching { JsonParser.parseString(text) }.getOrNull() ?: return null
        val itemsJson: JsonArray
        var name = fallbackName
        when {
            root.isJsonArray -> itemsJson = root.asJsonArray
            root.isJsonObject -> {
                val o = root.asJsonObject
                // A different `format` is some other JSON file; refuse it rather than guess.
                o.str("format")?.let { if (it != FORMAT) return null }
                name = o.str("name")?.takeIf { it.isNotBlank() }?.take(MAX_FIELD_CHARS) ?: fallbackName
                itemsJson = (o.get("items") as? JsonElement)?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            }
            else -> return null
        }
        val items = itemsJson.mapNotNull { e ->
            val o = e.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val title = o.str("title")?.trim().orEmpty().take(MAX_FIELD_CHARS)
            if (title.isEmpty()) return@mapNotNull null
            ReadingListItem(
                title = title,
                author = o.str("author")?.trim().orEmpty().take(MAX_FIELD_CHARS),
                type = normalizeType(o.str("type")),
                sourceId = o.str("sourceId")?.takeIf { it.isNotBlank() }?.take(MAX_FIELD_CHARS),
                sourceName = o.str("sourceName")?.takeIf { it.isNotBlank() }?.take(MAX_FIELD_CHARS),
                // A cut-off url is a wrong url, so an overlong one is dropped, not truncated.
                url = o.str("url")?.trim()?.takeIf {
                    it.length <= MAX_FIELD_CHARS && (it.startsWith("http://") || it.startsWith("https://"))
                },
            )
        }.take(MAX_ITEMS)
        return items.takeIf { it.isNotEmpty() }?.let { ReadingList(name, it) }
    }

    private val LINE = Regex("""^[-*•]?\s*(.+?)(?:\s+-\s+(.+?))?\s*\((Novel|Comic|Manga)\)(?:\s+(https?://\S+))?\s*$""", RegexOption.IGNORE_CASE)

    private fun parseText(text: String, fallbackName: String): ReadingList? {
        val lines = text.lineSequence().take(MAX_LINES).map { it.trim().take(MAX_LINE_CHARS) }.filter { it.isNotEmpty() }.toList()
        val items = lines.mapNotNull { line ->
            val m = LINE.matchEntire(line) ?: return@mapNotNull null
            ReadingListItem(
                title = m.groupValues[1].trim().take(MAX_FIELD_CHARS),
                author = m.groupValues[2].trim().take(MAX_FIELD_CHARS),
                type = normalizeType(m.groupValues[3]),
                url = m.groupValues[4].ifBlank { null },
            )
        }.take(MAX_ITEMS)
        if (items.isEmpty()) return null
        val first = lines.first()
        val name = if (LINE.matches(first)) fallbackName else first.take(MAX_FIELD_CHARS)
        return ReadingList(name, items)
    }

    private fun JsonObject.str(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    fun normalizeType(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "manga", "comic", "comics", "manhwa", "manhua" -> "MANGA"
        else -> "NOVEL"
    }

    /**
     * True when [url] may be fetched for a source whose site is [siteUrl]: its host is the site's
     * host or a subdomain of it, and it is https unless the site itself is http. A list file is
     * untrusted, so it can never point the app at another host.
     */
    fun urlAllowedForSite(url: String, siteUrl: String?): Boolean {
        val site = siteUrl?.let { runCatching { java.net.URI(it.trim()) }.getOrNull() } ?: return false
        val target = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
        val siteHost = site.host?.lowercase()?.removePrefix("www.") ?: return false
        val host = target.host?.lowercase() ?: return false
        if (target.userInfo != null) return false
        val scheme = target.scheme?.lowercase()
        if (scheme != "https" && !(scheme == "http" && site.scheme.equals("http", ignoreCase = true))) return false
        return host == siteHost || host == "www.$siteHost" || host.endsWith(".$siteHost")
    }

    /**
     * Url lookup when the item's source is installed ([siteOf] gives its base url, null if not
     * installed) and the url belongs to that site; title search otherwise.
     */
    fun planFor(item: ReadingListItem, siteOf: (String) -> String?): ResolutionPlan {
        val sourceId = item.sourceId
        val url = item.url
        return if (!sourceId.isNullOrBlank() && !url.isNullOrBlank() && urlAllowedForSite(url, siteOf(sourceId))) {
            ResolutionPlan.ByUrl(sourceId, url)
        } else {
            ResolutionPlan.BySearch
        }
    }

    /** The first search result that is the same book as [item] (same title key, compatible author). */
    fun pickMatch(item: ReadingListItem, candidates: List<NovelPreview>, candidateType: String = item.type): NovelPreview? {
        val wanted = NovelPreview(id = "", title = item.title, author = item.author, coverUrl = null, description = "", source = "")
        return candidates.firstOrNull { sameBook(wanted, it, item.type, candidateType) }
    }

    /** True when a library book is the same as [item]: same title key and compatible authors. */
    fun inLibrary(item: ReadingListItem, libraryTitle: String, libraryAuthor: String, libraryType: String): Boolean {
        if (titleKey(normalizeType(libraryType), libraryTitle) != titleKey(item.type, item.title)) return false
        val a = com.abhinavxt.novelforge.data.normalizeTitle(item.author)
        val b = com.abhinavxt.novelforge.data.normalizeTitle(libraryAuthor)
        return a.isEmpty() || b.isEmpty() || a == b
    }
}
