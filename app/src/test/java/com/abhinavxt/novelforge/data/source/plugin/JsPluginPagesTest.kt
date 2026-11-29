package com.abhinavxt.novelforge.data.source.plugin

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JsPluginPagesTest {

    private fun source(type: String?, parseChapter: String, chapters: String = "[]"): JsPluginSource {
        val script = """
            module.exports = {
              id: "m", name: "M", version: "1", site: "https://x.test", api: 3,
              ${if (type != null) "contentType: \"$type\"," else ""}
              popularNovels: function () { return []; },
              searchNovels: function () { return []; },
              parseNovel: function () { return { name: "T", chapters: $chapters }; },
              parseChapter: function (url) { $parseChapter }
            };
        """.trimIndent()
        val file = File.createTempFile("plugin", ".js").apply { writeText(script); deleteOnExit() }
        val installed = InstalledPlugin("m", "M", "1", "https://x.test", "en", null, null)
        return JsPluginSource(installed, file, { PluginResponse(200, it.url, "", emptyMap()) })
    }

    private fun pages(js: String) = runBlocking { source("manga", js).getChapterPages("https://x.test/c/1") }

    @Test
    fun `contentType follows the plugin`() {
        assertEquals("MANGA", runBlocking { source("manga", "return '';").getNovelDetails("u") }!!.contentType)
        assertEquals("NOVEL", runBlocking { source("novel", "return '';").getNovelDetails("u") }!!.contentType)
        assertEquals("NOVEL", runBlocking { source(null, "return '';").getNovelDetails("u") }!!.contentType)
    }

    @Test
    fun `comic chapters are numbered by position, novel chapters keep the source number`() {
        val chapters = "[{ name: 'a', url: 'https://x.test/a', number: 423 }, { name: 'b', url: 'https://x.test/b', number: 552 }]"
        fun numbers(type: String) = runBlocking { source(type, "return '';", chapters).getNovelDetails("u") }!!.chapters.map { it.number }
        assertEquals(listOf(1, 2), numbers("manga"))
        assertEquals(listOf(423, 552), numbers("novel"))
    }

    @Test
    fun `strings and objects merge headers per page`() {
        val p = pages(
            """return { headers: { Referer: "https://x.test/", A: "1" },
              pages: ["https://i.test/1.jpg", { url: "https://i.test/2.jpg", headers: { A: "2", B: 3 } }] };"""
        )!!
        assertEquals(mapOf("Referer" to "https://x.test/", "A" to "1"), p[0].headers)
        assertEquals("https://i.test/2.jpg", p[1].url)
        assertEquals(mapOf("Referer" to "https://x.test/", "A" to "2", "B" to "3"), p[1].headers)
    }

    @Test
    fun `relative urls resolve and non-http urls are dropped`() {
        val p = pages(
            """return { pages: ["/img/1.jpg", "//cdn.test/2.jpg", "file:///sdcard/a.jpg",
              "data:image/png;base64,AAAA", "content://x/y", { url: "ftp://h/z.jpg" }, { nope: 1 }, 5] };"""
        )!!
        assertEquals(listOf("https://x.test/img/1.jpg", "https://cdn.test/2.jpg"), p.map { it.url })
    }

    @Test
    fun `page count is capped`() {
        val p = pages("""var a = []; for (var i = 0; i < 1500; i++) a.push("https://i.test/" + i + ".jpg"); return { pages: a };""")!!
        assertEquals(1000, p.size)
        assertEquals("https://i.test/999.jpg", p.last().url)
    }

    @Test
    fun `a plain string result is not pages`() {
        assertNull(pages("return '<p>text</p>';"))
        assertNull(pages("return { pages: [] };"))
    }

    @Test
    fun `novel chapter content is unchanged`() {
        val text = runBlocking { source("novel", "return '<p>Hello</p>';").getChapterContent("u") }
        assertEquals("Hello", text?.trim())
    }
}
