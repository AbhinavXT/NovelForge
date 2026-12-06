package com.abhinavxt.novelforge.data.source.plugin

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.net.Socket

/**
 * Cancelling a search while a plugin's fetch() is in flight goes through Rhino and the bridge:
 * it must end as a cancellation (not a ClassCastException from a checked exception crossing
 * Rhino) and leave the plugin's call lock free.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginCancelBridgeTest {

    @Test
    fun `a cancelled fetch ends as cancellation and frees the plugin`() {
        ServerSocket(0).use { server ->
            val accepted = Collections_synchronizedList()
            val acceptor = Thread { runCatching { while (true) accepted += server.accept() } }.apply { isDaemon = true; start() }
            val script = """
                module.exports = {
                  id: "t", name: "T", version: "1", site: "https://x.test",
                  popularNovels: function () { return []; },
                  searchNovels: function () { fetch("http://127.0.0.1:${server.localPort}/slow"); return []; },
                  parseNovel: function () { return null; },
                  parseChapter: function () { return ""; }
                };
            """.trimIndent()
            val file = File.createTempFile("plugin", ".js").apply { writeText(script); deleteOnExit() }
            val installed = InstalledPlugin("t", "T", "1", "https://x.test", "en", null, null)
            PluginManager.httpForTests = null
            val source = JsPluginSource(installed, file, PluginManager.http)

            runBlocking {
                val search = async(Dispatchers.Default) { source.search("q") }
                delay(700)
                val cancelledAt = System.currentTimeMillis()
                search.cancel()
                try {
                    withTimeout(5_000) { search.await() }
                    fail("expected cancellation")
                } catch (e: CancellationException) {
                    // expected
                }
                assertTrue("took ${System.currentTimeMillis() - cancelledAt}ms", System.currentTimeMillis() - cancelledAt < 3_000)
                assertTrue("not a plain cancellation: ${search.getCompletionExceptionOrNull()}",
                    search.getCompletionExceptionOrNull() is CancellationException)

                // The plugin lock is free: another call completes promptly.
                val popular = withTimeout(3_000) { source.getPopular(1) }
                assertEquals(0, popular.size)
            }
            accepted.forEach { runCatching { it.close() } }
            acceptor.interrupt()
        }
    }

    @Suppress("FunctionName")
    private fun Collections_synchronizedList(): MutableList<Socket> = java.util.Collections.synchronizedList(mutableListOf())
}
