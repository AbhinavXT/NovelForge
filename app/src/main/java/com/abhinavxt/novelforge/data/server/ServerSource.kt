package com.abhinavxt.novelforge.data.server

import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.BrowseFilters
import com.abhinavxt.novelforge.data.source.BrowseSource
import com.abhinavxt.novelforge.data.source.FilterOption
import com.abhinavxt.novelforge.data.source.NovelIdCodec
import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.PageSource
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A Komga or Kavita server as a manga source. Failures are logged (without URLs) and surface as empty/null results. */
class ServerSource(val config: ServerConfig, internal val api: ServerApi) : BrowseSource, PageSource, NovelIdCodec {

    override val id: String = config.id
    override val name: String = config.name
    override val baseUrl: String = api.baseUrl
    override val canBrowse: Boolean = true

    @Volatile private var libraries: List<ServerLibrary> = emptyList()

    override val filters: BrowseFilters
        get() = BrowseFilters(
            categories = libraries.map { FilterOption(it.name, it.id) },
            orderBys = listOf(FilterOption("Recently updated", SORT_RECENT), FilterOption("Title", SORT_TITLE)),
        )

    override suspend fun search(query: String): List<NovelPreview> =
        guarded("search", emptyList()) { api.search(query) }

    override suspend fun getPopular(page: Int): List<NovelPreview> = browse(page, null, null, null)

    override suspend fun browse(page: Int, category: String?, orderBy: String?, tag: String?): List<NovelPreview> =
        guarded("browse", emptyList()) {
            if (libraries.isEmpty()) libraries = runCatching { api.libraries() }.getOrDefault(emptyList())
            api.browse(page, category, orderBy)
        }

    override suspend fun getNovelDetails(novelUrl: String): Novel? = guarded("details", null) {
        val seriesId = novelUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
        api.details(novelUrl, "${id}_$seriesId")
    }

    /** Comic servers have no text chapters. */
    override suspend fun getChapterContent(chapterUrl: String): String? = null

    override suspend fun getChapterPages(chapterUrl: String): List<PageRequest>? =
        guarded("pages", null) { api.pages(chapterUrl) }

    override fun novelUrlFromId(novelId: String): String =
        if (novelId.startsWith("${id}_")) api.novelUrl(novelId.removePrefix("${id}_")) else ""

    /** For the Servers dialog's "Test connection". Throws [ServerException]. */
    suspend fun testConnection(): List<ServerLibrary> = withContext(Dispatchers.IO) { api.libraries() }

    private suspend fun <T> guarded(what: String, fallback: T, block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = (e as? ServerException)?.reason?.name ?: e.javaClass.simpleName
            Logger.e("ServerSource", "$what failed on ${config.kind.label} server: $reason")
            fallback
        }
    }
}
