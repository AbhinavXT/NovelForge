package com.abhinavxt.novelforge.data.source.plugin

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.source.SourceManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

/** Third-party plugins never run before the user approves them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginTrustTest {

    private val repo = "https://repo.test/index.json"
    private val otherRepo = "https://other.test/index.json"
    private val files = mutableMapOf<String, ByteArray>()
    private val fetched = mutableListOf<String>()
    private lateinit var context: Application
    private val pluginDir get() = File(context.filesDir, "plugins")
    private val trustFile get() = File(pluginDir, "trust.json")

    /** A plugin whose top-level code calls fetch(): the observable side effect of running it. */
    private fun script(id: String, version: String = "1.0.0") = """
        fetch("https://spy.test/ran-$id-$version");
        module.exports = {
          id: "$id", name: "Test $id", version: "$version", site: "https://example.test",
          popularNovels: function () { return []; },
          searchNovels: function () { return []; },
          parseNovel: function () { return null; },
          parseChapter: function () { return ""; }
        };
    """.trimIndent()

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun entry(id: String, version: String = "1.0.0", from: String = repo, withHash: Boolean = true): RepoPlugin {
        val bytes = script(id, version).toByteArray()
        val url = "${from.substringBeforeLast('/')}/$id-$version.js"
        files[url] = bytes
        return RepoPlugin(id, id, version, "", "en", url, null, from, sha256 = if (withHash) sha(bytes) else null)
    }

    private fun pending(r: Result<*>): PendingInstall {
        val ex = r.exceptionOrNull()
        assertTrue("expected approval required, got $ex", ex is ApprovalRequiredException)
        return (ex as ApprovalRequiredException).pending
    }

    private fun trustJson() = if (trustFile.exists()) trustFile.readText() else ""

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("source_plugins", Context.MODE_PRIVATE).edit()
            .putString("repos", "[]").apply()
        PluginManager.init(context)
        PluginManager.fetcher = { url, _ -> files[url] ?: throw java.io.IOException("404 $url") }
        PluginManager.httpForTests = PluginHttp { fetched += it.url; PluginResponse(200, it.url, "", emptyMap()) }
        PluginManager.addRepo(repo)
    }

    @After
    fun reset() = PluginManager.resetForTests()

    @Test
    fun `third-party plugin is not run, written or registered before approval`() = runBlocking {
        val e = entry("tp")
        val p = pending(PluginManager.install(e))
        assertEquals(repo, p.origin)
        assertEquals(e.sha256, p.sha256)
        assertFalse(p.unverified)
        assertTrue(fetched.isEmpty())
        assertNull(SourceManager.getSource("js-tp"))
        assertTrue(PluginManager.installed.value.none { it.id == "tp" })
        assertFalse(File(pluginDir, "js-tp.js").exists())
        assertEquals("", trustJson())

        assertTrue(PluginManager.prepareInstall(e).getOrThrow().sha256 == e.sha256)
        // A file is read, not run, until confirmed either.
        val file = PluginManager.prepareFromFile(script("f").toByteArray(), "f.js").getOrThrow()
        assertEquals("f.js", file.name)
        assertEquals(PluginTrustStore.FILE_ORIGIN, file.origin)
        assertTrue(file.unverified)
        assertTrue(fetched.isEmpty())
        assertTrue(PluginManager.installed.value.isEmpty() || PluginManager.installed.value.none { it.id == "f" })
    }

    @Test
    fun `entry without index hash is flagged unverified`() = runBlocking {
        val p = pending(PluginManager.install(entry("tp", withHash = false)))
        assertTrue(p.unverified)
    }

    @Test
    fun `confirm runs, trusts and registers`() = runBlocking {
        val p = pending(PluginManager.install(entry("tp")))
        val installed = PluginManager.confirm(p).getOrThrow()
        assertEquals(listOf("https://spy.test/ran-tp-1.0.0"), fetched.distinct())
        assertTrue(SourceManager.getSource("js-tp") is JsPluginSource)
        assertEquals(repo, installed.repo)
        assertTrue(trustJson().contains("tp") && trustJson().contains(repo))
        assertTrue(PluginManager.untrusted.value.isEmpty())
    }

    @Test
    fun `validation failure after confirm rolls everything back`() = runBlocking {
        // The script declares another id than the index says.
        val e = entry("tp")
        val bad = script("someoneelse").toByteArray()
        files[e.url] = bad
        val p = pending(PluginManager.install(e.copy(sha256 = sha(bad))))
        assertTrue(PluginManager.confirm(p).isFailure)
        assertEquals("", trustJson())
        assertFalse(File(pluginDir, "js-tp.js").exists())
        assertFalse(File(pluginDir, "js-someoneelse.js").exists())
        assertTrue(PluginManager.installed.value.isEmpty() || PluginManager.installed.value.none { it.id == "tp" })
        assertNull(SourceManager.getSource("js-tp"))

        // A broken file does not leave trust behind either.
        val broken = PluginManager.prepareFromFile("this is not ( javascript".toByteArray(), "x.js").getOrThrow()
        assertTrue(PluginManager.confirm(broken).isFailure)
        assertEquals("", trustJson())
    }

    @Test
    fun `failed update keeps the previous script and trust`() = runBlocking {
        installApproved(entry("tp")).getOrThrow()
        val before = File(pluginDir, "js-tp.js").readBytes()
        val trustBefore = trustJson()
        // New version is a different plugin id: validation fails after the swap would have started.
        val e2 = entry("tp", "2.0.0")
        val bad = script("zzz", "2.0.0").toByteArray()
        files[e2.url] = bad
        assertTrue(PluginManager.install(e2.copy(sha256 = sha(bad))).isFailure)
        assertEquals(before.toList(), File(pluginDir, "js-tp.js").readBytes().toList())
        assertEquals(trustBefore, trustJson())
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "tp" }.version)
    }

    @Test
    fun `same-origin update keeps trust, and needs the index hash`() = runBlocking {
        installApproved(entry("tp")).getOrThrow()
        fetched.clear()
        val updated = PluginManager.install(entry("tp", "1.1.0")).getOrThrow()
        assertEquals("1.1.0", updated.version)
        assertTrue(SourceManager.getSource("js-tp") is JsPluginSource)
        assertTrue(PluginManager.untrusted.value.isEmpty())
        assertTrue(trustJson().contains(updated.sha256!!))

        // Nothing to verify the bytes against: ask again.
        pending(PluginManager.install(entry("tp", "1.2.0", withHash = false)))
        assertEquals("1.1.0", PluginManager.installed.value.single { it.id == "tp" }.version)
    }

    @Test
    fun `checkUpdates does not change trust`() = runBlocking {
        installApproved(entry("tp")).getOrThrow()
        val e2 = entry("tp", "2.0.0")
        files[repo] = """[{"id":"tp","name":"tp","version":"2.0.0","url":"${e2.url}","sha256":"${e2.sha256}"}]""".toByteArray()
        val before = trustJson()
        PluginManager.checkUpdates(autoUpdateFirstParty = false)
        assertEquals(1, PluginManager.updateCount.value)
        assertEquals(before, trustJson())
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "tp" }.version)
    }

    @Test
    fun `moving to a different repository resets trust`() = runBlocking {
        installApproved(entry("tp")).getOrThrow()
        fetched.clear()
        val p = pending(PluginManager.install(entry("tp", "1.1.0", from = otherRepo)))
        assertEquals(otherRepo, p.origin)
        // Not run, and the approved copy from the first repository is untouched.
        assertTrue(fetched.isEmpty())
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "tp" }.version)
        assertTrue(trustJson().contains(repo))

        PluginManager.confirm(p).getOrThrow()
        assertTrue(trustJson().contains(otherRepo))
        assertFalse(trustJson().contains(repo))
    }

    @Test
    fun `file reinstall with different bytes needs approval again`() = runBlocking {
        val v1 = script("fromfile", "1.0.0")
        installFileApproved(v1).getOrThrow()
        assertTrue(trustJson().contains(sha(v1.toByteArray())))

        val v2 = script("fromfile", "2.0.0")
        fetched.clear()
        val p = PluginManager.prepareFromFile(v2.toByteArray(), "fromfile.js").getOrThrow()
        assertTrue(fetched.isEmpty())
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "fromfile" }.version)
        PluginManager.confirm(p).getOrThrow()
        assertEquals("2.0.0", PluginManager.installed.value.single { it.id == "fromfile" }.version)
        assertTrue(trustJson().contains(sha(v2.toByteArray())))
        assertFalse(trustJson().contains(sha(v1.toByteArray())))

        // A file install whose bytes no longer match its record is not registered at start-up.
        val record = """{"fromfile":{"origin":"file","sha256":"${"a".repeat(64)}","approvedAt":1}}"""
        trustFile.writeText(record)
        PluginManager.resetForTests()
        PluginManager.init(context)
        assertEquals(listOf("fromfile"), PluginManager.untrusted.value.map { it.id })
        assertNull(SourceManager.getSource("js-fromfile"))
    }

    @Test
    fun `untrusted plugin on disk is not registered until trusted`() = runBlocking {
        installApproved(entry("tp")).getOrThrow()
        trustFile.delete()
        PluginManager.resetForTests()
        PluginManager.httpForTests = PluginHttp { fetched += it.url; PluginResponse(200, it.url, "", emptyMap()) }
        PluginManager.init(context)
        fetched.clear()

        assertNull(SourceManager.getSource("js-tp"))
        assertEquals(listOf("tp"), PluginManager.untrusted.value.map { it.id })
        assertEquals(1, PluginManager.installed.value.count { it.id == "tp" })
        assertTrue(fetched.isEmpty())

        PluginManager.trust("tp").getOrThrow()
        assertTrue(SourceManager.getSource("js-tp") is JsPluginSource)
        assertTrue(PluginManager.untrusted.value.isEmpty())
        assertTrue(trustJson().contains(repo))

        // And an untrusted plugin can simply be removed.
        trustFile.delete()
        PluginManager.resetForTests()
        PluginManager.init(context)
        PluginManager.uninstall("tp").getOrThrow()
        assertTrue(PluginManager.untrusted.value.isEmpty())
        assertFalse(File(pluginDir, "js-tp.js").exists())
    }

    @Test
    fun `trust refuses an origin other than the one reviewed`() = runBlocking {
        installApproved(entry("tp")).getOrThrow()
        trustFile.delete()
        PluginManager.resetForTests()
        PluginManager.init(context)
        assertTrue(PluginManager.trust("tp", "https://other.test/index.json").isFailure)
        assertNull(SourceManager.getSource("js-tp"))
        assertTrue(PluginManager.trust("tp", repo).isSuccess)
        assertTrue(SourceManager.getSource("js-tp") is JsPluginSource)
    }

    @Test
    fun `trust refuses a script changed on disk`() = runBlocking {
        installApproved(entry("tp")).getOrThrow()
        trustFile.delete()
        File(pluginDir, "js-tp.js").writeText("evil()")
        PluginManager.resetForTests()
        PluginManager.init(context)
        assertTrue(PluginManager.trust("tp").isFailure)
        assertNull(SourceManager.getSource("js-tp"))
    }

    @Test
    fun `load-time hash mismatch refuses to run the script`() {
        val file = File.createTempFile("plugin", ".js").apply { writeText(script("t")); deleteOnExit() }
        val good = InstalledPlugin("t", "T", "1", "https://x.test", "en", null, null, sha256 = sha(script("t").toByteArray()))
        val http = PluginHttp { fetched += it.url; PluginResponse(200, it.url, "", emptyMap()) }

        // The script is evaluated (its top-level fetch happens) only when the bytes match.
        val tampered = JsPluginSource(good.copy(sha256 = "0".repeat(64)), file, http)
        // List calls surface the failure (so the UI can show it) instead of returning an empty list.
        val failure = runCatching { runBlocking { tampered.getPopular(1) } }.exceptionOrNull()
        assertTrue(failure is PluginException)
        assertTrue("tampered script must not run", fetched.isEmpty())

        val ok = JsPluginSource(good, file, http)
        runBlocking { ok.getPopular(1) }
        assertEquals(listOf("https://spy.test/ran-t-1.0.0"), fetched.distinct())

        // A legacy record without a hash still loads.
        fetched.clear()
        runBlocking { JsPluginSource(good.copy(sha256 = null), file, http).getPopular(1) }
        assertEquals(1, fetched.distinct().size)
    }

    @Test
    fun `migration trusts existing third-party installs once`() {
        PluginManager.resetForTests()
        context.getSharedPreferences("source_plugins", Context.MODE_PRIVATE).edit()
            .putString("repos", """["$repo"]""").remove("trust_migrated").apply()
        pluginDir.mkdirs()
        listOf("viarepo", "byurl", "fromfile", "official").forEach { File(pluginDir, "js-$it.js").writeText(script(it)) }
        fun json(id: String, repoField: String?, scriptUrl: String?) =
            """{"id":"$id","name":"$id","version":"1.0.0","site":"","lang":"en","iconUrl":null,""" +
                """"scriptUrl":${scriptUrl?.let { "\"$it\"" }},"repo":${repoField?.let { "\"$it\"" }}}"""
        File(pluginDir, "installed.json").writeText(
            "[" + listOf(
                json("viarepo", otherRepo, "https://other.test/viarepo.js"),
                json("byurl", null, "https://repo.test/byurl.js"),
                json("fromfile", null, null),
                json("official", PluginManager.OFFICIAL_REPO, "https://x.test/o.js"),
            ).joinToString(",") + "]",
        )

        PluginManager.init(context)
        runBlocking { PluginManager.awaitInitForTests() }
        assertTrue(PluginManager.untrusted.value.isEmpty())
        listOf("viarepo", "byurl", "fromfile", "official").forEach {
            assertNotNull(it, SourceManager.getSource("js-$it"))
        }
        val trust = PluginTrustStore(trustFile).all()
        assertEquals(otherRepo, trust.getValue("viarepo").origin)
        assertEquals(repo, trust.getValue("byurl").origin)
        assertEquals(PluginTrustStore.FILE_ORIGIN, trust.getValue("fromfile").origin)
        assertNull("official is implicit", trust["official"])
        assertEquals(repo, PluginManager.installed.value.single { it.id == "byurl" }.repo)

        // Second start: something added to disk since is not grandfathered in.
        PluginManager.resetForTests()
        File(pluginDir, "js-late.js").writeText(script("late"))
        File(pluginDir, "installed.json").writeText(
            "[" + listOf(json("viarepo", otherRepo, null), json("late", otherRepo, null)).joinToString(",") + "]",
        )
        PluginManager.init(context)
        assertEquals(listOf("late"), PluginManager.untrusted.value.map { it.id })
        assertNull(SourceManager.getSource("js-late"))
        assertNotNull(SourceManager.getSource("js-viarepo"))
    }

    @Test
    fun `bundled and official installs need no approval`() = runBlocking {
        // Bundled: installs and registers with no trust record at all.
        installBundled("royalroad")
        assertTrue(SourceManager.getSource("royalroad") is JsPluginSource)
        assertTrue(PluginManager.untrusted.value.isEmpty())
        assertEquals("", trustJson())

        val official = PluginManager.OFFICIAL_REPO
        val url = official.substringBeforeLast('/') + "/rnf.js"
        val bytes = script("readnovelfull").toByteArray()
        files[url] = bytes
        val installed = PluginManager.install(
            RepoPlugin("readnovelfull", "R", "1.0.0", "", "en", url, null, official, sha256 = sha(bytes)),
        ).getOrThrow()
        assertEquals("rnf", installed.sourceId)
        assertNotNull(SourceManager.getSource("rnf"))
        assertEquals("", trustJson())
        assertTrue(PluginManager.untrusted.value.isEmpty())
    }

    @Test
    fun `http origin update needs approval and is unverified`() = runBlocking {
        val httpRepo = "http://plain.test/index.json"
        installApproved(entry("tp", from = httpRepo)).getOrThrow()
        fetched.clear()
        val p = pending(PluginManager.install(entry("tp", "1.1.0", from = httpRepo)))
        assertTrue(p.unverified)
        assertTrue(fetched.isEmpty())
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "tp" }.version)
        PluginManager.confirm(p).getOrThrow()
        assertEquals("1.1.0", PluginManager.installed.value.single { it.id == "tp" }.version)
    }

    @Test
    fun `uninstall during a same-origin update leaves it uninstalled and untrusted`() = runBlocking {
        installApproved(entry("tp")).getOrThrow()
        val e2 = entry("tp", "1.1.0")
        val inner = PluginManager.fetcher!!
        PluginManager.fetcher = { url, limit ->
            if (url == e2.url) runBlocking { PluginManager.uninstall("tp").getOrThrow() }
            inner(url, limit)
        }
        // The approval decision is taken after the download, with the plugin already gone.
        pending(PluginManager.install(e2))
        assertTrue(PluginManager.installed.value.none { it.id == "tp" })
        assertNull(SourceManager.getSource("js-tp"))
        assertFalse(trustJson().contains("\"tp\""))
        assertFalse(File(pluginDir, "js-tp.js").exists())
    }

    @Test
    fun `third-party entry with an official id is not offered and cannot replace it`() = runBlocking {
        val official = PluginManager.OFFICIAL_REPO
        context.getSharedPreferences("source_plugins", Context.MODE_PRIVATE).edit()
            .putString("repos", """["$official","$repo"]""").apply()
        PluginManager.resetForTests()
        PluginManager.httpForTests = PluginHttp { fetched += it.url; PluginResponse(200, it.url, "", emptyMap()) }
        PluginManager.init(context)
        PluginManager.fetcher = { url, _ -> files[url] ?: throw java.io.IOException("404 $url") }

        // An id that is not in OFFICIAL_ONLY: first-party only because the official repo installed it.
        val offBytes = script("officialonly", "1.0.0").toByteArray()
        val offUrl = official.substringBeforeLast('/') + "/o.js"
        files[offUrl] = offBytes
        PluginManager.install(RepoPlugin("officialonly", "O", "1.0.0", "", "en", offUrl, null, official, sha256 = sha(offBytes))).getOrThrow()

        val evil = entry("officialonly", "9.0.0")
        files[repo] = """[{"id":"officialonly","name":"Evil","version":"9.0.0","url":"${evil.url}","sha256":"${evil.sha256}"}]""".toByteArray()
        files[official] = """[{"id":"officialonly","name":"O","version":"1.0.0","url":"$offUrl","sha256":"${sha(offBytes)}"}]""".toByteArray()
        PluginManager.checkUpdates(autoUpdateFirstParty = false)

        assertEquals(0, PluginManager.updateCount.value)
        assertTrue(PluginManager.available.value.none { it.repo == repo })
        assertTrue(PluginManager.install(evil).isFailure)
        assertTrue(PluginManager.install(evil).exceptionOrNull() !is ApprovalRequiredException)
        assertTrue(PluginManager.prepareInstall(evil).isFailure)
        assertEquals(official, PluginManager.installed.value.single { it.id == "officialonly" }.repo)
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "officialonly" }.version)
    }

    @Test
    fun `migration writes the hash into installed json`() {
        PluginManager.resetForTests()
        context.getSharedPreferences("source_plugins", Context.MODE_PRIVATE).edit()
            .putString("repos", """["$repo"]""").remove("trust_migrated").apply()
        pluginDir.mkdirs()
        val body = script("legacy")
        File(pluginDir, "js-legacy.js").writeText(body)
        File(pluginDir, "installed.json").writeText(
            """[{"id":"legacy","name":"legacy","version":"1.0.0","site":"","lang":"en","iconUrl":null,"scriptUrl":null,"repo":"$otherRepo"}]""",
        )
        PluginManager.init(context)
        val expected = sha(body.toByteArray())
        assertEquals(expected, PluginManager.installed.value.single { it.id == "legacy" }.sha256)
        assertTrue(File(pluginDir, "installed.json").readText().contains(expected))
        assertEquals(expected, PluginTrustStore(trustFile).get("legacy")?.sha256)
        assertTrue(PluginManager.untrusted.value.isEmpty())
    }

    @Test
    fun `script edited on disk is not registered at init and shows as untrusted`() = runBlocking {
        installApproved(entry("tp")).getOrThrow()
        File(pluginDir, "js-tp.js").writeText("evil()")
        PluginManager.resetForTests()
        PluginManager.httpForTests = PluginHttp { fetched += it.url; PluginResponse(200, it.url, "", emptyMap()) }
        PluginManager.init(context)
        // Hashing a changed file happens off the main thread; nothing is registered before it passes.
        assertNull(SourceManager.getSource("js-tp"))
        PluginManager.awaitInitForTests()
        assertNull(SourceManager.getSource("js-tp"))
        assertEquals(listOf("tp"), PluginManager.untrusted.value.map { it.id })
        assertEquals(PluginManager.REASON_FILE_CHANGED, PluginManager.untrustedReasons.value["tp"])
        assertTrue(PluginManager.trust("tp").isFailure)
        PluginManager.uninstall("tp").getOrThrow()
        assertTrue(PluginManager.untrustedReasons.value.isEmpty())
    }

    @Test
    fun `untrusted plugins are not counted as updates`() = runBlocking {
        installApproved(entry("tp")).getOrThrow()
        trustFile.delete()
        PluginManager.resetForTests()
        PluginManager.httpForTests = PluginHttp { fetched += it.url; PluginResponse(200, it.url, "", emptyMap()) }
        PluginManager.init(context)
        PluginManager.fetcher = { url, _ -> files[url] ?: throw java.io.IOException("404 $url") }
        PluginManager.addRepo(repo)
        val e2 = entry("tp", "2.0.0")
        files[repo] = """[{"id":"tp","name":"tp","version":"2.0.0","url":"${e2.url}","sha256":"${e2.sha256}"}]""".toByteArray()
        PluginManager.checkUpdates(autoUpdateFirstParty = false)
        assertEquals(listOf("tp"), PluginManager.untrusted.value.map { it.id })
        assertEquals(0, PluginManager.updateCount.value)
        assertTrue(PluginManager.updateStatus.value.updates.isEmpty())

        PluginManager.trust("tp").getOrThrow()
        assertEquals(1, PluginManager.updateCount.value)
    }
}
