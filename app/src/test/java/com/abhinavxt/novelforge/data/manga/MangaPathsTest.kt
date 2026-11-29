package com.abhinavxt.novelforge.data.manga

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MangaPathsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `normal ids are used unchanged`() {
        val root = tmp.root
        for (id in listOf("local_ab12cd34", "js-foo_123", "a.b-c", "9")) {
            assertEquals(File(MangaPaths.root(root).canonicalFile, id), MangaPaths.dirFor(root, id))
        }
    }

    @Test
    fun `unsafe ids are hashed and stay under manga`() {
        val root = tmp.root
        val mangaRoot = MangaPaths.root(root).canonicalFile
        val unsafe = listOf("../x", "a/../../b", "/abs", "..", ".", ".staging", "", "x".repeat(300), "a\\b")
        for (id in unsafe) {
            val dir = MangaPaths.dirFor(root, id)
            assertEquals(mangaRoot, dir.parentFile)
            assertTrue(dir.name.startsWith("h_"))
            assertEquals(dir, MangaPaths.dirFor(root, id)) // stable
        }
        assertTrue(MangaPaths.dirFor(root, "../x") != MangaPaths.dirFor(root, "../y"))
    }

    @Test
    fun `deleteBookFiles never deletes outside manga`() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val victim = File(ctx.filesDir, "victim").apply { mkdirs(); File(this, "keep.txt").writeText("x") }
        MangaImporter.deleteBookFiles(ctx, "../victim")
        assertTrue(File(victim, "keep.txt").exists())
        val own = MangaPaths.dirFor(ctx.filesDir, "../victim").apply { mkdirs(); File(this, "p.jpg").writeText("x") }
        MangaImporter.deleteBookFiles(ctx, "../victim")
        assertTrue(!own.exists())
    }

    @Test
    fun `sizeOf sums nested files and is zero for a missing dir`() {
        val dir = MangaPaths.dirFor(tmp.root, "js-x")
        File(dir, "r/c1").mkdirs()
        File(dir, "a.jpg").writeBytes(ByteArray(10))
        File(dir, "r/c1/b.jpg").writeBytes(ByteArray(5))
        assertEquals(15L, MangaPaths.sizeOf(dir))
        assertEquals(0L, MangaPaths.sizeOf(File(tmp.root, "nope")))
    }
}
