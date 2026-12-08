package com.abhinavxt.novelforge.data.importer

import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.normalizeTitle
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.net.WebCookies
import com.abhinavxt.novelforge.data.source.plugin.JsPluginSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

enum class ImportOutcome { IMPORTED, ALREADY_IN_LIBRARY, NOT_FOUND, UNMATCHED, FAILED }

data class TitleResult(val title: String, val outcome: ImportOutcome, val detail: String? = null)

data class ImportReport(val results: List<TitleResult>, val categoriesCreated: Int) {
    fun count(o: ImportOutcome) = results.count { it.outcome == o }
}

/** Installed sources as the matcher sees them (the user's Site address counts as an override). */
fun installedSourceCandidates(): List<SourceCandidate> = SourceManager.getAllSources().map { s ->
    val custom = (s as? JsPluginSource)?.let { js -> runCatching { WebCookies.siteAddress(js.preferences()) }.getOrNull() }
    SourceCandidate(s.id, s.name, s.baseUrl, listOfNotNull(custom?.takeIf { it.isNotBlank() }))
}

/** Progress of the running (or last) import, shared between the worker and the screen. */
object ForeignImportState {
    sealed interface State {
        data object Idle : State
        data class Running(val done: Int, val total: Int, val title: String) : State
        data class Done(val report: ImportReport) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()
    fun set(s: State) { _state.value = s }
}

/**
 * Applies a parsed foreign backup: adds each matched library title through its source, then sets the
 * reading position, chapter bookmarks and categories. One title failing never stops the others.
 */
class ForeignImporter(
    private val repo: NovelRepository,
    private val sourceFor: (String) -> Source? = { SourceManager.getSource(it) },
    private val siteFor: (Source) -> String = { it.baseUrl },
    private val urlForId: (String) -> String = { SourceManager.constructNovelUrl(it) },
    /** Pause between two requests to the same source. */
    private val throttleMs: Long = 2000L,
    private val pause: suspend (Long) -> Unit = { delay(it) }
) {
    suspend fun apply(
        matches: List<Pair<ForeignEntry, SourceMatch>>,
        onProgress: (done: Int, total: Int, title: String) -> Unit = { _, _, _ -> }
    ): ImportReport {
        val existing = repo.getCategories().first().associate { it.name.trim().lowercase() to it.id }.toMutableMap()
        var created = 0
        val results = ArrayList<TitleResult>()
        val seenSources = HashSet<String>()
        matches.forEachIndexed { i, (entry, match) ->
            onProgress(i, matches.size, entry.title)
            val result = when (match) {
                is SourceMatch.Unmatched -> TitleResult(entry.title, ImportOutcome.UNMATCHED, match.reason)
                is SourceMatch.Matched -> try {
                    if (!seenSources.add(match.sourceId)) pause(throttleMs)
                    applyOne(entry, match.sourceId, existing) { created++ }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    TitleResult(entry.title, ImportOutcome.FAILED, e.message ?: e.javaClass.simpleName)
                }
            }
            results += result
        }
        onProgress(matches.size, matches.size, "")
        return ImportReport(results, created)
    }

    private suspend fun applyOne(
        entry: ForeignEntry,
        sourceId: String,
        categories: MutableMap<String, Long>,
        onCategoryCreated: () -> Unit
    ): TitleResult {
        val source = sourceFor(sourceId) ?: return TitleResult(entry.title, ImportOutcome.FAILED, "Source is not installed")
        val novel = resolve(entry, source)
            ?: return TitleResult(entry.title, ImportOutcome.NOT_FOUND, "Not found on ${source.name}")

        val categoryIds = HashSet<Long>()
        for (name in entry.categories) {
            val key = name.trim().lowercase()
            if (key.isEmpty()) continue
            val id = categories[key] ?: repo.createCategory(name).also { categories[key] = it; onCategoryCreated() }
            categoryIds += id
        }

        if (repo.isInLibrary(novel.id)) {
            repo.addNovelsToCategories(listOf(novel.id), categoryIds)
            return TitleResult(entry.title, ImportOutcome.ALREADY_IN_LIBRARY)
        }
        repo.addToLibrary(novel)
        repo.addNovelsToCategories(listOf(novel.id), categoryIds)

        val chapters = repo.getChaptersOnce(novel.id)
        importPointer(entry, chapters)?.let { p ->
            if (p.completed) repo.markAllRead(novel.id) else repo.setReadPointer(novel.id, p.chapter, p.pageIndex)
        }
        repo.setChapterBookmarks(novel.id, importBookmarks(entry, chapters), true)
        return TitleResult(entry.title, ImportOutcome.IMPORTED)
    }

    /** Details by url; when that fails, a search whose single result has the same normalized title. */
    private suspend fun resolve(entry: ForeignEntry, source: Source): Novel? {
        val url = if (hostOf(entry.url) != null) entry.url
        else siteFor(source).trimEnd('/') + "/" + entry.url.trimStart('/')
        val direct = try { source.getNovelDetails(url) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        if (direct != null) return direct
        val wanted = normalizeTitle(entry.title)
        if (wanted.isBlank()) return null
        val hits = source.search(entry.title).filter { normalizeTitle(it.title) == wanted }
        val hit = hits.singleOrNull() ?: return null
        return source.getNovelDetails(urlForId(hit.id))
    }
}
