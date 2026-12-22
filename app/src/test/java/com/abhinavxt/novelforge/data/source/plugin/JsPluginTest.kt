package com.abhinavxt.novelforge.data.source.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException

class JsPluginTest {

    private val pages = mapOf(
        "https://novels.example.com/popular?page=1" to """
            <div class="novel-item"><a href="/novel/one"><img src="/c/1.jpg"></a><h3>One</h3></div>
            <div class="novel-item"><a href="/novel/two"><img src="/c/2.jpg"></a><h3>Two</h3></div>
        """,
        "https://novels.example.com/search?q=dragon%20king&page=1" to """
            <div class="novel-item"><a href="/novel/dk"></a><h3>Dragon King</h3></div>
        """,
        "https://novels.example.com/novel/one" to """
            <h1 class="title">One</h1><div class="author">A. Writer</div>
            <div class="summary">A story.</div><div class="status">Ongoing</div>
            <ul class="chapters"><li><a href="/novel/one/1">Ch 1</a></li><li><a href="/novel/one/2">Ch 2</a></li></ul>
        """,
        "https://novels.example.com/novel/one/1" to """
            <div id="chapter-content"><p>First.</p><div class="ads">BUY</div><p>Second.</p></div>
        """,
    )

    private val requests = mutableListOf<PluginRequest>()

    private val http = PluginHttp { req ->
        requests += req
        val body = pages[req.url] ?: return@PluginHttp PluginResponse(404, req.url, "nope", emptyMap())
        PluginResponse(200, req.url, body, mapOf("content-type" to "text/html"))
    }

    private fun exampleScript(): String {
        // Unit tests run with the module directory as the working directory.
        val file = listOf(File("../docs/plugins/example-plugin.js"), File("docs/plugins/example-plugin.js"))
            .first { it.exists() }
        return file.readText()
    }

    @Test
    fun `example plugin loads and reports its metadata`() {
        val plugin = JsPlugin.load(exampleScript(), "example.js", http)
        assertEquals("example-novels", plugin.info.id)
        assertEquals("1.0.0", plugin.info.version)
        assertEquals("https://novels.example.com", plugin.info.site)
    }

    @Test
    fun `example plugin lists, searches, parses novels and chapters`() {
        val plugin = JsPlugin.load(exampleScript(), "example.js", http)

        @Suppress("UNCHECKED_CAST")
        val popular = plugin.call("popularNovels", 1) as List<Map<String, Any?>>
        assertEquals(listOf("One", "Two"), popular.map { it["name"] })
        assertEquals("/novel/one", popular[0]["path"])
        assertEquals("https://novels.example.com/c/1.jpg", popular[0]["cover"])

        @Suppress("UNCHECKED_CAST")
        val found = plugin.call("searchNovels", "dragon king", 1) as List<Map<String, Any?>>
        assertEquals("Dragon King", found.single()["name"])

        @Suppress("UNCHECKED_CAST")
        val novel = plugin.call("parseNovel", "https://novels.example.com/novel/one") as Map<String, Any?>
        assertEquals("A. Writer", novel["author"])
        assertEquals("Ongoing", novel["status"])
        @Suppress("UNCHECKED_CAST")
        val chapters = novel["chapters"] as List<Map<String, Any?>>
        assertEquals("https://novels.example.com/novel/one/2", chapters[1]["url"])

        val html = plugin.call("parseChapter", "https://novels.example.com/novel/one/1") as String
        assertTrue(html.contains("First.") && html.contains("Second."))
        assertTrue("ads should be removed", !html.contains("BUY"))
    }

    @Test
    fun `errors thrown by the plugin surface as PluginException`() {
        val plugin = JsPlugin.load(exampleScript(), "example.js", http)
        try {
            plugin.call("parseChapter", "https://novels.example.com/missing")
            fail("expected PluginException")
        } catch (e: PluginException) {
            assertTrue(e.message!!, e.message!!.contains("HTTP 404"))
        }
    }

    @Test
    fun `missing exports are rejected at load time`() {
        val script = """module.exports = { id: "x", name: "X", version: "1", site: "https://x.test",
            popularNovels: function () { return []; } };"""
        try {
            JsPlugin.load(script, "bad.js", http)
            fail("expected PluginException")
        } catch (e: PluginException) {
            assertTrue(e.message!!, e.message!!.contains("searchNovels"))
        }
    }

