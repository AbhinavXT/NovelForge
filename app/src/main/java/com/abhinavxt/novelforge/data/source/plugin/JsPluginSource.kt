package com.abhinavxt.novelforge.data.source.plugin

// Source plugins — the Source adapter.
//
// Wraps one installed JS plugin and exposes it through NovelForge's Source
// interface, so search, library, downloads, the reader and the update checker
// treat it like any built-in source.
//
// IDs follow the same reversible scheme as NfSourceAdapter:
//     sourceId  = "js-<sanitised plugin id>"   (never contains "_")
//     novelId   = "<sourceId>_<base64url(novelUrl)>"
//     chapterId = "<novelId>_c<sha1(chapterUrl)[0..9]>"
//
// Bundled plugins that replaced a built-in source register under that
// source's id instead (InstalledPlugin.legacySourceId). If the old source
// wrote ids in a different format ("rr_12345"), the plugin returns them as
// `id` on novels, list items and chapters; they are only accepted when they
// start with that source's prefix, so a plugin can never hand out ids that
// route to another source. Without an `id`, the default scheme applies.
//
// The script is compiled lazily on first use (or by warmUp() in the
// background), so registering every installed plugin at app start costs one
// small JSON read, not N script evaluations.

import android.util.Base64
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.BrowseFilters
import com.abhinavxt.novelforge.data.source.BrowseSource
import com.abhinavxt.novelforge.data.source.FilterOption
import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.PageSource
import com.abhinavxt.novelforge.util.Logger
import com.abhinavxt.novelforge.util.ReaderText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.security.MessageDigest

