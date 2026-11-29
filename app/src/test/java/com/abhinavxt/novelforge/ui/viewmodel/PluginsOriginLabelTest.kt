package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.source.plugin.InstalledPlugin
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.ui.viewmodel.PluginsViewModel.Companion.originLabel
import com.abhinavxt.novelforge.ui.viewmodel.PluginsViewModel.Companion.repoTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginsOriginLabelTest {
    private fun p(repo: String?, scriptUrl: String? = "https://s/x.js") =
        InstalledPlugin("a", "a", "1", "site", "en", null, scriptUrl, repo = repo)

    @Test
    fun `official and bundled show nothing, third party shows host, file shows From file`() {
        assertNull(originLabel(p(PluginManager.OFFICIAL_REPO)))
        assertNull(originLabel(p(PluginManager.BUNDLED, null)))
        assertEquals("Third-party · example.org", originLabel(p("https://example.org:8080/a/index.json")))
        assertEquals("From file", originLabel(p(null, null)))
        assertNull(originLabel(p(null)))
    }

    @Test
    fun `repo title is the host without www`() {
        assertEquals("example.org", repoTitle("https://www.example.org/x/index.json"))
        assertEquals("raw.githubusercontent.com", repoTitle(PluginManager.OFFICIAL_REPO))
    }
}
