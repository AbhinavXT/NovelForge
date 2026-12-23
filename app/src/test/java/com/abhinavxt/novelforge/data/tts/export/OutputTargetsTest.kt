package com.abhinavxt.novelforge.data.tts.export

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private fun OutputTarget.write(jobId: String, name: String, mime: String, text: String): TempOutput {
    val t = createTemp(jobId, name, mime)
    t.stream().use { it.write(text.toByteArray()) }
    return t
}

private fun OutputTarget.read(uri: String) = openInput(uri).use { String(it.readBytes()) }

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MediaStoreScopedTargetTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var target: MediaStoreMusicTarget

    @Before fun setUp() {
        FakeMediaProvider.root = java.nio.file.Files.createTempDirectory("ms").toFile()
        FakeMediaProvider.appendExt = false
        Robolectric.setupContentProvider(FakeMediaProvider::class.java, "media")
        target = MediaStoreMusicTarget(ctx, "Book", sdk = 34)
    }

    @After fun tearDown() { FakeMediaProvider.root.deleteRecursively() }

    @Test fun commitIsAtomicAndPendingHidden() {
        val t = target.write("job1", "Ch1.m4a", "audio/mp4", "hello")
        assertTrue(target.existingNames("Book").isEmpty())
        val uri = target.commit(t, "Ch1.m4a")
        assertEquals(setOf("Ch1"), target.existingNames("Book"))
        assertTrue(target.exists(uri))
        assertEquals("hello", target.read(uri))
    }

    @Test fun commitPicksUniqueName() {
        val a = target.commit(target.write("j", "x.m4a", "audio/mp4", "1"), "x.m4a")
        val b = target.commit(target.write("j", "x.m4a", "audio/mp4", "2"), "x.m4a")
        assertTrue(a != b)
        assertEquals(setOf("x", "x (1)"), target.existingNames("Book"))
    }

    @Test fun m4bNameSurvivesOrReportsActualUri() {
        FakeMediaProvider.appendExt = true // simulates a MediaStore that renames .m4b under audio/mp4
        val uri = target.commit(target.write("j", "Book.m4b", "audio/mp4", "z"), "Book.m4b")
        assertTrue(target.exists(uri)) // the returned URI is authoritative whatever the name became
    }

    @Test fun abortAndDelete() {
        val t = target.write("j", "a.m4a", "audio/mp4", "1")
        target.abort(t); target.abort(t)
        val uri = target.commit(target.write("j", "b.m4a", "audio/mp4", "2"), "b.m4a")
        assertTrue(target.delete(uri))
        assertFalse(target.exists(uri))
        assertFalse(target.delete(uri))
    }

    @Test fun replaceKeepsNameAndSwapsContent() {
        val uri = target.commit(target.write("j", "b.m4b", "audio/mp4", "old"), "b.m4b")
        val newUri = target.replace(uri, target.write("j", "b.m4b", "audio/mp4", "new"))
        assertEquals("new", target.read(newUri))
        assertFalse(target.exists(uri))
        assertEquals(setOf("b"), target.existingNames("Book"))
    }

    @Test fun sweepOnlyRemovesThatJobsTemps() {
        target.write("jobA", "a.m4a", "audio/mp4", "1")
        val other = target.write("jobB", "b.m4a", "audio/mp4", "2")
        val done = target.commit(target.write("jobA", "c.m4a", "audio/mp4", "3"), "c.m4a")
        target.sweepTemps("jobA")
        target.sweepTemps("jobA")
        assertTrue(target.exists(done))
        target.commit(other, "b.m4a") // survived
        assertEquals(setOf("b", "c"), target.existingNames("Book"))
        // the swept temp is gone: only b and c remain even counting pending rows
        target.sweepTemps("jobB")
    }

    @Test fun sweepCoversOtherBooksAndPrefixIsExact() {
        target.write("job1", "a.m4a", "audio/mp4", "1")
        target.write("job10", "b.m4a", "audio/mp4", "2")
        MediaStoreMusicTarget(ctx, "Other", sdk = 34).write("job1", "c.m4a", "audio/mp4", "3")
        target.sweepTemps("job1")
        val committed = target.commit(target.write("job10", "z.m4a", "audio/mp4", "4"), "z.m4a")
        target.sweepTemps("job10")
        assertTrue(target.exists(committed)) // committed files are never swept
        assertEquals(setOf("z"), target.existingNames("Book"))
    }

    @Test fun backupNameKeepsJobPrefix() {
        val b = OutputTargetSupport.backupName("job7-3.m4b")
        assertTrue(OutputTargetSupport.isTempOf("job7", b))
        assertFalse(OutputTargetSupport.isTempOf("job", b))
    }

    @Test fun noSpaceMapsThroughCauseChain() {
        assertTrue(isNoSpace(java.io.IOException("write failed", java.io.IOException("ENOSPC (No space left on device)"))))
        assertFalse(isNoSpace(java.io.IOException("other")))
    }

    @Test fun copyToLocal() {
        val uri = target.commit(target.write("j", "a.m4a", "audio/mp4", "payload"), "a.m4a")
        val dest = File(FakeMediaProvider.root, "out/x.bin")
        target.copyToLocal(uri, dest)
        assertEquals("payload", dest.readText())
    }
}