    @Test
    fun `java is unreachable from plugins`() {
        val plugin = JsPlugin.load(
            minimal("""
                return [typeof Packages, typeof java, typeof JavaImporter, typeof getClass];
            """),
            "probe.js", http,
        )
        assertEquals(listOf("undefined", "undefined", "undefined", "undefined"), plugin.call("popularNovels", 1))
    }

    @Test
    fun `infinite loops time out and cannot be caught by the plugin`() {
        val plugin = JsPlugin.load(
            minimal("try { while (true) {} } catch (e) { return 'swallowed'; }"),
            "loop.js", http, callTimeoutMs = 300,
        )
        val start = System.currentTimeMillis()
        try {
            plugin.call("popularNovels", 1)
            fail("expected timeout")
        } catch (e: PluginException) {
            assertTrue(e.message!!, e.message!!.contains("timed out"))
        }
        assertTrue(System.currentTimeMillis() - start < 5_000)
    }

    @Test
    fun `interrupting the thread cancels a running script`() {
        val plugin = JsPlugin.load(minimal("while (true) {}"), "spin.js", http)
        var thrown: Throwable? = null
        val t = Thread {
            try {
                plugin.call("popularNovels", 1)
            } catch (e: Throwable) {
                thrown = e
            }
        }
        t.start()
        Thread.sleep(200)
        t.interrupt()
        t.join(5_000)
        assertTrue("script kept running after interrupt", !t.isAlive)
        assertTrue("got $thrown", thrown is InterruptedException)
    }

    @Test
    fun `fetch sends method, headers and form bodies and rejects non-http urls`() {
        val plugin = JsPlugin.load(
            minimal("""
                var r = fetch("https://novels.example.com/novel/one",
                    { method: "POST", headers: { "X-Test": "1" }, body: { q: "a b", n: 2 } });
                var blocked;
                try { fetch("file:///etc/passwd"); blocked = "no"; } catch (e) { blocked = "yes"; }
                return [r.status, r.ok, r.headers.get("Content-Type"), blocked];
            """),
            "fetch.js", http,
        )
        assertEquals(listOf(200.0, true, "text/html", "yes"), plugin.call("popularNovels", 1))
        val req = requests.single()
        assertEquals("POST", req.method)
        assertEquals("1", req.headers["X-Test"])
        assertEquals("application/x-www-form-urlencoded", req.headers["Content-Type"])
        assertEquals("q=a%20b&n=2", req.body)
    }

    @Test
    fun `network errors are catchable js errors`() {
        val failing = PluginHttp { throw IOException("boom") }
        val plugin = JsPlugin.load(
            minimal("try { fetch('https://x.test'); return 'no'; } catch (e) { return e.name + ': ' + e.message; }"),
            "net.js", failing,
        )
        assertEquals("NetworkError: fetch https://x.test: boom", plugin.call("popularNovels", 1))
    }

    @Test
    fun `missing html elements come back as null`() {
        val plugin = JsPlugin.load(
            minimal("return parseHtml('<p>x</p>').selectFirst('.nope');"),
            "null.js", http,
        )
        assertNull(plugin.call("popularNovels", 1))
    }

    @Test
    fun `es6 syntax promised in PLUGINS md works`() {
        val plugin = JsPlugin.load(
            minimal("""
                const xs = [1, 2, 3];
                let doubled = xs.map(x => x * 2);
                return `${'$'}{doubled.join(",")}|${'$'}{parseHtml("<a href='/p'>l</a>", "https://s.test/").selectFirst("a").absUrl("href")}`;
            """),
            "es6.js", http,
        )
        assertEquals("2,4,6|https://s.test/p", plugin.call("popularNovels", 1))
    }

