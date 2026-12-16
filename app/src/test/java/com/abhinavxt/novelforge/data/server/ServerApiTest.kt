package com.abhinavxt.novelforge.data.server

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

private fun fixture(name: String): String =
    ServerApiTest::class.java.getResourceAsStream("/server/$name")!!.bufferedReader().use { it.readText() }

/** Routes requests to canned responses; records every request. */
private class FakeServer(val route: (Request) -> Pair<Int, String>?) : Interceptor {
    val requests = mutableListOf<Request>()
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        requests += req
        val (code, body) = route(req) ?: (404 to "")
        return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }
    fun client(): OkHttpClient = OkHttpClient.Builder().addInterceptor(this).build()
}

class ServerApiTest {

    private val base = "https://comics.example.org"

    private fun komga(server: FakeServer, user: String = "", secret: String? = "s3cret") =
        KomgaApi(base, "srv-komga-1", "My Komga", user, { secret }, server.client())

    private fun kavita(server: FakeServer, secret: String? = "key") =
        KavitaApi(base, "srv-kavita-1", "My Kavita", { secret }, server.client())

    private fun komgaServer() = FakeServer { r ->
        val p = r.url.encodedPath
        when {
            p == "/api/v1/libraries" -> 200 to fixture("komga_libraries.json")
            p == "/api/v1/series" -> 200 to fixture("komga_series_page.json")
            p == "/api/v1/series/S1" -> 200 to fixture("komga_series_one.json")
            p == "/api/v1/series/S1/books" -> 200 to fixture("komga_books.json")
            p == "/api/v1/books/B1/pages" -> 200 to fixture("komga_pages.json")
            else -> null
        }
    }

    // ----- Komga -----

    @Test fun komgaBrowseParsesAndPaginates() {
        val s = komgaServer()
        val list = komga(s).browse(3, "LIB1", SORT_TITLE)
        assertEquals(2, list.size)
        assertEquals("srv-komga-1_S1", list[0].id)
        assertEquals("Sample Series", list[0].title)
        assertEquals("Wren Writer", list[0].author)
        assertEquals("$base/api/v1/series/S1/thumbnail", list[0].coverUrl)
        assertEquals("A synthetic story.", list[0].description)
        assertEquals("Second", list[1].title) // empty metadata title falls back to name
        assertEquals("Books summary.", list[1].description)
        val url = s.requests.last().url
        assertEquals("2", url.queryParameter("page")) // 1-based UI page -> 0-based
        assertEquals("30", url.queryParameter("size"))
        assertEquals("LIB1", url.queryParameter("library_id"))
        assertEquals("metadata.titleSort,asc", url.queryParameter("sort"))
    }

    @Test fun komgaPreviewCarriesStatusCountAndGenres() {
        val list = komga(komgaServer()).browse(1, "LIB1", SORT_TITLE)
        assertEquals("ENDED", list[0].status)
        assertEquals(12, list[0].chapterCount)
        assertEquals(listOf("Action", "Fantasy"), list[0].genres)
        assertEquals("ONGOING", list[1].status)
        assertEquals(null, list[1].chapterCount)
        assertEquals(emptyList<String>(), list[1].genres)
    }

    @Test fun komgaSearchSendsQuery() {
        val s = komgaServer()
        komga(s).search("one piece")
        assertEquals("one piece", s.requests.last().url.queryParameter("search"))
    }

    @Test fun komgaDetailsFiltersNonComicBooks() {
        val n = komga(komgaServer()).details("$base/api/v1/series/S1", "srv-komga-1_S1")
        assertEquals("Completed", n.status)
        assertEquals("MANGA", n.contentType)
        assertEquals(listOf("Chapter 1", "Chapter 12.5"), n.chapters.map { it.title })
        assertEquals(listOf(1, 2), n.chapters.map { it.number })
        assertEquals("srv-komga-1_S1_B1", n.chapters[0].id)
        assertEquals("$base/api/v1/books/B1", n.chapters[0].url)
        assertTrue(n.description.contains("1 EPUB/PDF book is not shown"))
    }

    @Test fun komgaMapsNumberAndDate() {
        val n = komga(komgaServer()).details("$base/api/v1/series/S1", "srv-komga-1_S1")
        assertEquals(listOf(1.0, 12.5), n.chapters.map { it.chapterNumber })
        assertEquals(1646352000000L, n.chapters[0].uploadDate) // releaseDate wins: 2022-03-04 UTC
        assertEquals(1683021600000L, n.chapters[1].uploadDate) // falls back to created
    }

    @Test fun komgaPagesSortedWithAuthHeaders() {
        val pages = komga(komgaServer(), user = "bob").pages("$base/api/v1/books/B1")
        assertEquals(3, pages.size)
        assertEquals("$base/api/v1/books/B1/pages/1", pages[0].url)
        assertTrue(pages[0].headers["Authorization"]!!.startsWith("Basic "))
    }

