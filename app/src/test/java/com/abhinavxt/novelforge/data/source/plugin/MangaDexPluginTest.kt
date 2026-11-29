package com.abhinavxt.novelforge.data.source.plugin

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Runs the real MangaDex plugin script under Rhino against recorded API responses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MangaDexPluginTest {

    private val dir = "plugins/mangadex/"
    private fun res(name: String) = javaClass.classLoader!!.getResource(dir + name)!!.readText()

    private val seen = mutableListOf<PluginRequest>()
    private var feedJson = res("feed.json")

    private val http = PluginHttp { req ->
        seen += req
        val path = req.url.substringAfter("api.mangadex.org").substringBefore("?")
        val body = when {
            path == "/manga" -> res("search.json")
            path.endsWith("/feed") -> feedJson
            path.startsWith("/manga/") -> res("manga.json")
            path.startsWith("/at-home/server/") -> res("athome.json")
            else -> return@PluginHttp PluginResponse(404, req.url, "", emptyMap())
        }
        PluginResponse(200, req.url, body, emptyMap())
    }

    private val store = MemoryPluginPrefStore()

    private fun source(): JsPluginSource {
        val file = File.createTempFile("mangadex", ".js").apply { writeText(res("mangadex.js")); deleteOnExit() }
        val installed = InstalledPlugin("mangadex", "MangaDex", "1.0.0", "https://mangadex.org", "en", null, null)
        return JsPluginSource(installed, file, http, store)
    }

    private val chapterUrl = "https://mangadex.org/chapter/3c652754-fbf7-4465-be54-f61e50eadc5a"
    private val urls get() = seen.map { it.url }

    @Test
    fun `loads as an API 3 manga plugin`() {
        val s = source()
        val d = runBlocking { s.getNovelDetails("https://mangadex.org/title/77bee52c-d2d6-44ad-a33a-1734c1fe696a") }
        assertEquals("MANGA", d!!.contentType)
    }

    @Test
    fun `search returns results with covers and the plugin user agent`() {
        val r = runBlocking { source().search("anything") }
        assertEquals(3, r.size)
        assertTrue(r.all { it.title.isNotBlank() && it.id.isNotBlank() })
        assertTrue(r.any { it.coverUrl?.startsWith("https://uploads.mangadex.org/covers/") == true })
        assertEquals("NovelForge", seen.first().headers["User-Agent"])
    }

    @Test
    fun `details have title author and readable chapters only`() {
        // Add an external-URL chapter and a zero-page one to the recorded feed.
        val feed = JSONObject(feedJson)
        val data = feed.getJSONArray("data")
        for ((id, extra) in listOf("ext" to "externalUrl", "empty" to "pages")) {
            val c = JSONObject(data.getJSONObject(0).toString()).put("id", id)
            val a = c.getJSONObject("attributes")
            if (extra == "pages") a.put("pages", 0) else a.put("externalUrl", "https://elsewhere.test/x")
            data.put(c)
        }
        feedJson = feed.toString()

        val d = runBlocking { source().getNovelDetails("https://mangadex.org/title/77bee52c-d2d6-44ad-a33a-1734c1fe696a") }!!
        assertTrue(d.title.isNotBlank())
        assertTrue(d.author.isNotBlank())
        assertEquals(5, d.chapters.size)
        assertFalse(d.chapters.any { it.url.endsWith("/ext") || it.url.endsWith("/empty") })
        assertTrue(d.chapters.first().title.contains("Ch. 1"))
    }

    @Test
    fun `chapter pages are full quality by default and data saver on request`() {
        val full = runBlocking { source().getChapterPages(chapterUrl) }!!
        assertEquals(37, full.size)
        assertTrue(full.all { it.url.contains("mangadex.network/data/") })
        assertEquals("NovelForge", full[0].headers["User-Agent"])

        store.put("dataSaver", true)
        val saver = runBlocking { source().getChapterPages(chapterUrl) }!!
        assertEquals(37, saver.size)
        assertTrue(saver.all { it.url.contains("/data-saver/") })
    }

    @Test
    fun `adult ratings are only requested when their settings are on`() {
        runBlocking { source().search("x") }
        var u = urls.last()
        assertTrue(u.contains("contentRating%5B%5D=safe") && u.contains("contentRating%5B%5D=suggestive"))
        assertFalse(u.contains("erotica") || u.contains("pornographic"))

        store.put("allowErotica", true)
        runBlocking { source().search("x") }
        u = urls.last()
        assertTrue(u.contains("erotica"))
        assertFalse(u.contains("pornographic"))

        store.put("allowPornographic", true)
        runBlocking { source().search("x") }
        assertTrue(urls.last().contains("pornographic"))
        assertNotNull(seen.last().headers["User-Agent"])
    }
}
