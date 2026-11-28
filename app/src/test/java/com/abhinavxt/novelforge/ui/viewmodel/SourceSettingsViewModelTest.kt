package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.source.plugin.MemoryPluginPrefStore
import com.abhinavxt.novelforge.data.source.plugin.PluginPrefOption
import com.abhinavxt.novelforge.data.source.plugin.PluginPrefType
import com.abhinavxt.novelforge.data.source.plugin.PluginPreference
import com.abhinavxt.novelforge.data.source.plugin.PluginPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceSettingsViewModelTest {

    private val declared = listOf(
        PluginPreference("host", PluginPrefType.TEXT, "Host", null, "a.com"),
        PluginPreference("hd", PluginPrefType.SWITCH, "HD", "Larger covers", false),
        PluginPreference(
            "lang", PluginPrefType.SELECT, "Language", null, "en",
            listOf(PluginPrefOption("English", "en"), PluginPrefOption("French", "fr")),
        ),
    )

    private class Target(
        override val name: String,
        private val prefs: PluginPreferences?,
    ) : SourceSettingsTarget {
        var reloads = 0
        override fun preferences() = prefs
        override fun reload() { reloads++ }
    }

    private fun vm(target: SourceSettingsTarget?, id: String = "s") = SourceSettingsViewModel(
        sourceId = id,
        lookup = { if (it == "s") target else null },
        io = Dispatchers.Unconfined,
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

    private fun target() = Target("Src", PluginPreferences(declared, MemoryPluginPrefStore()))

    private fun SourceSettingsViewModel.ready() = state.value as SourceSettingsState.Ready

    @Test
    fun `loads declared preferences with defaults`() {
        val s = vm(target()).ready()
        assertEquals("Src", s.sourceName)
        assertEquals(listOf<Any>("a.com", false, "en"), s.items.map { it.value })
        assertTrue(s.items.none { it.customised })
    }

    @Test
    fun `unknown source is an error`() {
        assertTrue(vm(null, id = "x").state.value is SourceSettingsState.Error)
    }

    @Test
    fun `plugin that fails to load is an error`() {
        assertTrue(vm(Target("Src", null)).state.value is SourceSettingsState.Error)
    }

    @Test
    fun `no declared preferences gives an empty ready state`() {
        val t = Target("Src", PluginPreferences(emptyList(), MemoryPluginPrefStore()))
        assertTrue(vm(t).ready().items.isEmpty())
    }

    @Test
    fun `setting a value updates state and reloads the plugin`() {
        val t = target()
        val m = vm(t)
        m.setValue("hd", true)
        m.setValue("lang", "fr")
        val items = m.ready().items
        assertEquals(true, items[1].value)
        assertTrue(items[1].customised)
        assertEquals("fr", items[2].value)
        assertEquals(2, t.reloads)
    }

    @Test
    fun `illegal value is rejected with a message and no reload`() {
        val t = target()
        val m = vm(t)
        m.setValue("lang", "de")
        m.setValue("hd", "yes")
        m.setValue("nope", "x")
        assertEquals(0, t.reloads)
        assertEquals("a.com", m.ready().items[0].value)
        assertNotNull(m.message.value)
        m.messageShown()
        assertEquals(null, m.message.value)
    }

    @Test
    fun `reset restores defaults and reloads`() {
        val t = target()
        val m = vm(t)
        m.setValue("host", "b.com")
        m.resetToDefaults()
        assertEquals("a.com", m.ready().items[0].value)
        assertTrue(m.ready().items.none { it.customised })
        assertEquals(2, t.reloads)
    }
}