    @Test fun komgaAuthModes() {
        assertEquals(mapOf("X-API-Key" to "k"), komga(komgaServer(), "", "k").authHeaders())
        val basic = komga(komgaServer(), "bob", "pw").authHeaders()["Authorization"]
        assertEquals("Basic Ym9iOnB3", basic)
    }

    @Test fun komgaSendsAuthHeaderOnRequests() {
        val s = komgaServer()
        komga(s, "", "k").libraries()
        assertEquals("k", s.requests.last().header("X-API-Key"))
    }

    @Test fun komgaLibraries() {
        assertEquals(listOf("Manga", "Comics"), komga(komgaServer()).libraries().map { it.name })
    }

    // ----- Error mapping -----

    private fun reasonOf(code: Int, body: String = ""): ServerException.Reason {
        val s = FakeServer { code to body }
        try {
            komga(s).libraries()
        } catch (e: ServerException) {
            return e.reason
        }
        fail("expected ServerException")
        throw AssertionError()
    }

    @Test fun errorMapping() {
        assertEquals(ServerException.Reason.UNAUTHORIZED, reasonOf(401))
        assertEquals(ServerException.Reason.UNAUTHORIZED, reasonOf(403))
        assertEquals(ServerException.Reason.NOT_FOUND, reasonOf(404))
        assertEquals(ServerException.Reason.SERVER_ERROR, reasonOf(503))
        assertEquals(ServerException.Reason.BAD_RESPONSE, reasonOf(302))
        assertEquals(ServerException.Reason.BAD_RESPONSE, reasonOf(200, "<html>not json</html>"))
        assertEquals(ServerException.Reason.BAD_RESPONSE, reasonOf(200, "{\"a\":1}")) // wrong shape
    }

    @Test fun networkFailureIsMappedWithoutLeakingSecret() {
        val client = OkHttpClient.Builder().addInterceptor { throw IOException("boom") }.build()
        try {
            KomgaApi(base, "id", "n", "", { "topsecret" }, client).libraries()
            fail()
        } catch (e: ServerException) {
            assertEquals(ServerException.Reason.NETWORK, e.reason)
            assertTrue(!e.message!!.contains("topsecret"))
        }
    }

    @Test fun missingSecretIsUnauthorized() {
        try {
            komga(komgaServer(), secret = null).libraries()
            fail()
        } catch (e: ServerException) {
            assertEquals(ServerException.Reason.UNAUTHORIZED, e.reason)
        }
    }

    // ----- Kavita -----

    private var tokenCounter = 0

    private fun kavitaServer(rejectFirstAuthed: Boolean = false): FakeServer {
        var rejected = false
        return FakeServer { r ->
            val p = r.url.encodedPath
            if (p == "/api/Plugin/authenticate") {
                tokenCounter++
                return@FakeServer 200 to fixture("kavita_auth.json").replace("jwt-one", "jwt-$tokenCounter")
            }
            if (rejectFirstAuthed && !rejected) { rejected = true; return@FakeServer 401 to "" }
            when (p) {
                "/api/Library/libraries" -> 200 to fixture("kavita_libraries.json")
                "/api/Series/all-v2" -> 200 to fixture("kavita_all.json")
                "/api/Search/search" -> 200 to fixture("kavita_search.json")
                "/api/Series/10" -> 200 to fixture("kavita_series.json")
                "/api/Series/metadata" -> 200 to fixture("kavita_metadata.json")
                "/api/Series/volumes" -> 200 to fixture("kavita_volumes.json")
                "/api/Reader/chapter-info" -> 200 to fixture("kavita_chapter_info.json")
                else -> null
            }
        }
    }

    @Test fun kavitaAuthenticatesOnceAndSendsBearer() {
        val s = kavitaServer()
        val api = kavita(s)
        api.libraries()
        api.libraries()
        assertEquals(1, s.requests.count { it.url.encodedPath == "/api/Plugin/authenticate" })
        val auth = s.requests.first()
        assertEquals("key", auth.url.queryParameter("apiKey"))
        assertEquals("POST", auth.method)
        assertEquals("Bearer jwt-1", s.requests.last().header("Authorization"))
    }

    @Test fun kavitaReauthenticatesOnceOn401() {
        val s = kavitaServer(rejectFirstAuthed = true)
        val libs = kavita(s).libraries()
        assertEquals(2, libs.size)
        assertEquals(2, s.requests.count { it.url.encodedPath == "/api/Plugin/authenticate" })
        assertEquals("Bearer jwt-2", s.requests.last().header("Authorization"))
    }

