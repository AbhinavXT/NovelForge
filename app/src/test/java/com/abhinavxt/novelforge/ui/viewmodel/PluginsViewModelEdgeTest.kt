package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.source.plugin.PluginHttp
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.data.source.plugin.PluginResponse
import com.abhinavxt.novelforge.data.source.plugin.RepoPlugin
import com.abhinavxt.novelforge.data.source.plugin.installApproved
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

/** Edge cases for the Extensions screen ViewModel, driven through the real PluginManager. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginsViewModelEdgeTest {

    private val official = PluginManager.OFFICIAL_REPO
    private val repo = "https://repo.test/index.json"
    private val files = mutableMapOf<String, ByteArray>()
    private lateinit var app: Application
    private val pluginDir get() = File(app.filesDir, "plugins")

    private fun script(id: String, version: String = "1.0.0", extra: String = "") = """
        module.exports = {
          id: "$id", name: "Test $id", version: "$version", site: "https://example.test",
          popularNovels: function () { return []; },
          searchNovels: function () { return []; },
          parseNovel: function () { return null; },
          parseChapter: function () { return ""; }$extra
        };
    """.trimIndent()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun entry(id: String, version: String, from: String, lang: String = "en", nsfw: Boolean = false, extra: String = ""): RepoPlugin {
        val bytes = script(id, version, extra).toByteArray()
        val url = "${from.substringBeforeLast('/')}/$id-$version.js"
        files[url] = bytes
        return RepoPlugin(id, id, version, "", lang, url, null, from, nsfw = nsfw, sha256 = sha(bytes))
    }

    private fun index(vararg es: RepoPlugin) = es.joinToString(",", "[", "]") {
        """{"id":"${it.id}","name":"${it.name}","version":"${it.version}","lang":"${it.lang}","nsfw":${it.nsfw},"url":"${it.url}"${it.sha256?.let { h -> ",\"sha256\":\"$h\"" } ?: ""}}"""
    }.toByteArray()

    private fun reinit() {
        PluginManager.resetForTests()
        app.getSharedPreferences("source_plugins", Context.MODE_PRIVATE).edit()
            .putLong("last_auto_update", System.currentTimeMillis()).apply()
        PluginManager.fetcher = { url, _ -> files[url] ?: throw java.io.IOException("404 $url") }
        PluginManager.httpForTests = PluginHttp { PluginResponse(200, it.url, "", emptyMap()) }
        PluginManager.init(app)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Pumps the main looper until [cond] holds; fails after [timeoutMs] instead of guessing a sleep. */
    private fun until(timeoutMs: Long = 10_000, what: String = "condition", cond: () -> Boolean) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            idle()
            if (cond()) return
            if (System.nanoTime() > end) throw AssertionError("Timed out waiting for $what")
            Thread.sleep(5)
        }
    }

    /** Waits for the tracked action [key] to finish (it is marked busy synchronously on the call). */
    private fun PluginsViewModel.awaitDone(key: String) = until(what = "$key to finish") { key !in busy.value }

    private fun newVm(): PluginsViewModel = PluginsViewModel(app).also { idle() }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("source_plugins", Context.MODE_PRIVATE).edit()
            .putString("repos", """["$official","$repo"]""").apply()
        reinit()
    }

    @After
    fun tearDown() = PluginManager.resetForTests()

    private fun listRepo(vararg es: RepoPlugin) = runBlocking {
        files[repo] = index(*es)
        files.putIfAbsent(official, index())
        PluginManager.checkUpdates(autoUpdateFirstParty = false)
        idle()
    }

    private fun PluginsViewModel.availableIds() = available.value.map { it.id }.filter { it in setOf("a", "b", "c", "d", "n") }

    private val catalogue get() = arrayOf(
        entry("a", "1.0.0", repo, "en"),
        entry("b", "1.0.0", repo, "fr"),
        entry("n", "1.0.0", repo, "en", nsfw = true),
        entry("c", "1.0.0", repo, "fr", nsfw = true),
    )

    @Test
    fun `nsfw hidden by default and shown when toggled`() {
        listRepo(*catalogue)
        val vm = newVm()
        assertFalse(vm.showNsfw.value)
        assertEquals(setOf("a", "b"), vm.availableIds().toSet())
        vm.setShowNsfw(true); idle()
        assertEquals(setOf("a", "b", "n", "c"), vm.availableIds().toSet())
        vm.setShowNsfw(false); idle()
        assertEquals(setOf("a", "b"), vm.availableIds().toSet())
    }

    @Test
    fun `nsfw toggle and language filter persist across a new viewmodel`() {
        listRepo(*catalogue)
        newVm().apply { setShowNsfw(true); setLang("fr") }
        val vm2 = newVm()
        assertTrue(vm2.showNsfw.value)
        assertEquals("fr", vm2.lang.value)
        assertEquals(setOf("b", "c"), vm2.availableIds().toSet())
    }

    @Test
    fun `clearing the language filter persists as all languages`() {
        newVm().apply { setLang("fr"); setLang(null) }
        assertEquals(null, newVm().lang.value)
    }

    @Test
    fun `language filter combines with nsfw and all languages`() {
        listRepo(*catalogue)
        val vm = newVm()
        vm.setLang("fr"); idle()
        assertEquals(setOf("b"), vm.availableIds().toSet())
        vm.setShowNsfw(true); idle()
        assertEquals(setOf("b", "c"), vm.availableIds().toSet())
        vm.setLang(null); idle()
        assertEquals(setOf("a", "b", "n", "c"), vm.availableIds().toSet())
    }

    @Test
    fun `language with no entries gives an empty list`() {
        listRepo(*catalogue)
        val vm = newVm()
        vm.setLang("zz"); idle()
        assertTrue(vm.available.value.isEmpty())
        assertTrue("fr" in vm.languages.value && "zz" !in vm.languages.value)
    }

    @Test
    fun `not-approved plugin offers trust, file-changed never does and trust does not register it`() = runBlocking {
        val e = entry("t1", "1.0.0", repo)
        files[repo] = index(e); files[official] = index()
        PluginManager.checkUpdates(false)
        installApproved(e).getOrThrow()

        // File changed on disk -> untrusted, not trustable.
        File(pluginDir, "js-t1.js").writeText("evil()")
        reinit(); PluginManager.awaitInitForTests(); idle()
        val vm = newVm()
        val item = vm.untrustedItems.value.single { it.plugin.id == "t1" }
        assertFalse(item.canTrust)
        vm.trust(item.plugin); vm.awaitDone(item.plugin.id)
        assertTrue(PluginManager.untrusted.value.any { it.id == "t1" })
        assertTrue(com.abhinavxt.novelforge.data.source.SourceManager.getSource("js-t1") == null)
    }

    @Test
    fun `not-approved plugin can be trusted and reinstall needs a listing repo`() = runBlocking {
        val e = entry("t2", "1.0.0", repo)
        files[repo] = index(e); files[official] = index()
        PluginManager.checkUpdates(false)
        installApproved(e).getOrThrow()
        File(pluginDir, "trust.json").delete()
        reinit(); PluginManager.awaitInitForTests(); idle()
        val vm = newVm()
        val item = vm.untrustedItems.value.single { it.plugin.id == "t2" }
        assertTrue(item.canTrust)
        assertFalse(item.canReinstall)

        // A changed file whose id no repo lists: nothing to reinstall from.
        File(pluginDir, "js-t2.js").writeText("evil()")
        files[repo] = index(); files[official] = index()
        reinit(); PluginManager.awaitInitForTests(); idle()
        val vm2 = newVm()
        val changed = vm2.untrustedItems.value.single { it.plugin.id == "t2" }
        assertFalse(changed.canTrust)
        assertFalse(changed.canReinstall)
    }

    @Test
    fun `update all with no updates is a no-op`() {
        val vm = newVm()
        assertTrue(vm.updates.value.isEmpty())
        vm.updateAll(false); vm.awaitDone(PluginsViewModel.UPDATING_ALL)
        vm.updateAll(true); vm.awaitDone(PluginsViewModel.UPDATING_ALL)
        assertTrue(PluginManager.installed.value.none { it.id.startsWith("t") })
        assertFalse(PluginsViewModel.UPDATING_ALL in vm.busy.value)
    }

    @Test
    fun `update all never installs a third-party update without approval`() = runBlocking {
        val v1 = entry("x", "1.0.0", repo)
        files[repo] = index(v1); files[official] = index()
        PluginManager.checkUpdates(false)
        installApproved(v1).getOrThrow()
        // Unverified (no hash in the index): the update cannot install silently.
        files[repo] = index(entry("x", "2.0.0", repo).copy(sha256 = null))
        PluginManager.checkUpdates(false); idle()
        val vm = newVm()
        assertEquals(setOf("x"), vm.updates.value.keys)

        vm.updateAll(true); vm.awaitDone(PluginsViewModel.UPDATING_ALL)
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "x" }.version)
        assertEquals("x", vm.pendingInstall.value?.id)
    }

    @Test
    fun `update all excludes replace-origin items unless confirmed`() = runBlocking {
        val v1 = entry("x", "1.0.0", repo)
        files[repo] = index(v1); files[official] = index()
        PluginManager.checkUpdates(false)
        installApproved(v1).getOrThrow()
        files[official] = index(entry("x", "2.0.0", official))
        PluginManager.checkUpdates(false); idle()
        val vm = newVm()
        assertEquals(setOf("x"), PluginManager.updateStatus.value.replacesOtherOrigin)

        vm.updateAll(false); vm.awaitDone(PluginsViewModel.UPDATING_ALL)
        assertEquals("1.0.0", PluginManager.installed.value.single { it.id == "x" }.version)

        vm.updateAll(true); vm.awaitDone(PluginsViewModel.UPDATING_ALL)
        assertEquals("2.0.0", PluginManager.installed.value.single { it.id == "x" }.version)
    }

    @Test
    fun `updates count equals the updates tab`() = runBlocking {
        val a = entry("u1", "1.0.0", repo); val b = entry("u2", "1.0.0", repo)
        files[repo] = index(a, b); files[official] = index()
        PluginManager.checkUpdates(false)
        installApproved(a).getOrThrow(); installApproved(b).getOrThrow()
        files[repo] = index(entry("u1", "2.0.0", repo), b)
        PluginManager.checkUpdates(false); idle()
        val vm = newVm()
        assertEquals(setOf("u1"), vm.updates.value.keys)
        assertEquals(vm.updates.value.size, PluginManager.updateStatus.value.updates.size)
        assertEquals(vm.updates.value, PluginManager.updatesAvailable())
    }

    @Test
    fun `a plugin whose preferences throw does not break the list`() = runBlocking {
        val bad = entry("bad", "1.0.0", repo,
            extra = ""","preferences": (function(){ throw new Error("boom"); })()""")
        val ok = entry("ok", "1.0.0", repo)
        files[repo] = index(bad, ok); files[official] = index()
        PluginManager.checkUpdates(false)
        installApproved(ok).getOrThrow()
        installApproved(bad) // may fail to load; must not matter to the list
        idle()
        val vm = newVm(); until(what = "ok listed") { vm.installed.value.any { it.id == "ok" } }
        assertTrue(PluginManager.installed.value.any { it.id == "ok" })
        assertFalse("js-bad" in vm.withSettings.value)
        assertTrue(vm.installed.value.any { it.id == "ok" })
    }
}
