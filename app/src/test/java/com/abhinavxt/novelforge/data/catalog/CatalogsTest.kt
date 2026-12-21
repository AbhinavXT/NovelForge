package com.abhinavxt.novelforge.data.catalog

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.Calendar
import java.util.GregorianCalendar

class CatalogsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fixture(name: String) =
        javaClass.getResourceAsStream("/catalog/$name")!!.bufferedReader().use { it.readText() }

    /** Records every request that reaches it (after the host allowlist) and answers from [reply]. */
    private class Fake(val reply: (Request, String) -> String) : Interceptor {
        val requests = mutableListOf<Request>()
        val bodies = mutableListOf<String>()
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val body = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            requests += req; bodies += body
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(reply(req, body).toResponseBody("application/json".toMediaType())).build()
        }
    }

    private class Rig(val fake: Fake, var on: Boolean, cache: CatalogCache) {
        val http = CatalogHttp.build(OkHttpClient(), "NovelForge/test", fake)
        val ani = AniListClient(CatalogTransport(http, 0), { on })
        val mu = MangaUpdatesClient(CatalogTransport(http, 0), { on })
        val charts = ChartRepository(ani, mu, cache, { on }, today = { GregorianCalendar(2026, Calendar.NOVEMBER, 20) })
        val alt = AltTitles(ani, mu, cache, { on })
    }

    private fun rig(on: Boolean, reply: (Request, String) -> String = { _, _ -> "{}" }) =
        Rig(Fake(reply), on, CatalogCache(tmp.newFolder()))

    @Test fun anilistChartParsesLiveFixture() {
        val e = AniListClient.parseChart(fixture("anilist_chart_novel.json"))
        assertEquals(3, e.size)
        val first = e.first()
        assertEquals("214026", first.id)
        assertEquals("Seishun Buta Yarou wa Doctor Pig no Yume wo Minai+", first.title) // english is null
        assertEquals("Light novel", first.format)
        assertEquals("Ongoing", first.status)
        assertNull(first.chapters)
        assertEquals(listOf("Comedy", "Romance", "Supernatural"), first.genres)
        assertTrue(first.coverUrl!!.startsWith("https://s4.anilist.co/"))
        assertEquals("https://anilist.co/manga/214026", first.siteUrl)
        assertTrue(first.altTitles.isNotEmpty())
    }

    @Test fun anilistManhwaPrefersEnglishTitleAndLabelsFormat() {
        val e = AniListClient.parseChart(fixture("anilist_chart_manhwa.json"))
        assertEquals("The Regressor and the Saintess", e[1].title)
        assertTrue(e.all { it.format == "Manhwa" })
    }

    @Test fun anilistAltMatchIsExactAndTypeAware() {
        val json = fixture("anilist_alt_solo_leveling.json")
        val m = AniListClient.parseAltMatch(json, "solo leveling", comic = true)
        assertNotNull(m)
        assertTrue("Na Honjaman Level Up" in m!!.titles)
        assertNull(AniListClient.parseAltMatch(json, "Solo Level", comic = true))
        assertNull(AniListClient.parseAltMatch(json, "Solo Leveling", comic = false)) // none is a novel
        val ranked = AltTitles.rank(m.titles, "Solo Leveling")
        assertEquals(4, ranked.size)
        assertFalse(ranked.any { it.equals("Solo Leveling", true) })
        assertTrue(ranked.all { t -> t.all { it.code <= 0x024F } }) // Latin first fills the four slots
    }

    @Test fun mangaUpdatesChartParsesLiveFixture() {
        val e = MangaUpdatesClient.parseChart(fixture("mu_chart_manhwa.json"))
        assertEquals(3, e.size)
        assertEquals("48287839619", e[0].id)
        assertEquals("Manhwa", e[0].format)
        assertEquals(listOf("Romance", "Smut", "Yaoi"), e[0].genres)
        assertEquals("https://cdn.mangaupdates.com/image/i545189.jpg", e[0].coverUrl)
        assertTrue(e[0].siteUrl!!.startsWith("https://www.mangaupdates.com/series/"))
    }

    @Test fun mangaUpdatesSearchPicksExactMatchOfRightKind() {
        val json = fixture("mu_search_solo_leveling.json")
        assertEquals("15180124327", MangaUpdatesClient.pickSeriesId(json, "Solo Leveling", comic = true))
        assertEquals("13184758110", MangaUpdatesClient.pickSeriesId(json, "Solo Leveling", comic = false))
        assertNull(MangaUpdatesClient.pickSeriesId(json, "Solo", comic = true))
        val titles = MangaUpdatesClient.parseAssociated(fixture("mu_series_solo_leveling.json"))
        assertTrue("Na Honjaman Level Up" in titles)
    }

    @Test fun seasonalUsesDayBeforeQuarterStart() {
        assertEquals(20260930, AniListClient.seasonStartAfter(GregorianCalendar(2026, Calendar.NOVEMBER, 20)))
        assertEquals(20251231, AniListClient.seasonStartAfter(GregorianCalendar(2026, Calendar.FEBRUARY, 3)))
    }

    @Test fun noRequestWhenToggleOff() = runBlocking {
        val r = rig(on = false)
        suspend fun mustBeDisabled(block: suspend () -> Unit) {
            try { block(); fail("expected CatalogDisabled") } catch (_: CatalogDisabled) {}
        }
        mustBeDisabled { r.ani.chart(ChartType.MANGA, ChartKind.TOP, GregorianCalendar()) }
        mustBeDisabled { r.ani.findTitles("x", true) }
        mustBeDisabled { r.mu.chart(ChartType.MANGA, ChartKind.WEEK) }
        mustBeDisabled { r.mu.findTitles("x", true) }
        mustBeDisabled { r.charts.chart(CatalogProvider.ANILIST, ChartType.MANGA, ChartKind.TOP) }
        mustBeDisabled { r.alt.lookup("x", true) }
        assertEquals(0, r.fake.requests.size)
    }

    @Test fun chartRequestsCarryOnlyChartParameters() = runBlocking {
        val r = rig(on = true) { req, _ ->
            if (req.url.host == CatalogHttp.ANILIST_HOST) fixture("anilist_chart_manhwa.json") else fixture("mu_chart_manhwa.json")
        }
        val a = r.charts.chart(CatalogProvider.ANILIST, ChartType.MANHWA, ChartKind.SEASONAL)
        assertEquals(3, a.entries.size)
        val vars = com.google.gson.JsonParser.parseString(r.fake.bodies[0]).asJsonObject.getAsJsonObject("variables")
        assertEquals(setOf("page", "sort", "format", "country", "after"), vars.keySet())
        assertEquals("KR", vars["country"].asString)
        assertEquals(20260930, vars["after"].asInt)
        r.charts.chart(CatalogProvider.MANGAUPDATES, ChartType.LIGHT_NOVEL, ChartKind.MONTH)
        val mu = com.google.gson.JsonParser.parseString(r.fake.bodies[1]).asJsonObject
        assertEquals(setOf("type", "orderby", "perpage", "page", "exclude_genre"), mu.keySet())
        assertEquals("month1_pos", mu["orderby"].asString)
        // Anonymous: generic agent, no cookies, no referer, nothing else identifying.
        r.fake.requests.forEach {
            assertEquals("NovelForge/test", it.header("User-Agent"))
            assertNull(it.header("Cookie")); assertNull(it.header("Referer")); assertNull(it.header("Authorization"))
        }
        // Second identical call is served from the cache.
        r.charts.chart(CatalogProvider.ANILIST, ChartType.MANHWA, ChartKind.SEASONAL)
        assertEquals(2, r.fake.requests.size)
    }

    @Test fun altLookupSendsOnlyTheTitleAndCaches() = runBlocking {
        val r = rig(on = true) { _, _ -> fixture("anilist_alt_solo_leveling.json") }
        val out = r.alt.lookup("Solo Leveling", comic = true)
        assertTrue(out.isNotEmpty() && out.size <= AltTitles.MAX)
        assertEquals(1, r.fake.requests.size)
        val vars = com.google.gson.JsonParser.parseString(r.fake.bodies[0]).asJsonObject.getAsJsonObject("variables")
        assertEquals(setOf("search"), vars.keySet())
        assertEquals("Solo Leveling", vars["search"].asString)
        assertEquals(out, r.alt.lookup("solo leveling", comic = true))
        assertEquals(1, r.fake.requests.size)
    }

    @Test fun altLookupFallsBackToMangaUpdatesOnlyWithoutAnilistMatch() = runBlocking {
        val r = rig(on = true) { req, _ ->
            when {
                req.url.host == CatalogHttp.ANILIST_HOST -> """{"data":{"Page":{"media":[]}}}"""
                req.method == "GET" -> fixture("mu_series_solo_leveling.json")
                else -> fixture("mu_search_solo_leveling.json")
            }
        }
        val out = r.alt.lookup("Solo Leveling", comic = true)
        assertTrue("Na Honjaman Level Up" in out || out.isNotEmpty())
        assertEquals(listOf("graphql.anilist.co", "api.mangaupdates.com", "api.mangaupdates.com"), r.fake.requests.map { it.url.host })
        assertEquals("/v1/series/15180124327", r.fake.requests[2].url.encodedPath)
    }

    @Test fun corruptChartCacheIsRefetched() = runBlocking {
        val cache = CatalogCache(tmp.newFolder())
        val r = Rig(Fake { _, _ -> fixture("mu_chart_manhwa.json") }, true, cache)
        cache.put("chart|MANGAUPDATES|MANHWA|WEEK", "{\"truncated")
        val res = r.charts.chart(CatalogProvider.MANGAUPDATES, ChartType.MANHWA, ChartKind.WEEK)
        assertFalse(res.stale); assertEquals(3, res.entries.size)
        assertEquals(1, r.fake.requests.size)
    }

    @Test fun corruptAltCacheIsRefetched() = runBlocking {
        val cache = CatalogCache(tmp.newFolder())
        val r = Rig(Fake { _, _ -> fixture("anilist_alt_solo_leveling.json") }, true, cache)
        cache.put("alt|MANGA|" + com.abhinavxt.novelforge.data.normalizeTitle("Solo Leveling"), "[\"cut")
        assertTrue(r.alt.lookup("Solo Leveling", comic = true).isNotEmpty())
        assertEquals(1, r.fake.requests.size)
    }

    @Test fun coverUrlsComeFromChartPayloadsOnly() {
        val payload = com.google.gson.Gson().toJson(listOf(
            CatalogEntry(CatalogProvider.ANILIST, "1", "A", coverUrl = "https://x/a.jpg"),
            CatalogEntry(CatalogProvider.ANILIST, "2", "B")))
        assertEquals(setOf("https://x/a.jpg"), Catalogs.coverUrls(listOf(payload, "[\"alt\"]", "{bad")))
    }

    @Test fun staleChartServedWhenRefreshFails() = runBlocking {
        var fail = false
        val r = rig(on = true) { _, _ -> if (fail) throw IOException("down") else fixture("mu_chart_manhwa.json") }
        r.charts.chart(CatalogProvider.MANGAUPDATES, ChartType.MANHWA, ChartKind.WEEK)
        fail = true
        val res = r.charts.chart(CatalogProvider.MANGAUPDATES, ChartType.MANHWA, ChartKind.WEEK, refresh = true)
        assertTrue(res.stale); assertEquals(3, res.entries.size)
    }

    @Test fun hostsOutsideTheAllowlistAreRefused() {
        val http = CatalogHttp.build(OkHttpClient(), "NovelForge/test", Fake { _, _ -> "{}" })
        try { http.newCall(Request.Builder().url("https://example.com/").build()).execute(); fail() } catch (_: IOException) {}
    }

    @Test fun noRedirectsAndNoInheritedInterceptors() {
        val c = CatalogHttp.build(com.abhinavxt.novelforge.data.source.SourceHttp.client, "NovelForge/test")
        assertFalse(c.followRedirects); assertFalse(c.followSslRedirects)
        assertEquals(1, c.interceptors.size) // only the allowlist; SourceHttp's retry loop is gone
        assertTrue(c.networkInterceptors.isEmpty())
    }

    @Test fun toggleOffMidRequestLeavesNothingCached() = runBlocking {
        val dir = tmp.newFolder()
        lateinit var r: Rig
        val fake = Fake { _, _ -> r.on = false; fixture("mu_chart_manhwa.json") }
        r = Rig(fake, true, CatalogCache(dir))
        try { r.charts.chart(CatalogProvider.MANGAUPDATES, ChartType.MANHWA, ChartKind.WEEK); fail() } catch (_: CatalogDisabled) {}
        assertEquals(0, dir.listFiles()?.size ?: 0)
        r.on = true
        val fake2 = Fake { _, _ -> r.on = false; fixture("anilist_alt_solo_leveling.json") }
        val r2 = Rig(fake2, true, CatalogCache(dir)); r = r2
        try { r2.alt.lookup("Solo Leveling", true); fail() } catch (_: CatalogDisabled) {}
        assertEquals(0, dir.listFiles()?.size ?: 0)
    }

    @Test fun noStaleFallbackWhenDisabled() = runBlocking {
        var failNow = false
        lateinit var r: Rig
        r = rig(on = true) { _, _ -> if (failNow) { r.on = false; throw IOException("down") } else fixture("mu_chart_manhwa.json") }
        r.charts.chart(CatalogProvider.MANGAUPDATES, ChartType.MANHWA, ChartKind.WEEK)
        failNow = true
        try { r.charts.chart(CatalogProvider.MANGAUPDATES, ChartType.MANHWA, ChartKind.WEEK, refresh = true); fail() } catch (_: CatalogDisabled) {}
    }

    @Test fun retryAfterBlocksFurtherRequests() = runBlocking {
        var clock = 1_000L
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("Too Many")
                .header("Retry-After", "30").body("".toResponseBody()).build()
        }).build()
        val t = CatalogTransport(client, 0, now = { clock }, sleep = {})
        val req = Request.Builder().url("https://graphql.anilist.co/").build()
        try { t.send(req); fail() } catch (e: CatalogBusy) { assertEquals(30, e.retryAfterSeconds) }
        clock += 10_000
        try { t.send(req); fail() } catch (e: CatalogBusy) { assertEquals(20, e.retryAfterSeconds) }
        assertEquals(1, calls)
        clock += 20_000
        try { t.send(req); fail() } catch (_: CatalogBusy) {}
        assertEquals(2, calls)
    }

    @Test fun backupRulesExcludeCatalogPrefs() {
        val res = java.io.File("src/main/res/xml")
        fun excluded(file: String, section: String): Boolean {
            val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(java.io.File(res, file))
            val nodes = doc.getElementsByTagName(section)
            if (nodes.length != 1) return false
            val ex = (nodes.item(0) as org.w3c.dom.Element).getElementsByTagName("exclude")
            return (0 until ex.length).any {
                val e = ex.item(it) as org.w3c.dom.Element
                e.getAttribute("domain") == "sharedpref" && e.getAttribute("path") == "catalog_prefs.xml"
            }
        }
        assertTrue(excluded("backup_rules.xml", "full-backup-content"))
        assertTrue(excluded("data_extraction_rules.xml", "cloud-backup"))
        assertTrue(excluded("data_extraction_rules.xml", "device-transfer"))
    }

    @Test fun cancellingTheCoroutineCancelsTheHttpCallAndFreesTheLock() = runBlocking {
        val started = java.util.concurrent.CountDownLatch(1)
        val sawCancel = java.util.concurrent.CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            if (chain.request().url.encodedPath == "/slow") {
                started.countDown()
                val end = System.currentTimeMillis() + 10_000
                while (!chain.call().isCanceled() && System.currentTimeMillis() < end) Thread.sleep(10)
                if (chain.call().isCanceled()) sawCancel.countDown()
                throw IOException("Canceled")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("ok".toResponseBody("text/plain".toMediaType())).build()
        }).build()
        val t = CatalogTransport(client, 0)
        val job = launch(kotlinx.coroutines.Dispatchers.Default) {
            t.send(Request.Builder().url("https://graphql.anilist.co/slow").build())
        }
        // Cancel only once the request is really in flight.
        assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue("the call was not cancelled", sawCancel.await(5, java.util.concurrent.TimeUnit.SECONDS))
        // The lock is free again: the next request goes through at once.
        assertEquals("ok", kotlinx.coroutines.withTimeout(5_000) { t.send(Request.Builder().url("https://graphql.anilist.co/fast").build()) })
    }
}