    @Test fun kavitaPersistent401Fails() {
        val s = FakeServer { r ->
            if (r.url.encodedPath == "/api/Plugin/authenticate") 200 to fixture("kavita_auth.json") else 401 to ""
        }
        try {
            kavita(s).libraries()
            fail()
        } catch (e: ServerException) {
            assertEquals(ServerException.Reason.UNAUTHORIZED, e.reason)
        }
        assertEquals(4, s.requests.size) // auth, call, re-auth, call: no endless loop
    }

    @Test fun kavitaBadApiKey() {
        val s = FakeServer { 401 to "" }
        try {
            kavita(s).libraries()
            fail()
        } catch (e: ServerException) {
            assertEquals(ServerException.Reason.UNAUTHORIZED, e.reason)
        }
    }

    @Test fun kavitaBrowseBodyAndPaging() {
        val s = kavitaServer()
        val list = kavita(s).browse(2, "1", SORT_RECENT)
        assertEquals(listOf("Alpha", "Beta"), list.map { it.title })
        assertEquals("srv-kavita-1_10", list[0].id)
        val req = s.requests.last()
        assertEquals("2", req.url.queryParameter("PageNumber"))
        assertEquals("30", req.url.queryParameter("PageSize"))
        assertEquals("POST", req.method)
        val buf = okio.Buffer().also { req.body!!.writeTo(it) }.readUtf8()
        assertTrue(buf.contains("\"value\":\"1\""))
        assertTrue(buf.contains("\"sortField\":4"))
    }

    @Test fun kavitaSearch() {
        val list = kavita(kavitaServer()).search("alp")
        assertEquals(1, list.size)
        assertEquals("srv-kavita-1_10", list[0].id)
        assertEquals("$base/api/Image/series-cover?seriesId=10", list[0].coverUrl)
        assertTrue(!list[0].coverUrl!!.contains("apiKey"))
    }

    @Test fun kavitaDetailsFlattensVolumes() {
        val n = kavita(kavitaServer()).details("$base/api/Series/10", "srv-kavita-1_10")
        assertEquals("Ada Author", n.author)
        assertEquals("Completed", n.status)
        assertEquals(listOf("Chapter 1", "The Second", "Vol. 2"), n.chapters.map { it.title })
        assertEquals("srv-kavita-1_10_100", n.chapters[0].id)
        assertEquals("$base/api/Reader/chapter-info?chapterId=100", n.chapters[0].url)
        assertTrue(n.description.contains("1 EPUB/PDF file is not shown"))
        assertTrue(n.chapters.none { it.url.contains("apiKey") })
    }

    @Test fun kavitaMapsNumberAndDateIgnoringSentinels() {
        val n = kavita(kavitaServer()).details("$base/api/Series/10", "srv-kavita-1_10")
        assertEquals(listOf(1.0, 2.0, null), n.chapters.map { it.chapterNumber })
        assertEquals(1622505600000L, n.chapters[0].uploadDate) // releaseDate 2021-06-01
        assertEquals(1704153600000L, n.chapters[1].uploadDate) // year-1 sentinel -> created
        assertEquals(null, n.chapters[2].uploadDate) // sentinel, no created
    }

    @Test fun parseHelpersRejectSentinels() {
        assertEquals(null, parseChapterNumber("-100000"))
        assertEquals(null, parseChapterNumber("0"))
        assertEquals(1.5, parseChapterNumber(" 1.5 "))
        assertEquals(null, parseServerDate("0001-01-01T00:00:00"))
        assertEquals(null, parseServerDate("garbage"))
    }

    @Test fun kavitaPagesUseZeroBasedImageUrlsWithBearer() {
        val pages = kavita(kavitaServer()).pages("$base/api/Reader/chapter-info?chapterId=100")!!
        assertEquals(3, pages.size)
        assertEquals("$base/api/Reader/image?chapterId=100&page=0", pages[0].url)
        assertEquals("Bearer jwt-1", pages[0].headers["Authorization"])
        assertTrue(pages.none { it.url.contains("apiKey") })
    }

    @Test fun redirectIsNotFollowedByDefaultClient() {
        assertTrue(!ServerApi.defaultClient.followRedirects)
        assertTrue(!ServerApi.defaultClient.followSslRedirects)
    }

    @Test fun codecRoundTrip() {
        val cfg = ServerConfig("srv-komga-abc", ServerKind.KOMGA, "K", base)
        val src = ServerSource(cfg, komga(komgaServer()))
        assertEquals("$base/api/v1/series/S1", src.novelUrlFromId("srv-komga-abc_S1"))
        assertEquals("", src.novelUrlFromId("other_S1"))
        com.abhinavxt.novelforge.data.source.SourceManager.registerSource(src)
        try {
            assertEquals(
                "$base/api/v1/series/S1",
                com.abhinavxt.novelforge.data.source.SourceManager.constructNovelUrl("srv-komga-abc_S1"),
            )
        } finally {
            com.abhinavxt.novelforge.data.source.SourceManager.unregisterSource(cfg.id)
        }
    }
}