    @Test
    fun `aesGcmDecrypt decrypts what javax crypto encrypted`() {
        val key = "0123456789abcdef0123456789abcdef"
        val iv = ByteArray(12) { it.toByte() }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key.toByteArray(), "AES"),
            javax.crypto.spec.GCMParameterSpec(128, iv),
        )
        val sealed = cipher.doFinal("第一章 ✓".toByteArray())
        val ct = sealed.copyOfRange(0, sealed.size - 16)
        val tag = sealed.copyOfRange(sealed.size - 16, sealed.size)
        val b64 = java.util.Base64.getEncoder()
        val plugin = JsPlugin.load(
            minimal("""
                var ok = aesGcmDecrypt("$key", "${b64.encodeToString(iv)}", "${b64.encodeToString(tag)}", "${b64.encodeToString(ct)}");
                var bad;
                try { aesGcmDecrypt("$key", "${b64.encodeToString(iv)}", "${b64.encodeToString(ByteArray(16))}", "${b64.encodeToString(ct)}"); bad = "no"; }
                catch (e) { bad = "threw"; }
                return [ok, bad];
            """),
            "aes.js", http,
        )
        assertEquals(listOf("第一章 ✓", "threw"), plugin.call("popularNovels", 1))
    }

    @Test
    fun `replaceWith moves a node into another's place`() {
        val plugin = JsPlugin.load(
            minimal("""
                var doc = parseHtml('<section><picture><source><img src="a.png"></picture></section>');
                var pic = doc.selectFirst("picture");
                pic.replaceWith(pic.selectFirst("img"));
                return doc.selectFirst("section").html();
            """),
            "replace.js", http,
        )
        assertEquals("<img src=\"a.png\">", plugin.call("popularNovels", 1))
    }

    @Test
    fun `attr with a value sets the attribute`() {
        val plugin = JsPlugin.load(
            minimal("""
                var img = parseHtml('<img src="a.png">').selectFirst("img");
                img.attr("src", "https://x.test/a.png");
                return [img.attr("src"), img.outerHtml()];
            """),
            "attr.js", http,
        )
        assertEquals(listOf("https://x.test/a.png", "<img src=\"https://x.test/a.png\">"), plugin.call("popularNovels", 1))
    }

    @Test
    fun `bad selectors and bad request headers are catchable js errors`() {
        val badHeaders = PluginHttp { throw IllegalArgumentException("Unexpected char 0x00e9 in header value") }
        val plugin = JsPlugin.load(
            minimal("""
                var out = [];
                try { parseHtml('<p>x</p>').select('div['); out.push('no'); } catch (e) { out.push(e.name); }
                try { fetch('https://x.test', { headers: { Referer: 'é' } }); out.push('no'); } catch (e) { out.push(e.name); }
                return out;
            """),
            "errors.js", badHeaders,
        )
        assertEquals(listOf("SyntaxError", "TypeError"), plugin.call("popularNovels", 1))
    }

    @Test
    fun `results with heavily shared references fail fast instead of hanging`() {
        val plugin = JsPlugin.load(
            minimal("var a = {}; for (var i = 0; i < 40; i++) { a = { x: a, y: a }; } return a;"),
            "shared.js", http,
        )
        val start = System.currentTimeMillis()
        try {
            plugin.call("popularNovels", 1)
            fail("expected PluginException")
        } catch (e: PluginException) {
            assertTrue(e.message!!, e.message!!.contains("too large"))
        }
        assertTrue(System.currentTimeMillis() - start < 10_000)
    }

    @Test
    fun `static exports are captured at load time`() {
        val plugin = JsPlugin.load(
            """
            module.exports = {
              id: "t", name: "T", version: "1", site: "https://x.test",
              rateLimitMs: 250, stripCredits: false,
              filters: { tags: [{ label: "A", value: "a" }] },
              browseNovels: function () { return []; },
              popularNovels: function () { return []; },
              searchNovels: function () { return []; },
              parseNovel: function () { return null; },
              parseChapter: function () { return ""; }
            };
            """.trimIndent(),
            "caps.js", http,
        )
        val caps = plugin.capabilities
        assertTrue(caps.canBrowse)
        assertEquals(250L, caps.rateLimitMs)
        assertEquals(false, caps.stripCredits)
        assertEquals(listOf(mapOf("label" to "A", "value" to "a")), caps.filters?.get("tags"))
        assertEquals(PluginCapabilities(false, null, 0L, true), JsPlugin.load(minimal("return [];"), "m.js", http).capabilities)
    }

    private fun withExports(extra: String, top: String = "") = """
        $top
        module.exports = {
          id: "t", name: "T", version: "1", site: "https://x.test",
          $extra
          popularNovels: function (page) { return [{ name: String(prefs.get("domain", "fb")) }]; },
          searchNovels: function () { return []; },
          parseNovel: function () { return null; },
          parseChapter: function () { return ""; }
        };
    """.trimIndent()

    private fun popularName(plugin: JsPlugin): Any? =
        ((plugin.call("popularNovels", 1) as List<*>)[0] as Map<*, *>)["name"]

    @Test
    fun `preferences are parsed and invalid entries skipped`() {
        val logs = mutableListOf<String>()
        val plugin = JsPlugin.load(
            withExports(
                """
                preferences: [
                  { key: "domain", type: "text", title: "Domain", summary: "Mirror", default: "a.test" },
                  { key: "nsfw", type: "switch", title: "Adult", default: true },
                  { key: "quality", type: "select", title: "Quality", default: "hi",
                    options: [{ label: "Low", value: "lo" }, { label: "High", value: "hi" }] },
                  { type: "text", title: "no key" },
                  { key: "notype", title: "no type" },
                  { key: "weird", type: "slider", title: "unknown type" },
                  { key: "empty", type: "select", title: "no options" },
                  { key: "domain", type: "text", title: "dup" },
                  "garbage"
                ],
                """.trimIndent(),
            ),
            "p.js", http, log = { logs += it },
        )
        val prefs = plugin.capabilities.preferences
        assertEquals(listOf("domain", "nsfw", "quality"), prefs.map { it.key })
        assertEquals("a.test", prefs[0].default)
        assertEquals("Mirror", prefs[0].summary)
        assertEquals(true, prefs[1].default)
        assertEquals(PluginPrefType.SELECT, prefs[2].type)
        assertEquals(listOf(PluginPrefOption("Low", "lo"), PluginPrefOption("High", "hi")), prefs[2].options)
        assertEquals(6, logs.size)
    }

    @Test
    fun `prefs get order is stored then default then fallback then null`() {
        val store = MemoryPluginPrefStore()
        val declared = JsPlugin.load(
            withExports("""preferences: [{ key: "domain", type: "text", title: "D", default: "def.test" }],"""),
            "p.js", http, prefs = store,
        )
        assertEquals("def.test", popularName(declared))
        store.put("domain", "stored.test")
        assertEquals("stored.test", popularName(declared))

        val undeclared = JsPlugin.load(withExports(""), "p.js", http, prefs = MemoryPluginPrefStore())
        assertEquals("fb", popularName(undeclared))

        val noFallback = JsPlugin.load(
            withExports("").replace("""String(prefs.get("domain", "fb"))""", """prefs.get("domain") === null ? "isnull" : "x""""),
            "p.js", http,
        )
        assertEquals("isnull", popularName(noFallback))
    }

    @Test
    fun `prefs get works at top level with stored value or fallback`() {
        val top = """const BASE = prefs.get("domain", "https://fallback.test");"""
        val extra = """base: BASE,"""
        val store = MemoryPluginPrefStore()
        assertEquals("https://fallback.test", JsPlugin.load(withExports(extra, top), "p.js", http, prefs = store).export("base"))
        store.put("domain", "https://mirror.test")
        assertEquals("https://mirror.test", JsPlugin.load(withExports(extra, top), "p.js", http, prefs = store).export("base"))
    }

    @Test
    fun `prefs has no setter and returns booleans for switches`() {
        val store = MemoryPluginPrefStore().apply { put("nsfw", true) }
        val plugin = JsPlugin.load(
            withExports(
                """preferences: [{ key: "nsfw", type: "switch", title: "N", default: false }],
                   hasSet: typeof prefs.set, on: prefs.get("nsfw"),""",
            ),
            "p.js", http, prefs = store,
        )
        assertEquals("undefined", plugin.export("hasSet"))
        assertEquals(true, plugin.export("on"))
    }

    @Test
    fun `contentType defaults to novel and manga loads with api 3`() {
        assertEquals("novel", JsPlugin.load(withExports(""), "n.js", http).capabilities.contentType)
        assertEquals("novel", JsPlugin.load(withExports("contentType: \"novel\","), "n.js", http).capabilities.contentType)
        val manga = JsPlugin.load(withExports("api: 3, contentType: \"manga\","), "m.js", http)
        assertEquals("manga", manga.capabilities.contentType)
    }

    @Test
    fun `invalid contentType and manga without api 3 are refused`() {
        for (extra in listOf("contentType: \"comic\",", "contentType: 5,", "api: 3, contentType: \"Manga\",",
            "api: 2, contentType: \"manga\",", "contentType: \"manga\",")) {
            try {
                JsPlugin.load(withExports(extra), "bad.js", http)
                fail("expected PluginException for $extra")
            } catch (e: PluginException) {
                assertTrue(e.message!!, e.message!!.contains("contentType") || e.message!!.contains("api: 3"))
            }
        }
    }

    @Test
    fun `a plugin needing a newer api is refused`() {
        try {
            JsPlugin.load(withExports("api: 99,"), "new.js", http)
            fail("expected PluginException")
        } catch (e: PluginException) {
            assertTrue(e.message!!, e.message!!.contains("needs newer app"))
        }
        assertEquals(PLUGIN_API, JsPlugin.load(withExports("api: $PLUGIN_API,"), "ok.js", http).capabilities.api)
        assertEquals(PLUGIN_API_DEFAULT, JsPlugin.load(withExports(""), "none.js", http).capabilities.api)
    }

    @Test
    fun `a bundled plugin without the new exports still loads`() {
        val file = listOf(File("src/main/assets/plugins/royalroad.js"), File("app/src/main/assets/plugins/royalroad.js"))
            .first { it.exists() }
        val plugin = JsPlugin.load(file.readText(), file.name, http)
        assertEquals("royalroad", plugin.info.id)
        assertEquals(PLUGIN_API_DEFAULT, plugin.capabilities.api)
        assertTrue(plugin.capabilities.preferences.isEmpty())
    }

    private fun minimal(popularBody: String) = """
        module.exports = {
          id: "t", name: "T", version: "1", site: "https://x.test",
          popularNovels: function (page) { $popularBody },
          searchNovels: function () { return []; },
          parseNovel: function () { return null; },
          parseChapter: function () { return ""; }
        };
    """.trimIndent()

    @Test
    fun `invalid api value is logged and defaults`() {
        val logs = mutableListOf<String>()
        val plugin = JsPlugin.load(withExports("api: -3,"), "bad.js", http, log = { logs += it })
        assertEquals(PLUGIN_API_DEFAULT, plugin.capabilities.api)
        assertEquals(1, logs.size)
    }

    @Test
    fun `browserFetch export is read and defaults to false`() {
        val on = JsPlugin.load(withExports("browserFetch: true,"), "b.js", http)
        assertTrue(on.capabilities.browserFetch)
        assertEquals(false, JsPlugin.load(withExports(""), "b.js", http).capabilities.browserFetch)
        assertEquals(false, JsPlugin.load(withExports("browserFetch: \"yes\","), "b.js", http).capabilities.browserFetch)
    }

    @Test
    fun `preference keys starting with double underscore are rejected`() {
        val logs = mutableListOf<String>()
        val plugin = JsPlugin.load(
            withExports("""preferences: [{ key: "__nf_browser", type: "switch" }, { key: "ok", type: "switch" }],"""),
            "r.js", http, log = { logs += it },
        )
        assertEquals(listOf("ok"), plugin.capabilities.preferences.map { it.key })
        assertTrue(logs.any { "reserved" in it })
    }

    @Test
    fun `royal road list leaves the author empty when the list page has none`() {
        val rr = mapOf(
            "https://www.royalroad.com/fictions/best-rated?page=1" to """
                <div class="fiction-list-item"><h2 class="fiction-title"><a href="/fiction/11/with-author">With</a></h2>
                  <span class="author">by Jane Doe</span></div>
                <div class="fiction-list-item"><h2 class="fiction-title"><a href="/fiction/22/no-author">Without</a></h2></div>
            """
        )
        val rrHttp = PluginHttp { req ->
            val body = rr[req.url] ?: return@PluginHttp PluginResponse(404, req.url, "nope", emptyMap())
            PluginResponse(200, req.url, body, mapOf("content-type" to "text/html"))
        }
        val file = listOf(File("src/main/assets/plugins/royalroad.js"), File("app/src/main/assets/plugins/royalroad.js"))
            .first { it.exists() }
        val plugin = JsPlugin.load(file.readText(), file.name, rrHttp)
        @Suppress("UNCHECKED_CAST")
        val list = plugin.call("popularNovels", 1) as List<Map<String, Any?>>
        assertEquals(listOf("Jane Doe", ""), list.map { it["author"] })
    }
}
