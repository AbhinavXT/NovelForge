package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.source.plugin.MemoryPluginPrefStore
import com.abhinavxt.novelforge.data.source.plugin.PluginPrefOption
import com.abhinavxt.novelforge.data.source.plugin.PluginPrefType
import com.abhinavxt.novelforge.data.source.plugin.PluginPreference
import com.abhinavxt.novelforge.data.source.plugin.PluginPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
        var onReload: (Int) -> Unit = {}
        override fun preferences() = prefs
        override fun reload() {
            reloads++
            onReload(reloads)
        }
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

    @Test
    fun `two rapid changes end showing the latest value`() {
        val t = target()
        // The first reload is slow, so without serialisation its snapshot would land last.
        t.onReload = { n -> if (n == 1) Thread.sleep(200) }
        val m = SourceSettingsViewModel(
            sourceId = "s",
            lookup = { t },
            io = Dispatchers.IO,
            scope = CoroutineScope(Dispatchers.Default),
        )
        waitFor { m.state.value is SourceSettingsState.Ready }
        m.setValue("lang", "fr")
        m.setValue("lang", "en")
        // Optimistic: the UI already shows the newest value.
        assertEquals("en", m.ready().items[2].value)
        waitFor { t.reloads == 2 }
        Thread.sleep(100)
        assertEquals("en", m.ready().items[2].value)
        assertTrue(!m.ready().items[2].customised || m.ready().items[2].value == "en")
    }

    @Test
    fun `reload failure keeps settings visible and reports the error`() {
        val t = target()
        t.onReload = { throw IllegalStateException("boom") }
        val m = vm(t)
        m.setValue("hd", true)
        val s = m.ready()
        assertEquals(true, s.items[1].value)
        assertEquals("boom", m.message.value)
    }

    @Test
    fun `source that disappears reports an error instead of writing`() {
        val t = target()
        var present: SourceSettingsTarget? = t
        val m = SourceSettingsViewModel(
            sourceId = "s",
            lookup = { present },
            io = Dispatchers.Unconfined,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        present = null
        m.setValue("host", "b.com")
        assertNotNull(m.message.value)
        assertEquals(0, t.reloads)
        assertEquals(null, t.preferences()!!.get("host").takeIf { t.preferences()!!.isCustomised("host") })
    }

    private fun waitFor(timeoutMs: Long = 5000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `setting the current value does not reload`() {
        val t = target()
        val m = vm(t)
        m.setValue("hd", false)
        m.setValue("lang", "en")
        assertEquals(0, t.reloads)
    }

    @Test
    fun `a real change announces the source once and an unchanged one does not`() {
        val seen = mutableListOf<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            com.abhinavxt.novelforge.data.source.SourceManager.sourceChanges.collect { seen += it }
        }
        val m = vm(target())
        m.setValue("hd", false)
        assertTrue(seen.isEmpty())
        m.setValue("hd", true)
        assertEquals(listOf("s"), seen)
        job.cancel()
    }
}