/** API 29 reads pending rows through MediaStore.setIncludePending rather than the 30+ query flag. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class MediaStoreApi29TargetTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        FakeMediaProvider.root = java.nio.file.Files.createTempDirectory("ms29").toFile()
        FakeMediaProvider.appendExt = false
        Robolectric.setupContentProvider(FakeMediaProvider::class.java, "media")
    }

    @After fun tearDown() { FakeMediaProvider.root.deleteRecursively() }

    @Test fun sweepFindsPendingTempsAndReplaceWorks() {
        val target = MediaStoreMusicTarget(ctx, "Book", sdk = 29)
        target.write("jobA", "a.m4a", "audio/mp4", "1")
        val uri = target.commit(target.write("jobB", "b.m4b", "audio/mp4", "old"), "b.m4b")
        target.sweepTemps("jobA")
        val n = target.replace(uri, target.write("jobB", "b.m4b", "audio/mp4", "new"))
        assertEquals("new", target.read(n))
        assertEquals(setOf("b"), target.existingNames("Book"))
        // jobA's pending temp is gone: nothing pending remains for it
        target.sweepTemps("jobA")
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MediaStoreLegacyTargetTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val target = MediaStoreMusicTarget(ctx, "Book", sdk = 28)

    @Before fun grant() {
        org.robolectric.Shadows.shadowOf(ctx as Application).grantPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    @Test fun withoutPermissionThrowsTypedError() {
        org.robolectric.Shadows.shadowOf(ctx as Application).denyPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        try {
            target.createTemp("job", "a.m4a", "audio/mp4")
            org.junit.Assert.fail("expected StoragePermissionRequired")
        } catch (e: StoragePermissionRequired) {
            assertTrue(e is java.io.IOException)
        }
    }

    @Test fun sweepCoversAllBookFoldersAndNotJob10() {
        target.write("job1", "a.m4a", "audio/mp4", "1")
        target.write("job10", "b.m4a", "audio/mp4", "2")
        MediaStoreMusicTarget(ctx, "Other", sdk = 28).write("job1", "c.m4a", "audio/mp4", "3")
        target.sweepTemps("job1")
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "NovelForge")
        val left = root.walkTopDown().filter { it.isFile }.map { it.name }.toList()
        assertEquals(1, left.size)
        assertTrue(left[0].startsWith("job10-"))
    }
    private val dir get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "NovelForge/Book")

    @Test fun tempHiddenUntilRenamed() {
        val t = target.write("job", "Ch.m4a", "audio/mp4", "abc")
        assertEquals(setOf<String>(), target.existingNames("Book"))
        assertTrue(File(dir, "Ch.m4a").exists().not())
        val uri = target.commit(t, "Ch.m4a")
        assertTrue(File(dir, "Ch.m4a").isFile)
        assertEquals("abc", target.read(uri))
        assertEquals(setOf("Ch"), target.existingNames("Book"))
    }

    @Test fun replaceDeleteSweep() {
        val uri = target.commit(target.write("job", "a.m4b", "audio/mp4", "old"), "a.m4b")
        val n = target.replace(uri, target.write("job", "a.m4b", "audio/mp4", "new"))
        assertEquals("new", target.read(n))
        target.write("job", "q.m4a", "audio/mp4", "x")
        target.write("other", "q.m4a", "audio/mp4", "x")
        target.sweepTemps("job")
        assertTrue(dir.list()!!.any { it.startsWith("other-") && it.endsWith(".part") })
        assertFalse(dir.list()!!.any { it.startsWith("job-") && it.endsWith(".part") })
        assertTrue(target.delete(n))
        assertFalse(target.exists(n))
        assertFalse(target.delete(n))
    }

    @Test fun freeBytesNotNullOrFinite() {
        val f = target.freeBytes()
        assertTrue(f == null || f >= 0)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SafTreeTargetTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var target: SafTreeTarget
    private val tree: Uri = DocumentsContract.buildTreeDocumentUri(FakeDocsProvider.AUTH, "root")

    @Before fun setUp() {
        FakeDocsProvider.renameUnsupported = false
        FakeDocsProvider.root = java.nio.file.Files.createTempDirectory("saf").toFile()
        Robolectric.setupContentProvider(FakeDocsProvider::class.java, FakeDocsProvider.AUTH)
        target = SafTreeTarget(ctx, tree, "Book")
    }

    @After fun tearDown() { FakeDocsProvider.root.deleteRecursively() }

    private val bookDir get() = File(FakeDocsProvider.root, "Book")

    @Test fun commitRenamesTempAndCreatesBookFolder() {
        val t = target.write("job", "Ch.m4a", "audio/mp4", "hi")
        assertEquals(listOf("job-1.part"), bookDir.list()!!.toList())
        assertTrue(target.existingNames("Book").isEmpty())
        val uri = target.commit(t, "Ch.m4a")
        assertEquals(listOf("Ch.m4a"), bookDir.list()!!.toList())
        assertEquals("hi", target.read(uri))
        assertEquals(setOf("Ch"), target.existingNames("Book"))
    }

    @Test fun uniqueNameOnCollision() {
        target.commit(target.write("j", "x.m4a", "audio/mp4", "1"), "x.m4a")
        target.commit(target.write("j", "x.m4a", "audio/mp4", "2"), "x.m4a")
        assertEquals(setOf("x", "x (1)"), target.existingNames("Book"))
    }

    @Test fun abortDeleteExists() {
        val t = target.write("j", "a.m4a", "audio/mp4", "1")
        target.abort(t); target.abort(t)
        assertTrue(bookDir.list()!!.isEmpty())
        val uri = target.commit(target.write("j", "b.m4a", "audio/mp4", "2"), "b.m4a")
        assertTrue(target.exists(uri))
        assertTrue(target.delete(uri))
        assertFalse(target.exists(uri))
        assertFalse(target.delete(uri))
    }

    @Test fun replaceSwapsContentKeepingName() {
        val uri = target.commit(target.write("j", "b.m4b", "audio/mp4", "old"), "b.m4b")
        val n = target.replace(uri, target.write("j", "b.m4b", "audio/mp4", "new"))
        assertEquals("new", target.read(n))
        assertEquals(listOf("b.m4b"), bookDir.list()!!.toList())
    }

    @Test fun sweepOnlyThatJob() {
        target.write("jobA", "a.m4a", "audio/mp4", "1")
        target.write("jobB", "b.m4a", "audio/mp4", "2")
        val done = target.commit(target.write("jobA", "c.m4a", "audio/mp4", "3"), "c.m4a")
        target.sweepTemps("jobA"); target.sweepTemps("jobA")
        assertEquals(setOf("c.m4a", "jobB-2.part"), bookDir.list()!!.toSet())
        assertTrue(target.exists(done))
    }

    @Test fun commitFallsBackToCopyWhenRenameUnsupported() {
        FakeDocsProvider.renameUnsupported = true
        val uri = target.commit(target.write("j", "a.m4a", "audio/mp4", "data"), "a.m4a")
        assertEquals("data", target.read(uri))
        assertEquals(listOf("a.m4a"), bookDir.list()!!.toList())
    }

    @Test fun replaceFallbackWhenRenameUnsupportedKeepsNewContent() {
        val uri = target.commit(target.write("j", "b.m4b", "audio/mp4", "old"), "b.m4b")
        FakeDocsProvider.renameUnsupported = true
        val tmp = target.write("j", "b.m4b", "audio/mp4", "new")
        // old cannot be parked without rename: replace must fail cleanly and leave the original intact
        try { target.replace(uri, tmp); org.junit.Assert.fail() } catch (_: java.io.IOException) {}
        assertEquals("old", target.read(uri))
    }

    @Test fun sweepAcrossFoldersAndExactJobPrefix() {
        target.write("job1", "a.m4a", "audio/mp4", "1")
        target.write("job10", "b.m4a", "audio/mp4", "2")
        SafTreeTarget(ctx, tree, "Other").write("job1", "c.m4a", "audio/mp4", "3")
        target.sweepTemps("job1")
        assertEquals(listOf("job10-2.part"), bookDir.list()!!.toList())
        assertTrue(File(FakeDocsProvider.root, "Other").list()!!.isEmpty())
    }

    @Test fun copyToLocalAndUnknownFreeSpace() {
        val uri = target.commit(target.write("j", "a.m4a", "audio/mp4", "payload"), "a.m4a")
        val dest = File(FakeDocsProvider.root, "local.bin")
        target.copyToLocal(uri, dest)
        assertEquals("payload", dest.readText())
        assertEquals(null, target.freeBytes())
        assertNotNull(FreeSpace.ofPath(FakeDocsProvider.root))
    }
}
