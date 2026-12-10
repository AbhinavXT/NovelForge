package com.abhinavxt.novelforge.data.recs

import com.abhinavxt.novelforge.data.Tags
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.server.ServerSource
import com.abhinavxt.novelforge.data.source.BrowseSource
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.plugin.JsPluginSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout

/** [failed] counts sources that errored or timed out; [asked] those that were tried. */
data class TagSearchResult(val items: List<NovelPreview>, val asked: Int, val failed: Int)

/**
 * Finds books for one tag across the installed sources of one content type: the source's own tag filter when it has
 * one (as the recommender does), otherwise a text search for the tag. First page only, nothing stored.
 */
class TagSearch(
    private val sources: List<Source>,
    private val usable: (Source) -> Boolean,
    private val typeOf: (Source) -> String = { if ((it as? JsPluginSource)?.isManga == true) ContentType.MANGA else ContentType.NOVEL },
    private val timeoutMs: Long = 15_000L,
    private val maxSources: Int = 10,
    private val perSource: Int = 12
) {
    suspend fun search(tag: String, contentType: String): TagSearchResult {
        val key = Tags.key(tag)
        val picked = sources.filter { it !is ServerSource && typeOf(it) == contentType && usable(it) }.take(maxSources)
        val gate = Semaphore(4)
        val rows = coroutineScope {
            picked.map { s ->
                async {
                    gate.withPermit {
                        try {
                            withTimeout(timeoutMs) { fetch(s, tag, key).take(perSource) }
                        } catch (e: CancellationException) {
                            if (e is kotlinx.coroutines.TimeoutCancellationException) null else throw e
                        } catch (e: Exception) {
                            null
                        }
                    }
                }
            }.awaitAll()
        }
        return TagSearchResult(rows.filterNotNull().flatten().distinctBy { it.id }, picked.size, rows.count { it == null })
    }

    private suspend fun fetch(s: Source, tag: String, key: String): List<NovelPreview> {
        val opt = (s as? BrowseSource)?.takeIf { it.canBrowse }?.filters?.tags
            ?.firstOrNull { Tags.key(it.label) == key || Tags.key(it.value) == key }
        return if (opt != null) (s as BrowseSource).browse(1, null, null, opt.value) else s.search(tag)
    }

}
