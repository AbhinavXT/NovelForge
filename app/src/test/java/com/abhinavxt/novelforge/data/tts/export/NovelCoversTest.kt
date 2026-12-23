package com.abhinavxt.novelforge.data.tts.export

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class NovelCoversTest {
    private fun png(): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun resolve(path: String?, fetch: suspend (String) -> ByteArray?) = runBlocking { NovelCovers.resolve(path, fetch) }

    @Test fun `remote url is fetched and converted to a jpeg`() {
        val asked = mutableListOf<String>()
        val jpg = resolve("https://x.test/c.png") { asked += it; png() }
        assertEquals(listOf("https://x.test/c.png"), asked)
        assertNotNull(jpg); assertEquals(0xFF, jpg!![0].toInt() and 0xFF)
    }

    @Test fun `local file never touches the fetcher`() {
        val f = File.createTempFile("cover", ".png").apply { writeBytes(png()); deleteOnExit() }
        assertNotNull(resolve(f.absolutePath) { error("must not fetch") })
    }

    @Test fun `fetch failure means no cover`() {
        assertNull(resolve("https://x.test/c.png") { null })
        assertNull(resolve("https://x.test/c.png") { throw java.io.IOException("offline") })
    }

    @Test fun `blank path and unknown scheme give no cover`() {
        assertNull(resolve(null) { error("no") })
        assertNull(resolve("") { error("no") })
        assertNull(resolve("content://x/y") { error("no") })
    }
}
