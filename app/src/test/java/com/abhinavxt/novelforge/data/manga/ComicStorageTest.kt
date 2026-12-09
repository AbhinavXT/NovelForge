package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.worker.MangaMovePlan
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ComicStorageTest {
    @get:Rule val tmp = TemporaryFolder()

    @After fun reset() = MangaPaths.configureRoot(null)

    @Test fun `shrink target keeps aspect and skips small or off`() {
        assertEquals(1080 to 1620, PageShrink.shrinkTarget(2160, 3240, 1080))
        assertNull(PageShrink.shrinkTarget(1080, 1600, 1080))
        assertNull(PageShrink.shrinkTarget(2000, 3000, 0))
        assertNull(PageShrink.shrinkTarget(0, 10, 1080))
    }

    @Test fun `sample size is a power of two that keeps the target width`() {
        assertEquals(1, PageShrink.sampleSizeFor(1500, 1080))
        assertEquals(2, PageShrink.sampleSizeFor(2200, 1080))
        assertEquals(4, PageShrink.sampleSizeFor(4400, 1080))
    }

    @Test fun `candidate skips gif unknown and tall strips`() {
        assertNull(PageShrink.candidate("gif", 3000, 3000, 1080))
        assertNull(PageShrink.candidate(null, 3000, 3000, 1080))
        assertNull(PageShrink.candidate("jpg", 3000, 20_000, 1080))
        assertEquals(1080 to 1080, PageShrink.candidate("png", 3000, 3000, 1080))
    }

    @Test fun `renamed extension`() {
        assertEquals("0001.webp", PageShrink.renamedTo("0001.jpg", "webp"))
        assertEquals("a.webp", PageShrink.renamedTo("a", "webp"))
    }

    @Test fun `root defaults to internal and follows configureRoot`() {
        val files = tmp.newFolder("files")
        assertEquals(File(files, "manga"), MangaPaths.root(files))
        val sd = File(tmp.newFolder("sd"), "manga")
        MangaPaths.configureRoot(sd)
        assertEquals(sd, MangaPaths.root(files))
        assertEquals(File(sd.canonicalFile, "js-x"), MangaPaths.dirFor(files, "js-x"))
    }

    @Test fun `imported comics stay on internal storage`() {
        val files = tmp.newFolder("files")
        MangaPaths.configureRoot(File(tmp.newFolder("sd"), "manga"))
        assertEquals(File(File(files, "manga").canonicalFile, "local_ab12"), MangaPaths.dirFor(files, "local_ab12"))
    }

    @Test fun `availability needs the volume folder to exist`() {
        val base = tmp.newFolder("sd")
        assertTrue(MangaPaths.isAvailable(null))
        assertTrue(MangaPaths.isAvailable(File(base, "manga")))
        base.deleteRecursively()
        assertFalse(MangaPaths.isAvailable(File(base, "manga")))
    }

    private fun page(root: File, rel: String, bytes: Int) = File(root, rel).apply { parentFile.mkdirs(); writeBytes(ByteArray(bytes) { 7 }) }

    @Test fun `plan skips staging and imported books`() {
        val src = tmp.newFolder("src")
        page(src, "js-a/r/k1/0001.jpg", 10)
        page(src, "js-a/r/k1/0002.jpg", 20)
        page(src, "local_x/r/k/0001.jpg", 5)
        page(src, ".staging/remote/a.part", 5)
        val plan = MangaMovePlan.plan(src)
        assertEquals(listOf("js-a/r/k1/0001.jpg", "js-a/r/k1/0002.jpg"), plan.map { it.rel.replace(File.separatorChar, '/') })
    }

    @Test fun `copy verify then delete moves everything and is idempotent`() {
        val src = tmp.newFolder("src"); val dst = tmp.newFolder("dst")
        page(src, "js-a/r/k/0001.jpg", 10); page(src, "js-b/r/k/0001.jpg", 30)
        val items = MangaMovePlan.plan(src)
        assertEquals(40L, MangaMovePlan.bytesToCopy(items, dst))
        items.forEach { MangaMovePlan.copyVerified(File(src, it.rel), dst, it) }
        assertTrue(MangaMovePlan.verified(items, dst))
        assertEquals(0L, MangaMovePlan.bytesToCopy(items, dst))
        items.forEach { MangaMovePlan.copyVerified(File(src, it.rel), dst, it) } // resume: no-op
        assertEquals(0, MangaMovePlan.deleteVerifiedSources(items, src, dst))
        assertEquals(0, MangaMovePlan.plan(src).size)
        assertTrue(MangaMovePlan.verified(items, dst))
        assertEquals(0, MangaMovePlan.deleteVerifiedSources(items, src, dst)) // idempotent
    }

    @Test fun `source file is kept when its copy is missing or wrong size`() {
        val src = tmp.newFolder("src"); val dst = tmp.newFolder("dst")
        page(src, "js-a/r/k/0001.jpg", 10); page(src, "js-a/r/k/0002.jpg", 10)
        val items = MangaMovePlan.plan(src)
        MangaMovePlan.copyVerified(File(src, items[0].rel), dst, items[0])
        page(dst, items[1].rel, 3) // truncated copy
        assertFalse(MangaMovePlan.verified(items, dst))
        assertEquals(1, MangaMovePlan.deleteVerifiedSources(items, src, dst))
        assertTrue(File(src, items[1].rel).isFile)
        assertFalse(File(src, items[0].rel).exists())
    }

    @Test fun `interrupted partial copy is not treated as done and is retried`() {
        val src = tmp.newFolder("src"); val dst = tmp.newFolder("dst")
        page(src, "js-a/r/k/0001.jpg", 10)
        val item = MangaMovePlan.plan(src).single()
        page(dst, item.rel + MangaMovePlan.PART_SUFFIX, 4)
        assertFalse(MangaMovePlan.isCopied(item, dst))
        MangaMovePlan.copyVerified(File(src, item.rel), dst, item)
        assertTrue(MangaMovePlan.isCopied(item, dst))
    }

    @Test fun `discard removes copies and leaves the source`() {
        val src = tmp.newFolder("src"); val dst = tmp.newFolder("dst")
        page(src, "js-a/r/k/0001.jpg", 10)
        val items = MangaMovePlan.plan(src)
        MangaMovePlan.copyVerified(File(src, items[0].rel), dst, items[0])
        MangaMovePlan.discardCopies(items, dst)
        assertEquals(0, dst.walkTopDown().count { it.isFile })
        assertTrue(File(src, items[0].rel).isFile)
    }

    @Test fun `overlapping roots are detected`() {
        val a = tmp.newFolder("a")
        assertTrue(MangaMovePlan.overlaps(a, File(a, "inner")))
        assertTrue(MangaMovePlan.overlaps(a, a))
        assertFalse(MangaMovePlan.overlaps(a, tmp.newFolder("b")))
    }
}
