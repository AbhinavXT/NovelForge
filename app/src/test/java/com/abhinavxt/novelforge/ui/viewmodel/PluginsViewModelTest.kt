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
}
