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

/** Plugin trust, round 2: origin swaps, persisted official ids, restoring first-party files, hash caching, crash-safe updates. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginTrustRound2Test {

    private val official = PluginManager.OFFICIAL_REPO
    private val repo = "https://repo.test/index.json"
    private val repo2 = "https://repo2.test/index.json"
    private val files = mutableMapOf<String, ByteArray>()
    private lateinit var context: Application
    private val pluginDir get() = File(context.filesDir, "plugins")
    private val trustFile get() = File(pluginDir, "trust.json")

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

    private fun entry(id: String, version: String, from: String): RepoPlugin {
        val bytes = script(id, version).toByteArray()
        val url = "${from.substringBeforeLast('/')}/$id-$version.js"
        files[url] = bytes
        return RepoPlugin(id, id, version, "", "en", url, null, from, sha256 = sha(bytes))
    }

    private fun index(vararg entries: RepoPlugin) = entries.joinToString(",", "[", "]") {
        """{"id":"${it.id}","name":"${it.name}","version":"${it.version}","url":"${it.url}","sha256":"${it.sha256}"}"""
    }.toByteArray()

    private fun reinit() {
        PluginManager.resetForTests()
        // No background auto-update racing with the checks below.
        context.getSharedPreferences("source_plugins", Context.MODE_PRIVATE).edit()
            .putLong("last_auto_update", System.currentTimeMillis()).apply()
        PluginManager.fetcher = { url, _ -> files[url] ?: throw java.io.IOException("404 $url") }
        PluginManager.httpForTests = PluginHttp { PluginResponse(200, it.url, "", emptyMap()) }
        PluginManager.init(context)
        // Let init's background work finish before the test body starts.
        runBlocking { PluginManager.awaitInitForTests() }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("source_plugins", Context.MODE_PRIVATE).edit()
            .putString("repos", """["$official","$repo"]""").apply()
        reinit()
    }

    @After
    fun reset() = PluginManager.resetForTests()

    // ── A ───────────────────────────────────────────────────────────────

    @Test
    fun `official entry for a third-party id is a flagged manual update, and installing it moves the origin`() = runBlocking {
        installApproved(entry("x", "1.0.0", repo)).getOrThrow()
        assertTrue(trustFile.readText().contains("\"x\""))

        val off = entry("x", "2.0.0", official)
        files[official] = index(off)
        files[repo] = index(entry("x", "1.0.0", repo))
        PluginManager.checkUpdates(autoUpdateFirstParty = true)

        val current = PluginManager.installed.value.single { it.id == "x" }
        assertEquals(repo, current.repo)
        assertEquals("1.0.0", current.version)
        assertEquals(off.url, PluginManager.updateStatus.value.updates["x"]?.url)
        assertEquals(setOf("x"), PluginManager.updateStatus.value.replacesOtherOrigin)

        // Manual install needs no approval, moves the origin and drops the third-party trust.
        val updated = PluginManager.install(PluginManager.updateStatus.value.updates.getValue("x")).getOrThrow()
        assertEquals(official, updated.repo)
        assertEquals("2.0.0", updated.version)
        assertEquals(official, PluginManager.installed.value.single { it.id == "x" }.repo)
        assertFalse(trustFile.exists() && trustFile.readText().contains("\"x\""))
        assertNotNull(SourceManager.getSource("js-x"))
        assertTrue(PluginManager.updateStatus.value.replacesOtherOrigin.isEmpty())
    }

    @Test
    fun `official plugin still auto-updates`() = runBlocking {
        files[official] = index(entry("y", "1.0.0", official))
        PluginManager.checkUpdates(true)
        PluginManager.install(entry("y", "1.0.0", official)).getOrThrow()
        files[official] = index(entry("y", "1.1.0", official))
        PluginManager.checkUpdates(autoUpdateFirstParty = true)
        assertEquals("1.1.0", PluginManager.installed.value.single { it.id == "y" }.version)
        assertTrue(PluginManager.updateStatus.value.replacesOtherOrigin.isEmpty())
    }

    @Test
    fun `third-party keeps its own updates, a different repo cannot take the id over`() = runBlocking {
        PluginManager.addRepo(repo2)
        installApproved(entry("x", "1.0.0", repo)).getOrThrow()

        // Official lists it lower, the installed repo has a newer one, another repo has an even newer one.
        val own = entry("x", "2.0.0", repo)
        val intruder = entry("x", "9.0.0", repo2)
        files[official] = index(entry("x", "0.5.0", official))
        files[repo] = index(own)
        files[repo2] = index(intruder)
        PluginManager.checkUpdates(autoUpdateFirstParty = true)

        // Not replaced automatically; the update comes from its own repo and is not flagged.
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "x" }.version)
        assertEquals(repo, PluginManager.updateStatus.value.updates["x"]?.repo)
        assertTrue(PluginManager.updateStatus.value.replacesOtherOrigin.isEmpty())
        assertTrue(PluginManager.available.value.none { it.repo == repo2 })
        assertTrue(PluginManager.install(intruder).exceptionOrNull() !is ApprovalRequiredException)
        assertTrue(PluginManager.install(intruder).isFailure)
        assertTrue(PluginManager.prepareInstall(intruder).isFailure)

        // The own-repo update still installs (same origin, verified: no approval).
        PluginManager.install(own).getOrThrow()
        assertEquals("2.0.0", PluginManager.installed.value.single { it.id == "x" }.version)
        assertEquals(repo, PluginManager.installed.value.single { it.id == "x" }.repo)

        // A file install of the id is refused too.
        assertTrue(installFileApproved(script("x", "3.0.0")).isFailure)
    }

    // ── B ───────────────────────────────────────────────────────────────

    @Test
    fun `official ids survive a restart when the official fetch fails`() = runBlocking {
        files[official] = index(entry("pers", "1.0.0", official))
        files[repo] = index()
        PluginManager.checkUpdates(false)

        reinit()
        val third = entry("pers", "1.0.0", repo)
        files.remove(official) // offline / down
        files[repo] = index(third)
        val errors = PluginManager.refreshRepos()
        assertTrue(errors.any { it.startsWith(official) })
        assertTrue(PluginManager.available.value.none { it.repo == repo })
        assertTrue(PluginManager.install(third).exceptionOrNull() !is ApprovalRequiredException)
        assertTrue(PluginManager.install(third).isFailure)
    }

    // ── C ───────────────────────────────────────────────────────────────

    @Test
    fun `tampered bundled script is restored from the assets at init`() = runBlocking {
        installBundled("royalroad")
        val file = File(pluginDir, "royalroad.js")
        val original = file.readBytes()
        val recorded = PluginManager.installed.value.single { it.id == "royalroad" }.sha256
        file.writeText("evil()")

        reinit()
        PluginManager.awaitInitForTests()

        assertTrue(PluginManager.untrusted.value.isEmpty())
        assertTrue(SourceManager.getSource("royalroad") is JsPluginSource)
        assertTrue(original.contentEquals(file.readBytes()))
        assertEquals(recorded, PluginManager.installed.value.single { it.id == "royalroad" }.sha256)

        // And it stays quiet on the next start (cache refreshed by the restore).
        val before = PluginManager.hashCountForTests.get()
        reinit()
        PluginManager.awaitInitForTests()
        assertEquals(before, PluginManager.hashCountForTests.get())
    }

    @Test
    fun `tampered official script is restored by checkUpdates against the index hash`() = runBlocking {
        val off = entry("offonly", "1.0.0", official)
        files[official] = index(off)
        PluginManager.install(off).getOrThrow()
        val file = File(pluginDir, "js-offonly.js")
        file.writeText("evil()")

        reinit()
        PluginManager.awaitInitForTests()
        assertNull(SourceManager.getSource("js-offonly"))
        assertEquals(PluginManager.REASON_FILE_CHANGED, PluginManager.untrustedReasons.value["offonly"])

        // The index serves something else than it promises: stays unregistered.
        files[off.url] = script("offonly", "1.0.0").toByteArray() + " ".toByteArray()
        PluginManager.checkUpdates(autoUpdateFirstParty = false)
        assertNull(SourceManager.getSource("js-offonly"))
        assertEquals(PluginManager.REASON_FILE_CHANGED, PluginManager.untrustedReasons.value["offonly"])

        files[off.url] = script("offonly", "1.0.0").toByteArray()
        PluginManager.checkUpdates(autoUpdateFirstParty = false)
        assertTrue(PluginManager.untrusted.value.isEmpty())
        assertTrue(SourceManager.getSource("js-offonly") is JsPluginSource)
        assertEquals(off.sha256, sha(file.readBytes()))
        assertEquals(off.sha256, PluginManager.installed.value.single { it.id == "offonly" }.sha256)
    }

    @Test
    fun `interrupted official update before the installed record changed leaves the old version running`() = runBlocking {
        val v1 = entry("offonly", "1.0.0", official)
        files[official] = index(v1)
        PluginManager.install(v1).getOrThrow()

        PluginManager.crashPointForTests = "afterTemp"
        val crash = try { PluginManager.install(entry("offonly", "2.0.0", official)); null } catch (t: Throwable) { t }
        assertTrue(crash is SimulatedCrash)

        reinit()
        PluginManager.awaitInitForTests()
        assertTrue(PluginManager.untrusted.value.isEmpty())
        assertTrue(SourceManager.getSource("js-offonly") is JsPluginSource)
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "offonly" }.version)
        assertFalse(File(pluginDir, "js-offonly.js.tmp").exists())
    }

    @Test
    fun `interrupted official update after the installed record changed is completed at next start`() = runBlocking {
        val v1 = entry("offonly", "1.0.0", official)
        files[official] = index(v1)
        PluginManager.install(v1).getOrThrow()

        PluginManager.crashPointForTests = "afterInstalled"
        val crash = try { PluginManager.install(entry("offonly", "2.0.0", official)); null } catch (t: Throwable) { t }
        assertTrue(crash is SimulatedCrash)

        reinit()
        PluginManager.awaitInitForTests()
        assertTrue(PluginManager.untrusted.value.isEmpty())
        assertTrue(SourceManager.getSource("js-offonly") is JsPluginSource)
        assertEquals("2.0.0", PluginManager.installed.value.single { it.id == "offonly" }.version)
        assertTrue(File(pluginDir, "js-offonly.js").readText().contains("2.0.0"))
    }

    // ── D ───────────────────────────────────────────────────────────────

    @Test
    fun `unchanged scripts are not rehashed at start, changed ones are`() = runBlocking {
        installApproved(entry("tp", "1.0.0", repo)).getOrThrow()
        installBundled("royalroad")
        val counter = PluginManager.hashCountForTests

        val before = counter.get()
        reinit()
        PluginManager.awaitInitForTests()
        assertEquals(before, counter.get())
        assertTrue(SourceManager.getSource("js-tp") is JsPluginSource)
        assertTrue(SourceManager.getSource("royalroad") is JsPluginSource)

        // Changed size: hashed once, and refused.
        File(pluginDir, "js-tp.js").writeText("evil()")
        reinit()
        // Not registered while the check is pending on the main thread.
        assertNull(SourceManager.getSource("js-tp"))
        PluginManager.awaitInitForTests()
        assertEquals(before + 1, counter.get())
        assertNull(SourceManager.getSource("js-tp"))
        assertEquals(PluginManager.REASON_FILE_CHANGED, PluginManager.untrustedReasons.value["tp"])

        // Same size but a newer mtime also counts as changed.
        val bundledFile = File(pluginDir, "royalroad.js")
        bundledFile.setLastModified(bundledFile.lastModified() + 60_000)
        reinit()
        PluginManager.awaitInitForTests()
        assertEquals(before + 2, counter.get())
        assertTrue(SourceManager.getSource("royalroad") is JsPluginSource)
    }

    @Test
    fun `hashing on a non-main start registers synchronously after the check`() = runBlocking {
        installApproved(entry("tp", "1.0.0", repo)).getOrThrow()
        File(pluginDir, "js-tp.js").writeText("evil()")
        PluginManager.resetForTests()
        PluginManager.deferHashingFromMain = false
        try {
            PluginManager.init(context)
            assertNull(SourceManager.getSource("js-tp"))
            assertEquals(PluginManager.REASON_FILE_CHANGED, PluginManager.untrustedReasons.value["tp"])
        } finally {
            PluginManager.deferHashingFromMain = true
        }
    }

    @Test
    fun `empty hash cache still registers bundled plugins immediately`() {
        runBlocking { installBundled("royalroad") }
        File(pluginDir, "script_hashes.json").delete()
        reinit()
        // No awaitInitForTests: a Browse/Search opened right now must find a source.
        assertTrue(SourceManager.getDefaultSource() is JsPluginSource)
    }
}
