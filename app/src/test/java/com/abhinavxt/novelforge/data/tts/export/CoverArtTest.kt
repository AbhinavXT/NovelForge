package com.abhinavxt.novelforge.data.tts.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CoverArtTest {
    private fun png(w: Int, h: Int): ByteArray {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    @Test fun largeImageScaledToThousand() {
        val jpg = CoverArt.fromBytes(png(2400, 1200))!!
        assertEquals(0xFF, jpg[0].toInt() and 0xFF); assertEquals(0xD8, jpg[1].toInt() and 0xFF)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpg, 0, jpg.size, o)
        assertEquals(1000, o.outWidth); assertEquals(500, o.outHeight)
    }

    @Test fun smallImageKeptAtSize() {
        val jpg = CoverArt.fromBytes(png(300, 450))!!
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpg, 0, jpg.size, o)
        assertEquals(300, o.outWidth); assertEquals(450, o.outHeight)
    }

    @Test fun badInputGivesNull() {
        assertNull(CoverArt.fromBytes(null)); assertNull(CoverArt.fromBytes(ByteArray(0)))
        assertNull(CoverArt.fromPath("https://example.com/c.jpg")); assertNull(CoverArt.fromPath("/nonexistent/x.png"))
    }

    @Test fun fromPathReadsLocalFile() {
        val f = java.io.File.createTempFile("cov", ".png").apply { writeBytes(png(50, 50)); deleteOnExit() }
        assertNotNull(CoverArt.fromPath(f.absolutePath)); assertTrue(CoverArt.fromPath("file://" + f.absolutePath) != null)
    }

    @Test fun transparentPngProducesJpeg() {
        val jpg = CoverArt.fromBytes(png(64, 64))!!
        assertEquals(0xFF, jpg[0].toInt() and 0xFF); assertEquals(0xD8, jpg[1].toInt() and 0xFF)
    }
}
