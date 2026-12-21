package com.abhinavxt.novelforge.data.catalog

import android.content.Context
import com.abhinavxt.novelforge.BuildConfig
import com.abhinavxt.novelforge.data.source.SourceHttp
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.Calendar

/** Charts with a 6 hour cache; a stale copy is returned when the refresh fails. */
class ChartRepository(
    private val aniList: AniListClient,
    private val mangaUpdates: MangaUpdatesClient,
    private val cache: CatalogCache,
    private val enabled: () -> Boolean,
    private val today: () -> Calendar = { Calendar.getInstance() },
) {
    data class Result(val entries: List<CatalogEntry>, val stale: Boolean)

    private val gson = Gson()
    private val listType = object : TypeToken<List<CatalogEntry>>() {}.type

    /** Parsed cache entry, or null (and the bad file deleted) when it is corrupt. */
    private fun parse(key: String, json: String): List<CatalogEntry>? = try {
        gson.fromJson<List<CatalogEntry>>(json, listType)
    } catch (_: com.google.gson.JsonParseException) {
        null
    }.also { if (it == null) cache.remove(key) }

    suspend fun chart(provider: CatalogProvider, type: ChartType, kind: ChartKind, refresh: Boolean = false): Result {
        if (!enabled()) throw CatalogDisabled()
        val key = "chart|${provider.name}|${type.name}|${kind.name}"
        if (!refresh) cache.get(key, CatalogCache.CHART_TTL_MS)?.let { json -> parse(key, json)?.let { return Result(it, false) } }
        return try {
            val entries = when (provider) {
                CatalogProvider.ANILIST -> aniList.chart(type, kind, today())
                CatalogProvider.MANGAUPDATES -> mangaUpdates.chart(type, kind)
            }
            if (!enabled()) throw CatalogDisabled()
            cache.put(key, gson.toJson(entries))
            Result(entries, false)
        } catch (e: CatalogDisabled) {
            throw e
        } catch (e: java.io.IOException) {
            if (!enabled()) throw CatalogDisabled()
            val old = cache.get(key, CatalogCache.CHART_TTL_MS, allowStale = true)?.let { parse(key, it) } ?: throw e
            Result(old, true)
        }
    }
}

/** Process-wide wiring. Nothing here touches the network until a client method is called with the toggle on. */
object Catalogs {
    private var charts: ChartRepository? = null
    private var alt: AltTitles? = null

    fun prefs(context: Context) = CatalogPrefs(context)

    @Synchronized
    private fun init(context: Context) {
        if (charts != null) return
        val app = context.applicationContext
        val prefs = CatalogPrefs(app)
        val enabled = { prefs.enabled }
        val http = CatalogHttp.build(SourceHttp.client, "NovelForge/${BuildConfig.VERSION_NAME}")
        val ani = AniListClient(CatalogTransport(http, 2_500), enabled)
        val mu = MangaUpdatesClient(CatalogTransport(http, 1_000), enabled)
        val cache = CatalogCache(cacheDir(app))
        charts = ChartRepository(ani, mu, cache, enabled)
        alt = AltTitles(ani, mu, cache, enabled)
    }

    fun charts(context: Context): ChartRepository { init(context); return charts!! }
    fun altTitles(context: Context): AltTitles { init(context); return alt!! }

    fun clearCache(context: Context) {
        val cache = CatalogCache(cacheDir(context.applicationContext))
        val covers = coverUrls(cache.allPayloads())
        cache.clear()
        evictCovers(context.applicationContext, covers)
    }

    /** Cover URLs found in cached chart payloads (alt-title payloads and corrupt ones yield none). */
    internal fun coverUrls(payloads: List<String>): Set<String> {
        val gson = Gson()
        val type = object : TypeToken<List<CatalogEntry>>() {}.type
        return payloads.flatMap { p ->
            try { gson.fromJson<List<CatalogEntry>>(p, type).orEmpty().mapNotNull { it?.coverUrl } }
            catch (_: Exception) { emptyList() }
        }.toSet()
    }

    /** Removes only these URLs from Coil's disk and memory caches, leaving library covers alone. */
    private fun evictCovers(context: Context, urls: Set<String>) {
        if (urls.isEmpty()) return
        try {
            val loader = coil.Coil.imageLoader(context)
            loader.diskCache?.let { d -> urls.forEach { d.remove(it) } }
            loader.memoryCache?.let { m ->
                m.keys.filter { it.key in urls }.forEach { m.remove(it) }
            }
        } catch (_: Exception) {
        }
    }

    /** Turns the catalogs on or off; turning them off also deletes everything cached from them. */
    fun setEnabled(context: Context, on: Boolean) {
        CatalogPrefs(context).enabled = on
        if (!on) clearCache(context.applicationContext)
    }

    private fun cacheDir(context: Context) = File(context.cacheDir, "catalog")
}
