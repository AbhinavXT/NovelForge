package com.abhinavxt.novelforge.data.manga

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.worker.MangaMovePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ComicStorageSafetyTest {
    @get:Rule val tmp = TemporaryFolder()

    @After fun reset() { RemoteChapterDownloader.endMove(); RemoteChapterDownloader.resetLocksForTests() }

    @Test fun `beginMove cancelled mid-wait does not leave the gate set`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val d = RemoteChapterDownloader(tmp.newFolder("files"), db)
            RemoteChapterDownloader.registerSessionForTests(d, "n", "c")
            val job = async(Dispatchers.Default) { RemoteChapterDownloader.beginMove(60_000) }
            delay(600)
            assertTrue(RemoteChapterDownloader.isMoving())
            job.cancel()
            try { job.await() } catch (_: CancellationException) {}
            assertFalse(RemoteChapterDownloader.isMoving())
        } finally { db.close() }
    }

    @Test fun `vanished source is skipped not failed`() {
        val src = tmp.newFolder("src"); val dst = tmp.newFolder("dst")
        File(src, "js-a/r/k").mkdirs()
        File(src, "js-a/r/k/0001.jpg").writeBytes(ByteArray(10))
        File(src, "js-a/r/k/0002.jpg").writeBytes(ByteArray(10))
        val items = MangaMovePlan.plan(src)
        File(src, items[0].rel).delete()
        assertFalse(MangaMovePlan.copyOrSkip(File(src, items[0].rel), dst, items[0]))
        assertTrue(MangaMovePlan.copyOrSkip(File(src, items[1].rel), dst, items[1]))
        assertFalse(File(dst, items[0].rel).exists())
        assertTrue(MangaMovePlan.isCopied(items[1], dst))
    }

    @Test fun `switching to internal is blocked when the card is missing`() {
        assertTrue(MangaMovePlan.switchBlockedByMissingCard("/sd", rootAvailable = false))
        assertFalse(MangaMovePlan.switchBlockedByMissingCard("/sd", rootAvailable = true))
        assertFalse(MangaMovePlan.switchBlockedByMissingCard(null, rootAvailable = false))
    }

    @Test fun `pixel budget keeps the original of huge pages`() {
        assertNull(PageShrink.candidate("jpg", 2100, 16_384, 1080))
        assertEquals(1080 to 1472, PageShrink.candidate("jpg", 4400, 6000, 1080))
    }

    @Test fun `animated webp is detected`() {
        fun webp(flags: Int) = tmp.newFile().apply {
            val b = ByteArray(30)
            "RIFF".toByteArray().copyInto(b, 0); "WEBP".toByteArray().copyInto(b, 8); "VP8X".toByteArray().copyInto(b, 12)
            b[20] = flags.toByte(); writeBytes(b)
        }
        assertTrue(PageShrink.isAnimatedWebp(webp(0x02)))
        assertFalse(PageShrink.isAnimatedWebp(webp(0x10)))
    }
}
