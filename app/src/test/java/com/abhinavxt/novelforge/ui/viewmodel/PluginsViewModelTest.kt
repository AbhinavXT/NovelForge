package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.source.plugin.InstalledPlugin
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.data.source.plugin.RepoPlugin
import com.abhinavxt.novelforge.ui.viewmodel.PluginsViewModel.Companion.filterAvailable
import com.abhinavxt.novelforge.ui.viewmodel.PluginsViewModel.Companion.untrustedItems
import com.abhinavxt.novelforge.ui.viewmodel.PluginsViewModel.Companion.updateAllTargets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginsViewModelTest {
    private fun repo(id: String, lang: String = "en", nsfw: Boolean = false) =
        RepoPlugin(id, id, "1", "site", lang, "u", null, "r", nsfw = nsfw)

    private fun inst(id: String) = InstalledPlugin(id, id, "1", "site", "en", null, null)

    @Test
    fun `available hides nsfw by default and filters by language`() {
        val all = listOf(repo("a"), repo("b", "fr"), repo("c", nsfw = true), repo("d"))
        assertEquals(listOf("a", "b", "d"), filterAvailable(all, setOf(), "", null, false).map { it.id })
        assertEquals(listOf("a", "c", "d"), filterAvailable(all, setOf(), "", "en", true).map { it.id })
        assertEquals(listOf("b"), filterAvailable(all, setOf("a"), "", "fr", true).map { it.id })
        assertEquals(listOf("d"), filterAvailable(all, setOf("a"), "d", "en", false).map { it.id })
    }

    @Test
    fun `untrusted - not approved can be trusted, file changed only reinstalled when listed`() {
        val items = untrustedItems(
            listOf(inst("a"), inst("b"), inst("c")),
            mapOf("a" to PluginManager.REASON_NOT_APPROVED, "b" to PluginManager.REASON_FILE_CHANGED, "c" to PluginManager.REASON_FILE_CHANGED),
            setOf("b"),
        )
        assertTrue(items[0].canTrust); assertFalse(items[0].canReinstall)
        assertFalse(items[1].canTrust); assertTrue(items[1].canReinstall)
        assertFalse(items[2].canTrust); assertFalse(items[2].canReinstall)
    }

    @Test
    fun `update all skips origin-switching updates unless confirmed`() {
        val ups = mapOf("a" to repo("a"), "b" to repo("b"))
        assertEquals(listOf("a"), updateAllTargets(ups, setOf("b"), false).map { it.id })
        assertEquals(listOf("a", "b"), updateAllTargets(ups, setOf("b"), true).map { it.id })
    }

    private fun repoAt(id: String, from: String) = RepoPlugin(id, id, "1", "site", "en", "u", null, from)

    @Test
    fun `reinstall prefers the plugin's own origin and flags a different one`() {
        val own = repoAt("a", "https://x/index.json")
        val official = repoAt("a", PluginManager.OFFICIAL_REPO)
        val p = InstalledPlugin("a", "a", "1", "site", "en", null, null, repo = "https://x/index.json")
        assertEquals(own, PluginsViewModel.reinstallEntry(p, listOf(official, own)))
        // Only the official entry exists: it is returned, but its repo differs, so the VM asks first.
        val picked = PluginsViewModel.reinstallEntry(p, listOf(official))!!
        assertTrue(picked.repo != p.repo)
        // A file install (repo == null) never matches a repository entry silently.
        assertTrue(PluginsViewModel.reinstallEntry(p.copy(repo = null), listOf(own))!!.repo != null)
    }

    @Test
    fun `duplicate names get the site host, unique names are untouched`() {
        val names = listOf("NovelFull", "NovelFull", "Royal Road")
        assertEquals("NovelFull (novelfull.net)", PluginsViewModel.displayName("NovelFull", "https://www.novelfull.net/x", names))
        assertEquals("Royal Road", PluginsViewModel.displayName("Royal Road", "https://royalroad.com", names))
    }

    @Test
    fun `repo errors split into url, host and reason`() {
        val e = PluginsViewModel.parseRepoErrors(listOf("https://ex.com/a/index.json: timeout: slow", "weird"))
        assertEquals(RepoError("https://ex.com/a/index.json", "ex.com", "No connection"), e[0])
        assertEquals("Couldn't load", e[1].reason)
    }

    @Test
    fun `incompatible entries stay listed but are flagged, compatible ones are not`() {
        val future = repo("f").copy(api = 99)
        val listed = filterAvailable(listOf(future, repo("ok")), emptySet(), "", null, false)
        assertEquals(listOf("f", "ok"), listed.map { it.id })
        assertTrue(listed[0].incompatible)
        assertFalse(listed[1].incompatible)
    }

    @Test
    fun `removing a repo drops only its error`() {
        val e = listOf(RepoError("a", "a", "x"), RepoError("b", "b", "y"))
        assertEquals(listOf(e[1]), PluginsViewModel.withoutRepo(e, "a"))
    }

    @Test
    fun `names are counted over installed plus all entries, once per id`() {
        val all = listOf(repo("a").copy(name = "NovelFull"), repo("b").copy(name = "NovelFull"), repo("c").copy(name = "Other"))
        val names = PluginsViewModel.knownNames(listOf(inst("a").copy(name = "NovelFull")), all)
        assertEquals(2, names.count { it == "NovelFull" })
        assertEquals(1, PluginsViewModel.knownNames(listOf(inst("c").copy(name = "Other")), all).count { it == "Other" })
    }

    @Test
    fun `friendly reasons and host without port or userinfo`() {
        assertEquals("Not found (404)", PluginsViewModel.friendlyReason("HTTP 404"))
        assertEquals("Server error (503)", PluginsViewModel.friendlyReason("HTTP 503"))
        assertEquals("No connection", PluginsViewModel.friendlyReason("Unable to resolve host \"x\""))
        assertEquals("Not a valid plugin index", PluginsViewModel.friendlyReason("Expected BEGIN_ARRAY but was STRING"))
        val names = listOf("A", "A")
        assertEquals("A (h.io)", PluginsViewModel.displayName("A", "http://u@www.h.io:81/", names))
    }
}
