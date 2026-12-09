package com.abhinavxt.novelforge.data.importer

/** An installed source as the matcher sees it; [siteOverrides] are the user's own addresses for it. */
data class SourceCandidate(val id: String, val name: String, val site: String, val siteOverrides: List<String> = emptyList())

sealed interface SourceMatch {
    data class Matched(val sourceId: String) : SourceMatch
    data class Unmatched(val reason: String) : SourceMatch
}

/** Lowercase, drop a trailing "(EN)"-style tag, then keep only letters and digits: "MANGADEX" == "MangaDex (EN)". */
fun normalizeSourceName(name: String): String =
    name.replace(Regex("\\s*\\([^)]*\\)\\s*$"), "").lowercase().filter { it.isLetterOrDigit() }

/** Host without `www.`, lowercase; null when [url] has none (relative paths). */
fun hostOf(url: String): String? {
    val t = url.trim()
    if (t.isEmpty()) return null
    val withScheme = if (t.startsWith("//")) "https:$t" else if ("://" in t) t else return null
    val host = try { java.net.URI(withScheme).host } catch (e: Exception) { null } ?: return null
    return host.lowercase().removePrefix("www.").ifEmpty { null }
}

/** Order: plugin id, site host, normalized name, otherwise unmatched. */
fun matchSource(entry: ForeignEntry, candidates: List<SourceCandidate>): SourceMatch {
    entry.pluginIdHint?.let { hint ->
        candidates.firstOrNull { it.id == hint }?.let { return SourceMatch.Matched(it.id) }
    }
    val hosts = listOfNotNull(
        entry.sourceHost?.let { hostOf(it) ?: it.lowercase().removePrefix("www.") },
        hostOf(entry.url)
    )
    if (hosts.isNotEmpty()) {
        for (c in candidates) {
            val ch = (listOf(c.site) + c.siteOverrides).mapNotNull { hostOf(it) }
            if (hosts.any { it in ch }) return SourceMatch.Matched(c.id)
        }
    }
    entry.sourceName?.let { n ->
        val norm = normalizeSourceName(n)
        if (norm.isNotEmpty()) {
            candidates.firstOrNull { normalizeSourceName(it.name) == norm }?.let { return SourceMatch.Matched(it.id) }
        }
    }
    val label = entry.sourceName ?: entry.pluginIdHint ?: entry.sourceHost ?: "unknown source"
    return SourceMatch.Unmatched("No installed source for $label")
}

/** Same order as [backup].entries. */
fun matchAll(backup: ForeignBackup, candidates: List<SourceCandidate>): List<Pair<ForeignEntry, SourceMatch>> =
    backup.entries.map { it to matchSource(it, candidates) }
