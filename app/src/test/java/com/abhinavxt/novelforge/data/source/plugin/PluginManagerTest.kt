package com.abhinavxt.novelforge.data.source.plugin

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.source.SourceManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * PluginManager against the real bundled assets, on a fresh install.
 *
 * PluginManager and SourceManager are process-wide singletons; each test
 * resets them (resetForTests) because Robolectric gives every test a fresh
 * app with its own files directory.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginManagerTest {

    private fun script(id: String) = """
        module.exports = {
          id: "$id", name: "Test $id", version: "1.0.0", site: "https://example.test",
          popularNovels: function () { return []; },
          searchNovels: function () { return []; },
          parseNovel: function () { return null; },
          parseChapter: function () { return ""; }
        };
    """.trimIndent()

    @After
    fun reset() = PluginManager.resetForTests()

    @Test
    fun `first-party plugins that moved to the repository keep their ids and can't be taken over`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        PluginManager.init(context)
        // No longer in the APK.
        assertNull(SourceManager.getSource("qfmtl"))
        for ((id, sourceId) in PluginManager.OFFICIAL_ONLY) {
            assertTrue("$id: $sourceId must be a legacy source", sourceId in PluginManager.LEGACY_SOURCES)
        }
        val takeover = installFileApproved(script("fanmtl"))
        assertTrue(takeover.exceptionOrNull()!!.message!!, takeover.exceptionOrNull()!!.message!!.contains("built-in"))
    }

    @Test
    fun `bundled plugins install safely and can't be taken over`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        PluginManager.init(context)
        val dir = File(context.filesDir, "plugins")
        val royalRoadFile = File(dir, "royalroad.js")

        // Bundled plugins install under their legacy source ids, files named after them.
        installBundled("royalroad")
        installBundled("wuxiaclick")
        assertTrue("royalroad should be a plugin source", SourceManager.getSource("royalroad") is JsPluginSource)
        assertTrue(royalRoadFile.isFile)
        assertNotNull(SourceManager.getSource("qwclick"))
        val original = royalRoadFile.readText()

        // A script from a file can't use a built-in id.
        val takeover = installFileApproved(script("royalroad"))
        assertTrue(takeover.isFailure)
        assertTrue(takeover.exceptionOrNull()!!.message!!, takeover.exceptionOrNull()!!.message!!.contains("built-in"))
        assertEquals(original, royalRoadFile.readText())
        assertEquals("royalroad", (SourceManager.getSource("royalroad") as JsPluginSource).plugin.id)

        // A look-alike id gets its own source and its own file.
        val lookAlike = installFileApproved(script("RoyalRoad")).getOrThrow()
        assertEquals("js-royalroad", lookAlike.sourceId)
        assertNull(lookAlike.legacySourceId)
        assertTrue(File(dir, "js-royalroad.js").isFile)
        assertEquals("built-in script untouched", original, royalRoadFile.readText())
        assertEquals("royalroad", (SourceManager.getSource("royalroad") as JsPluginSource).plugin.id)

        // Removing the look-alike leaves the built-in alone.
        PluginManager.uninstall("RoyalRoad").getOrThrow()
        assertNull(SourceManager.getSource("js-royalroad"))
        assertEquals(original, royalRoadFile.readText())
        assertNotNull(SourceManager.getSource("royalroad"))
    }

    private fun context() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `a fresh install has no extensions, only available ones`() = runBlocking {
        PluginManager.init(context())
        PluginManager.awaitInitForTests()
        assertTrue(PluginManager.installed.value.isEmpty())
        assertTrue(SourceManager.getAllSources().isEmpty())
        assertNull(SourceManager.getDefaultSource())
        assertTrue(PluginManager.available.value.any { it.id == "royalroad" })
    }

    @Test
    fun `an installed bundled plugin still updates to the bundled version`() = runBlocking {
        PluginManager.init(context())
        val shipped = installBundled("royalroad").version
        val record = File(context().filesDir, "plugins/installed.json")
        record.writeText(record.readText().replace("\"version\":\"$shipped\"", "\"version\":\"0.1.0\""))
        PluginManager.resetForTests()
        PluginManager.init(context())
        assertEquals(shipped, PluginManager.installed.value.single().version)
    }

    @Test
    fun `library novels bring back their bundled source unless it was removed`() = runBlocking {
        PluginManager.init(context())
        PluginManager.installForLibrary(listOf("local", "rnf"))
        assertTrue(PluginManager.installed.value.isEmpty())

        PluginManager.installForLibrary(listOf("rr"))
        assertEquals(listOf("royalroad"), PluginManager.installed.value.map { it.id })
        assertNotNull(SourceManager.getSource("royalroad"))

        PluginManager.uninstall("royalroad").getOrThrow()
        PluginManager.installForLibrary(listOf("rr"))
        assertTrue(PluginManager.installed.value.isEmpty())
        assertNull(SourceManager.getSource("royalroad"))
    }

    @Test
    fun `the last source can be uninstalled`() = runBlocking {
        PluginManager.init(context())
        installBundled("royalroad")
        PluginManager.uninstall("royalroad").getOrThrow()
        assertTrue(SourceManager.getAllSources().isEmpty())
    }
}
