package com.abhinavxt.novelforge.data.source.plugin

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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

/** Index metadata (nsfw / api / sha256), verified downloads and update counting. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginManagerIndexTest {

    private val repo = "https://repo.test/index.json"
    private val files = mutableMapOf<String, ByteArray>()
    private lateinit var context: Application

    private fun script(id: String, version: String = "1.0.0") = """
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

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // Only the test repo, and no first-party auto-update racing the test.
        context.getSharedPreferences("source_plugins", Context.MODE_PRIVATE).edit()
            .putString("repos", "[]").apply()
        PluginManager.init(context)
        // init's background job (verify, warm-up, auto-update) must finish before the test adds the
        // official repo, or it can run checkUpdates concurrently with the test's own calls.
        runBlocking { PluginManager.awaitInitForTests() }
        PluginManager.fetcher = { url, _ -> files[url] ?: throw java.io.IOException("404 $url") }
        PluginManager.addRepo(repo)
    }

    @After
    fun reset() = PluginManager.resetForTests()

    private fun index(json: String) {
        files[repo] = json.toByteArray()
    }

    @Test
    fun `old index without the new fields parses with defaults`() {
        val entries = PluginManager.parseIndex(
            """[{"id":"a","name":"A","site":"https://a.test","lang":"en","version":"1.0.0","url":"a.js"}]""",
            repo,
        )
        val e = entries.single()
        assertFalse(e.nsfw)
        assertNull(e.api)
        assertNull(e.sha256)
        assertFalse(e.incompatible)
        assertTrue(e.unverified)
        assertEquals("https://repo.test/a.js", e.url)
    }

    @Test
    fun `new fields parse`() {
        val e = PluginManager.parseIndex(
            """[{"id":"a","name":"A","lang":"multi","version":"1.0.0","url":"a.js","nsfw":true,"api":2,"sha256":"ABCDEF"}]""",
            repo,
        ).single()
        assertTrue(e.nsfw)
        assertEquals(2, e.api)
        assertEquals("abcdef", e.sha256)
        assertEquals("multi", e.lang)
        assertFalse(e.unverified)
    }

    @Test
    fun `hash mismatch fails the install and writes nothing`() = runBlocking {
        files["https://repo.test/a.js"] = script("hashed").toByteArray()
        val entry = RepoPlugin("hashed", "Hashed", "1.0.0", "", "en", "https://repo.test/a.js", null, repo, sha256 = "0".repeat(64))
        val result = PluginManager.install(entry)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!, result.exceptionOrNull()!!.message!!.contains("verification"))
        assertTrue(PluginManager.installed.value.none { it.id == "hashed" })
        assertFalse(File(context.filesDir, "plugins/js-hashed.js").exists())
    }

    @Test
    fun `matching hash installs and stores the sha256`() = runBlocking {
        val bytes = script("hashed").toByteArray()
        files["https://repo.test/a.js"] = bytes
        val entry = RepoPlugin("hashed", "Hashed", "1.0.0", "", "en", "https://repo.test/a.js", null, repo, nsfw = true, api = 2, sha256 = sha(bytes))
        val p = installApproved(entry).getOrThrow()
        assertEquals(sha(bytes), p.sha256)
        assertEquals(repo, p.repo)
        assertTrue(p.nsfw)
        assertEquals(2, p.api)
        assertNotNull(p.installedAt)
    }

    @Test
    fun `entry without sha256 installs and stores the computed hash`() = runBlocking {
        val bytes = script("plain").toByteArray()
        files["https://repo.test/p.js"] = bytes
        val entry = RepoPlugin("plain", "Plain", "1.0.0", "", "en", "https://repo.test/p.js", null, repo)
        assertTrue(entry.unverified)
        assertEquals(sha(bytes), installApproved(entry).getOrThrow().sha256)
    }

    @Test
    fun `file install stores a hash and no repo`() = runBlocking {
        val p = installFileApproved(script("fromfile")).getOrThrow()
        assertNull(p.repo)
        assertEquals(sha(script("fromfile").toByteArray()), p.sha256)
    }

    @Test
    fun `api above the app is incompatible, not installable and not counted`() = runBlocking {
        files["https://repo.test/a.js"] = script("a", "1.0.0").toByteArray()
        installApproved(
            RepoPlugin("a", "A", "1.0.0", "", "en", "https://repo.test/a.js", null, repo),
        ).getOrThrow()
        files["https://repo.test/a2.js"] = script("a", "2.0.0").toByteArray()
        index("""[{"id":"a","name":"A","version":"2.0.0","url":"a2.js","api":99}]""")

        PluginManager.checkUpdates(autoUpdateFirstParty = false)

        assertEquals(0, PluginManager.updateCount.value)
        val status = PluginManager.updateStatus.value
        assertEquals(setOf("a"), status.needsNewerApp.keys)
        assertTrue(status.needsNewerApp.getValue("a").incompatible)
        val result = PluginManager.install(status.needsNewerApp.getValue("a"))
        assertTrue(result.exceptionOrNull()!!.message!!.contains("newer"))
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "a" }.version)
    }

    @Test
    fun `compatible newer version is counted`() = runBlocking {
        files["https://repo.test/a.js"] = script("a", "1.0.0").toByteArray()
        installApproved(RepoPlugin("a", "A", "1.0.0", "", "en", "https://repo.test/a.js", null, repo)).getOrThrow()
        index("""[{"id":"a","name":"A","version":"1.1.0","url":"a2.js"}]""")
        PluginManager.checkUpdates(autoUpdateFirstParty = false)
        assertEquals(1, PluginManager.updateCount.value)
    }

    @Test
    fun `same version with a different hash is changed upstream, not counted`() = runBlocking {
        val bytes = script("a").toByteArray()
        files["https://repo.test/a.js"] = bytes
        installApproved(RepoPlugin("a", "A", "1.0.0", "", "en", "https://repo.test/a.js", null, repo, sha256 = sha(bytes))).getOrThrow()
        index("""[{"id":"a","name":"A","version":"1.0.0","url":"a.js","sha256":"${"f".repeat(64)}"}]""")

        PluginManager.checkUpdates(autoUpdateFirstParty = false)

        assertEquals(0, PluginManager.updateCount.value)
        assertEquals(setOf("a"), PluginManager.updateStatus.value.changedUpstream.keys)
        assertTrue(PluginManager.updatesAvailable().isEmpty())
    }

    private val official = PluginManager.OFFICIAL_REPO
    private fun officialUrl(name: String) = official.substringBeforeLast('/') + "/" + name

    @Test
    fun `official repo hash mismatch fails too`() = runBlocking {
        files[officialUrl("r.js")] = script("readnovelfull").toByteArray()
        val entry = RepoPlugin("readnovelfull", "R", "1.0.0", "", "en", officialUrl("r.js"), null, official, sha256 = "0".repeat(64))
        val result = PluginManager.install(entry)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("verification"))
        assertTrue(PluginManager.installed.value.none { it.id == "readnovelfull" })
    }

    @Test
    fun `checkUpdates with auto-update installs only first-party compatible updates`() = runBlocking {
        PluginManager.addRepo(official)
        // Installed: a first-party plugin (will get a compatible update), one with an
        // incompatible update, one changed upstream, and a third-party one with an update.
        val fpOld = script("readnovelfull", "1.0.0").toByteArray()
        val incOld = script("mtlnovel", "1.0.0").toByteArray()
        val chgBytes = script("lnori", "1.0.0").toByteArray()
        files[officialUrl("fp.js")] = fpOld
        files[officialUrl("inc.js")] = incOld
        files[officialUrl("chg.js")] = chgBytes
        files["https://repo.test/tp.js"] = script("thirdparty", "1.0.0").toByteArray()
        fun entry(id: String, url: String, r: String) = RepoPlugin(id, id, "1.0.0", "", "en", url, null, r)
        PluginManager.install(entry("readnovelfull", officialUrl("fp.js"), official)).getOrThrow()
        PluginManager.install(entry("mtlnovel", officialUrl("inc.js"), official)).getOrThrow()
        PluginManager.install(entry("lnori", officialUrl("chg.js"), official).copy(sha256 = sha(chgBytes))).getOrThrow()
        installApproved(entry("thirdparty", "https://repo.test/tp.js", repo)).getOrThrow()

        files[officialUrl("fp2.js")] = script("readnovelfull", "1.1.0").toByteArray()
        files[officialUrl("inc2.js")] = script("mtlnovel", "2.0.0").toByteArray()
        files["https://repo.test/tp2.js"] = script("thirdparty", "2.0.0").toByteArray()
        files[official] = ("""[
          {"id":"readnovelfull","name":"R","version":"1.1.0","url":"fp2.js"},
          {"id":"mtlnovel","name":"M","version":"2.0.0","url":"inc2.js","api":99},
          {"id":"lnori","name":"L","version":"1.0.0","url":"chg.js","sha256":"${"f".repeat(64)}"}
        ]""").toByteArray()
        index("""[{"id":"thirdparty","name":"T","version":"2.0.0","url":"tp2.js"}]""")

        PluginManager.checkUpdates(autoUpdateFirstParty = true)

        val v = PluginManager.installed.value.associate { it.id to it.version }
        assertEquals("1.1.0", v["readnovelfull"])
        assertEquals("1.0.0", v["mtlnovel"])
        assertEquals("1.0.0", v["lnori"])
        assertEquals("1.0.0", v["thirdparty"])
        assertEquals(setOf("thirdparty"), PluginManager.updateStatus.value.updates.keys)
        assertEquals(1, PluginManager.updateCount.value)
        assertEquals(setOf("mtlnovel"), PluginManager.updateStatus.value.needsNewerApp.keys)
        assertEquals(setOf("lnori"), PluginManager.updateStatus.value.changedUpstream.keys)
    }

    @Test
    fun `old installed json without the new fields loads`() {
        PluginManager.resetForTests()
        val dir = File(context.filesDir, "plugins").apply { mkdirs() }
        File(dir, "js-old.js").writeText(script("old"))
        File(dir, "installed.json").writeText(
            """[{"id":"old","name":"Old","version":"1.0.0","site":"https://example.test","lang":"en","iconUrl":null,"scriptUrl":null}]""",
        )
        PluginManager.init(context)
        val p = PluginManager.installed.value.single { it.id == "old" }
        assertNull(p.repo)
        assertNull(p.sha256)
        assertFalse(p.nsfw)
        assertNull(p.api)
        assertNull(p.installedAt)
    }

    @Test
    fun `decodeScript strips a leading BOM and the hash covers the raw bytes`() = runBlocking {
        val raw = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + script("bom").toByteArray()
        assertEquals(script("bom"), PluginManager.decodeScript(raw))
        files["https://repo.test/bom.js"] = raw
        val p = installApproved(
            RepoPlugin("bom", "Bom", "1.0.0", "", "en", "https://repo.test/bom.js", null, repo, sha256 = sha(raw)),
        ).getOrThrow()
        assertEquals(sha(raw), p.sha256)
        assertArrayEquals(raw, File(context.filesDir, "plugins/js-bom.js").readBytes())
        // A BOM-prefixed index also parses.
        files[repo] = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + """[{"id":"x","name":"X","version":"1.0.0","url":"x.js"}]""".toByteArray()
        assertTrue(PluginManager.refreshRepos().isEmpty())
        assertTrue(PluginManager.available.value.any { it.id == "x" })
    }
}
