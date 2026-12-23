package com.abhinavxt.novelforge.data.audiobook

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.UserFacingException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AudiobookPartsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun malformedRootsGiveEmptyBooks() {
        for (bad in listOf("", "{", "[1,", "null", "\"x\"", "{\"parts\":null}", "{\"parts\":[null,{}]}")) {
            assertEquals(bad, emptyList<String>(), AudiobookSource.partsFromRoot(AudiobookSource.PARTS_PREFIX + bad))
        }
    }

    @Test
    fun olderPlainListStillReads() {
        val r = AudiobookSource.readParts(AudiobookSource.PARTS_PREFIX + "[\"a\",\"b\"]")
        assertNull(r.fingerprint)
        assertEquals(listOf("a", "b"), r.parts.map { it.uri })
    }

    @Test
    fun roundTripKeepsFingerprintAndRanges() {
        val root = AudiobookSource.partsRoot(AudiobookSource.PartsRoot("fp", listOf(AudiobookSource.Part("u", 1, 2, 3))))
        assertEquals(AudiobookSource.PartsRoot("fp", listOf(AudiobookSource.Part("u", 1, 2, 3))), AudiobookSource.readParts(root))
    }

    @Test
    fun resolveDropsMissingFilesAndKeepsTheRest() = runBlocking {
        val keep = tmp.newFile("02.mp3")
        val root = AudiobookSource.partsRoot(listOf(tmp.root.absolutePath + "/01.mp3", keep.absolutePath, "file://" + keep.absolutePath))
        val book = AudiobookSource.resolve(ctx, root, true)
        assertEquals(2, book.tracks.size)
        assertEquals(2, book.chapters.size)
        assertEquals(listOf(0, 1), book.chapters.map { it.trackIndex })
    }

    @Test
    fun resolveFailsClearlyWhenEverythingIsGone() {
        val root = AudiobookSource.partsRoot(listOf("/nope/a.m4b", "content://nope/doc/1"))
        val e = runCatching { runBlocking { AudiobookSource.resolve(ctx, root, true) } }.exceptionOrNull()
        assertTrue(e is UserFacingException)
    }
}