class JsPluginSource(
    val plugin: InstalledPlugin,
    private val scriptFile: File,
    private val http: PluginHttp,
    /** Where this source's settings live (see [sharedPreferencesStore]); null means no settings. */
    private val prefStore: PluginPrefStore? = null,
    /** The built-in browser transport, asked for only when "Load through browser" is on. */
    private val browserHttp: () -> PluginHttp = { PluginHttp { throw java.io.IOException("Browser unavailable") } },
) : BrowseSource, PageSource, com.abhinavxt.novelforge.data.source.NovelIdCodec {

    override val id: String = plugin.sourceId
    override val name: String =
        if (plugin.lang.equals("en", ignoreCase = true) || plugin.lang.isBlank()) plugin.name
        else "${plugin.name} (${plugin.lang})"
    override val baseUrl: String = plugin.site

    private val legacyPrefix: String? = plugin.legacyIdPrefix?.let { "${it}_" }

    /**
     * Former built-ins whose id is also one of SourceManager.constructNovelUrl's
     * hardcoded prefixes ("rnf_<slug>" etc.). The default "<sourceId>_<base64>"
     * id would be read back as a slug there, so these must supply ids.
     */
    private val requiresExplicitIds: Boolean = id in PluginManager.HARDCODED_URL_PREFIXES

    @Volatile private var loaded: JsPlugin? = null
    @Volatile private var cachedFilters: BrowseFilters? = null

    private fun runtime(): JsPlugin = loaded ?: synchronized(this) {
        loaded ?: JsPlugin.load(
            script = readVerifiedScript(),
            fileName = scriptFile.name,
            // Read per call, so toggling the setting needs no reload.
            http = { req -> (if (browserFetchEnabled()) browserHttp() else http).execute(req) },
            log = { Logger.d(TAG, "[${plugin.id}] $it") },
            prefs = prefStore,
        ).also { loaded = it }
    }

    /**
     * The script text, after checking the file still has the bytes that were installed (and, for
     * third-party plugins, approved). A record without a hash is a legacy install and is allowed.
     */
    private fun readVerifiedScript(): String {
        val bytes = scriptFile.readBytes()
        val expected = plugin.sha256
        if (expected != null) {
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            if (actual != expected) {
                throw PluginException("'${plugin.name}' was modified after it was installed; reinstall it")
            }
        }
        return PluginManager.decodeScript(bytes)
    }

    /**
     * Drops the compiled script and cached filters so the next call re-runs the
     * script and sees changed settings. Calls already running finish on the old runtime.
     */
    fun reload() {
        synchronized(this) {
            loaded = null
            cachedFilters = null
        }
    }

    /** The declared settings with their current values; null without a store or if the script doesn't load. */
    fun preferences(): PluginPreferences? {
        val store = prefStore ?: return null
        return runtimeOrNull()?.let { rt ->
            val browser = PluginPreference(
                BROWSER_PREF_KEY, PluginPrefType.SWITCH, "Load through browser",
                "Fetch this site's pages with the built-in browser. Slower; use when the site blocks the app but opens in the browser.",
                rt.capabilities.browserFetch,
            )
            PluginPreferences(rt.capabilities.preferences + browser, store)
        }
    }

    /** Whether this source's requests go through the built-in browser. */
    fun browserFetchEnabled(): Boolean = browserFetchOn(prefStore, loaded?.capabilities?.browserFetch == true)

    /** Turns "Load through browser" on; takes effect on the next request. */
    fun enableBrowserFetch() { prefStore?.put(BROWSER_PREF_KEY, true) }

    /** Compiles the script now. Failures are left for the first real call to report. */
    fun warmUp() {
        runCatching { runtime() }
    }

    /** The runtime if it compiles; null (logged) otherwise. Used by the synchronous properties. */
    private fun runtimeOrNull(): JsPlugin? = try {
        runtime()
    } catch (e: Exception) {
        Logger.e(TAG, "[${plugin.id}] failed to load: ${e.message}")
        null
    }

    // ── Optional exports ────────────────────────────────────────────────
    // Read from the snapshot JsPlugin takes at load time, so asking for them
    // never waits on the call lock. canBrowse/filters may still compile the
    // script on first use; warmUp() normally does that at start-up.

    private fun capabilities(): PluginCapabilities? = runtimeOrNull()?.capabilities

    override val canBrowse: Boolean get() = capabilities()?.canBrowse == true

    /** The declared `contentType`, or null while the plugin can't be loaded. */
    val declaredContentType: String? get() = capabilities()?.contentType

    /** True for a plugin that declares `contentType: "manga"`. */
    val isManga: Boolean get() = capabilities()?.contentType == CONTENT_TYPE_MANGA

    override val filters: BrowseFilters
        get() = cachedFilters ?: synchronized(this) { cachedFilters ?: buildFilters().also { cachedFilters = it } }

    private fun buildFilters(): BrowseFilters {
        val raw = capabilities()?.filters ?: return BrowseFilters()
        fun options(key: String) = (raw[key] as? List<*>).orEmpty()
            .filterIsInstance<Map<*, *>>()
            .mapNotNull { o ->
                val value = o["value"]?.toString() ?: return@mapNotNull null
                FilterOption(label = o["label"]?.toString() ?: value, value = value)
            }
        return BrowseFilters(categories = options("categories"), orderBys = options("orderBys"), tags = options("tags"))
    }

    /** `rateLimitMs`: wait this long before each call, one call at a time. */
    private val rateLimitMutex = Mutex()

    /**
     * Runs a plugin function off the main thread; cancellation interrupts the
     * script. The runtime (and with it rateLimitMs) is resolved on IO too.
     */
    private suspend fun call(function: String, vararg args: Any?): Any? {
        val plugin = withContext(Dispatchers.IO) { runtime() }
        val run: suspend () -> Any? = { runInterruptible(Dispatchers.IO) { plugin.call(function, *args) } }
        val rateLimitMs = plugin.capabilities.rateLimitMs
        if (rateLimitMs == 0L) return run()
        return rateLimitMutex.withLock {
            delay(rateLimitMs)
            run()
        }
    }

    // ── Ids ─────────────────────────────────────────────────────────────

    private val b64Flags = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

    fun novelIdFromUrl(novelUrl: String): String =
        id + "_" + Base64.encodeToString(novelUrl.toByteArray(Charsets.UTF_8), b64Flags)

    override fun novelUrlFromId(novelId: String): String = runCatching {
        String(Base64.decode(novelId.removePrefix("${id}_"), b64Flags), Charsets.UTF_8)
    }.getOrDefault("")

    private fun chapterIdFor(novelId: String, chapterUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(chapterUrl.toByteArray(Charsets.UTF_8))
        return "${novelId}_c" + digest.joinToString("") { "%02x".format(it) }.take(10)
    }

    /** A plugin-supplied id, if this plugin may supply ids and it has the right prefix. */
    private fun explicitId(item: Map<*, *>): String? {
        val prefix = legacyPrefix ?: return null
        val given = item.str("id") ?: return null
        if (given.startsWith(prefix) && given.length > prefix.length) return given
        Logger.e(TAG, "[${plugin.id}] ignoring id '$given' (must start with '$prefix')")
        return null
    }

    // ── Conversion ──────────────────────────────────────────────────────

    /** Plugins may return absolute URLs (`url`) or site-relative paths (`path`, LNReader style). */
    private fun resolve(urlOrPath: String?): String? {
        val raw = urlOrPath?.trim()?.ifEmpty { null } ?: return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        if (raw.startsWith("//")) return "https:$raw"
        return runCatching { URI(plugin.site.trimEnd('/') + "/").resolve(raw.removePrefix("/")).toString() }
            .getOrNull()
    }

    /** A cover URL; its host is registered so the image loader sends this plugin's Referer and User-Agent. */
    private fun coverUrl(raw: String?): String? = resolve(raw)?.also { PluginCoverHeaders.register(it, plugin.site) }

    /** A string field; blank counts as missing. Not trimmed: values reach the app as the plugin wrote them. */
    private fun Map<*, *>.str(key: String): String? =
        (this[key] as? String)?.takeIf { it.isNotBlank() }

    private fun Map<*, *>.link(): String? = resolve(str("url") ?: str("path"))

    private fun toPreviews(result: Any?): List<NovelPreview> =
        (result as? List<*>).orEmpty()
            .filterIsInstance<Map<*, *>>()
            .mapNotNull { item ->
                val url = item.link() ?: return@mapNotNull null
                NovelPreview(
                    id = explicitId(item) ?: if (requiresExplicitIds) return@mapNotNull null else novelIdFromUrl(url),
                    title = item.str("name") ?: item.str("title") ?: return@mapNotNull null,
                    author = item.str("author") ?: "",
                    coverUrl = coverUrl(item.str("cover")),
                    description = item.str("summary") ?: "",
                    source = name,
                    status = item.str("status"),
                    chapterCount = (item["chapterCount"] as? Number)?.toDouble()
                        ?.takeIf { it.isFinite() && it >= 0 }?.toInt(),
                    genres = parseGenres(item["genres"]),
                )
            }
            .distinctBy { it.id }

    private inline fun <T> guarded(what: String, fallback: T, rethrowBrowserCheck: Boolean = false, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "[${plugin.id}] $what failed: ${e.message}")
        // Detail and chapter screens need to tell a Cloudflare block from "no result" to offer Open site.
        if (rethrowBrowserCheck && (com.abhinavxt.novelforge.ui.viewmodel.isBrowserCheckError(e) ||
                com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor.wasChallengedRecentlyUrl(baseUrl))) throw e
        fallback
    }

    /**
     * For list calls: logs and rethrows, so the UI can show an error with a Retry instead of an
     * empty list that looks like "nothing found" (or an endless loader).
     */
    private inline fun <T> listCall(what: String, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "[${plugin.id}] $what failed: ${e.message}")
        throw e
    }

    // ── Source ──────────────────────────────────────────────────────────

    override suspend fun search(query: String): List<NovelPreview> =
        listCall("search") { toPreviews(call("searchNovels", query, 1)) }

    override suspend fun getPopular(page: Int): List<NovelPreview> =
        listCall("popularNovels(p$page)") { toPreviews(call("popularNovels", page)) }

    override suspend fun browse(
        page: Int,
        category: String?,
        orderBy: String?,
        tag: String?,
    ): List<NovelPreview> {
        if (!canBrowse) return emptyList()
        return listCall("browseNovels(p$page)") {
            val options = mapOf("category" to category, "orderBy" to orderBy, "tag" to tag)
            toPreviews(call("browseNovels", page, options))
        }
    }

    override suspend fun getNovelDetails(novelUrl: String): Novel? = guarded("parseNovel", null, rethrowBrowserCheck = true) {
        val result = call("parseNovel", novelUrl) as? Map<*, *> ?: return@guarded null
        // Derive the id from the URL the app asked for, so it round-trips
        // exactly with what search()/getPopular() produced.
        val novelId = explicitId(result)
            ?: if (requiresExplicitIds) throw PluginException("parseNovel must return an id for $id") else novelIdFromUrl(novelUrl)
        val isManga = runtime().capabilities.contentType == CONTENT_TYPE_MANGA
        val raw = (result["chapters"] as? List<*>).orEmpty()
            .filterIsInstance<Map<*, *>>()
            .mapNotNull { ch -> ch.link()?.let { url -> url to ch } }
            .distinctBy { it.first }
        val declared = raw.map { (_, ch) -> parseChapterNumber(ch["number"]) }
        val ordinals = chapterOrdinals(declared, isManga)
        val chapters = raw.mapIndexed { index, (url, ch) ->
            Chapter(
                id = explicitId(ch) ?: chapterIdFor(novelId, url),
                number = ordinals[index],
                title = ch.str("name") ?: "Chapter ${index + 1}",
                url = url,
                chapterNumber = declared[index],
                uploadDate = parseChapterDate(ch["date"]),
            )
        }
        Novel(
            id = novelId,
            title = result.str("name") ?: result.str("title") ?: "Untitled",
            author = result.str("author") ?: "",
            coverUrl = coverUrl(result.str("cover")),
            description = result.str("summary") ?: "",
            source = name,
            status = result.str("status") ?: "Unknown",
            genres = parseGenres(result["genres"]),
            chapters = chapters,
            contentType = if (runtime().capabilities.contentType == CONTENT_TYPE_MANGA) com.abhinavxt.novelforge.data.database.ContentType.MANGA else com.abhinavxt.novelforge.data.database.ContentType.NOVEL,
        )
    }

    /** Related titles from the optional `relatedNovels` export; null when it is missing, throws or returns no list. */
    suspend fun related(novelUrl: String): List<NovelPreview>? = guarded("relatedNovels", null) {
        if (!withContext(Dispatchers.IO) { runtime().hasFunction("relatedNovels") }) return@guarded null
        val result = call("relatedNovels", novelUrl)
        if (result is List<*>) toPreviews(result).take(50) else null
    }

    /** Pages of a manga chapter; null when the plugin returned text (a novel) or nothing usable. */
    override suspend fun getChapterPages(chapterUrl: String): List<PageRequest>? = guarded("parseChapter(pages)", null) {
        val result = call("parseChapter", chapterUrl) as? Map<*, *> ?: return@guarded null
        val shared = result.headerMap("headers")
        (result["pages"] as? List<*>).orEmpty().mapNotNull { page ->
            val (raw, own) = when (page) {
                is String -> page to emptyMap()
                is Map<*, *> -> page.str("url") to page.headerMap("headers")
                else -> null to emptyMap()
            }
            // http(s) only: no file:, content: or data: URLs from a plugin.
            val url = resolve(raw)?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            url?.let { PageRequest(it, shared + own) }
        }.take(MAX_PAGES).ifEmpty { null }
    }

    private fun Map<*, *>.headerMap(key: String): Map<String, String> =
        (this[key] as? Map<*, *>).orEmpty().entries
            .mapNotNull { (k, v) -> if (k != null && v != null) k.toString() to (if (v is Double && v % 1.0 == 0.0) v.toLong().toString() else v.toString()) else null }
            .toMap()

    override suspend fun getChapterContent(chapterUrl: String): String? = guarded("parseChapter", null, rethrowBrowserCheck = true) {
        val html = call("parseChapter", chapterUrl) as? String ?: return@guarded null
        runInterruptible(Dispatchers.Default) {
            // `stripCredits: false` keeps "Translator: … Editor: …" lines and author notes.
            val stripCredits = runtime().capabilities.stripCredits
            ReaderText.fromHtml(if (stripCredits) CreditStripper.strip(html) else html)
        }.ifBlank { null }
    }

    private companion object {
        /** Strings only, trimmed, blanks dropped; anything else is ignored. */
        fun parseGenres(raw: Any?): List<String> = (raw as? List<*>).orEmpty()
            .mapNotNull { (it as? String)?.trim()?.takeIf { g -> g.isNotEmpty() && g.length <= MAX_GENRE_LENGTH } }
            .take(MAX_GENRES)

        const val MAX_GENRES = 30
        const val MAX_GENRE_LENGTH = 40
        /**
         * Ordinal (`Chapter.number`) per chapter. Comics always use the position (progress and
         * "n / total" treat number as an index). Novels keep the source's integer part while it is
         * unique across the list (legacy behaviour, keeps progress stable); a duplicate such as
         * 1 and 1.5 switches the whole list to positions.
         */
        fun chapterOrdinals(declared: List<Double?>, isManga: Boolean): List<Int> {
            val positions = declared.indices.map { it + 1 }
            if (isManga) return positions
            val own = declared.mapIndexed { i, d -> d?.takeIf { it < Int.MAX_VALUE }?.toInt() ?: (i + 1) }
            return if (own.toSet().size == own.size) own else positions
        }

        const val TAG = "JsPlugin"
        const val MAX_PAGES = 1000
    }
}
