package com.abhinavxt.novelforge.data.source.plugin

import android.app.Application
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InterruptedIOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * A plugin's fetch() must stop when its thread is interrupted (a cancelled or timed-out search),
 * not sit in a socket read until the 30 s read timeout and its retries run out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginFetchCancelTest {

    @Test
    fun interruptingTheCallerCancelsAStalledRequest() {
        ServerSocket(0).use { server ->
            val accepted = mutableListOf<Socket>()
            // Accepts and never answers.
            val acceptor = thread(isDaemon = true) {
                runCatching { while (true) accepted += server.accept() }
            }
            PluginManager.httpForTests = null
            val failure = AtomicReference<Throwable?>()
            var finishedAt = 0L
            val caller = thread {
                try {
                    PluginManager.http.execute(
                        PluginRequest("http://127.0.0.1:${server.localPort}/search", "GET", emptyMap(), null)
                    )
                } catch (e: Throwable) {
                    failure.set(e)
                } finally {
                    finishedAt = System.currentTimeMillis()
                }
            }
            Thread.sleep(500)
            val interruptedAt = System.currentTimeMillis()
            caller.interrupt()
            caller.join(5_000)

            assertTrue("caller still blocked", !caller.isAlive)
            assertTrue("got ${failure.get()}", failure.get() is InterruptedIOException)
            assertTrue("took ${finishedAt - interruptedAt}ms", finishedAt - interruptedAt < 1_000)
            accepted.forEach { runCatching { it.close() } }
            acceptor.interrupt()
        }
    }
}
