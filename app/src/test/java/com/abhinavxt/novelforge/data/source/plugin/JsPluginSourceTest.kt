package com.abhinavxt.novelforge.data.source.plugin

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JsPluginSourceTest {

    private val script = """
        module.exports = {
          id: "t", name: "T", version: "1", site: "https://x.test",
          preferences: [{ key: "domain", type: "text", title: "Domain", default: "a.test" }],
          filters: { tags: [{ label: prefs.get("domain", "top"), value: "x" }] },
          browseNovels: function () { return []; },
          popularNovels: function () { return [{ name: "N", url: "https://" + prefs.get("domain") + "/n" }]; },
          searchNovels: function () { return []; },
          parseNovel: function () { return null; },
          parseChapter: function () { return ""; }
        };
    """.trimIndent()

    private fun source(store: PluginPrefStore): JsPluginSource {
        val file = File.createTempFile("plugin", ".js").apply { writeText(script); deleteOnExit() }
        val installed = InstalledPlugin("t", "T", "1", "https://x.test", "en", null, null)
        return JsPluginSource(installed, file, { PluginResponse(200, it.url, "", emptyMap()) }, store)
    }

    /** The host of the novel URL the plugin returned (it is encoded in the novel id). */
    private fun host(source: JsPluginSource): String {
        val id = runBlocking { source.getPopular(1) }.single().id
        return source.novelUrlFromId(id)
    }

    @Test
    fun `reload picks up a changed setting and refreshes filters`() {
        val store = MemoryPluginPrefStore()
        val source = source(store)
        assertEquals("https://a.test/n", host(source))
        assertEquals("top", source.filters.tags.single().label)

        store.put("domain", "b.test")
        // Calls read prefs live, but top-level code and cached filters are stale until reload().
        assertEquals("top", source.filters.tags.single().label)
        source.reload()
        assertEquals("https://b.test/n", host(source))
        assertEquals("b.test", source.filters.tags.single().label)
    }

    @Test
    fun `reload is safe with concurrent calls`() {
        val source = source(MemoryPluginPrefStore())
        val pool = Executors.newFixedThreadPool(8)
        val jobs = (1..40).map { i ->
            pool.submit<Boolean> {
                if (i % 5 == 0) source.reload()
                source.filters.tags.isNotEmpty() && source.canBrowse
            }
        }
        assertTrue(jobs.all { it.get() })
        pool.shutdown()
    }

    @Test
    fun `preferences expose declared settings over the store`() {
        val prefs = source(MemoryPluginPrefStore()).preferences()
        assertNotNull(prefs)
        prefs!!
        assertEquals("a.test", prefs.getString("domain"))
        assertTrue(prefs.set("domain", "c.test"))
        assertEquals("c.test", prefs.getString("domain"))
        assertTrue(!prefs.set("domain", true))
        prefs.reset("domain")
        assertEquals("a.test", prefs.getString("domain"))
        assertNull(prefs.get("missing"))
    }

    private fun scriptSource(body: String): JsPluginSource {
        val js = """
            module.exports = {
              id: "t", name: "T", version: "1", site: "https://x.test",
              popularNovels: function () { return []; }, searchNovels: function () { return []; },
              parseChapter: function () { return ""; },
              $body
            };
        """.trimIndent()
        val file = File.createTempFile("plugin", ".js").apply { writeText(js); deleteOnExit() }
        val installed = InstalledPlugin("t", "T", "1", "https://x.test", "en", null, null)
        return JsPluginSource(installed, file, { PluginResponse(200, it.url, "", emptyMap()) }, null)
    }

    private fun genresOf(expr: String?): List<String> {
        val field = expr?.let { "genres: $it," } ?: ""
        val s = scriptSource("parseNovel: function () { return { name: 'N', $field chapters: [] }; }")
        return runBlocking { s.getNovelDetails("https://x.test/n") }!!.genres
    }

    @Test
    fun `genres are read trimmed and capped`() {
        assertEquals(listOf("Fantasy", "Action"), genresOf("[' Fantasy ', '', '  ', 'Action']"))
        assertEquals(30, genresOf("(function () { var a = []; for (var i = 0; i < 40; i++) a.push('g' + i); return a; })()").size)
        assertEquals(listOf("ok"), genresOf("['ok', '" + "x".repeat(41) + "']"))
    }

    @Test
    fun `missing or garbage genres are ignored without failing the parse`() {
        assertEquals(emptyList<String>(), genresOf(null))
        assertEquals(emptyList<String>(), genresOf("'Fantasy'"))
        assertEquals(listOf("A"), genresOf("[1, null, {}, ['x'], 'A']"))
    }

    @Test
    fun `relatedNovels returns previews, null when absent, null when it throws`() {
        val present = scriptSource("parseNovel: function () { return null; }, relatedNovels: function (u) { return [{ name: 'R', url: 'https://x.test/r' }]; }")
        assertEquals("R", runBlocking { present.related("https://x.test/n") }!!.single().title)

        val absent = scriptSource("parseNovel: function () { return null; }")
        assertNull(runBlocking { absent.related("https://x.test/n") })

        val throwing = scriptSource("parseNovel: function () { return null; }, relatedNovels: function () { throw new Error('boom'); }")
        assertNull(runBlocking { throwing.related("https://x.test/n") })
    }

    @Test
    fun `relatedNovels is capped at 50`() {
        val many = scriptSource("parseNovel: function () { return null; }, relatedNovels: function () { var a = []; for (var i = 0; i < 80; i++) a.push({ name: 'R' + i, url: 'https://x.test/r' + i }); return a; }")
        assertEquals(50, runBlocking { many.related("https://x.test/n") }!!.size)
    }
}
