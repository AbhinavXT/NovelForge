package com.abhinavxt.novelforge.data.tts.export

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class LowMemoryResumerTest {
    private val scope = CoroutineScope(Dispatchers.Default)

    @Test fun `resumes once after the reader stays quiet`() = runBlocking {
        val n = AtomicInteger()
        val r = LowMemoryResumer(scope, 100) { n.incrementAndGet() }
        r.onPlaying(false); r.onPlaying(false)
        delay(400)
        assertEquals(1, n.get())
    }

    @Test fun `playing again cancels the pending resume`() = runBlocking {
        val n = AtomicInteger()
        val r = LowMemoryResumer(scope, 200) { n.incrementAndGet() }
        r.onPlaying(false); delay(50); r.onPlaying(true)
        delay(400)
        assertEquals(0, n.get())
    }
}
