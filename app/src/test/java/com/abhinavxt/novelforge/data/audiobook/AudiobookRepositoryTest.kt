package com.abhinavxt.novelforge.data.audiobook

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AudiobookRepositoryTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: AudiobookRepository

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = AudiobookRepository(db.audiobookDao(), ctx)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun reAddingKeepsResumePosition() = runBlocking {
        val path = "/sdcard/Music/NovelForge/Book"
        val id = repo.openGenerated(path, isFolder = true)
        repo.savePosition(id, "track2", 123_000, 1.5f)
        val before = repo.get(id)!!

        assertEquals(id, repo.openGenerated(path, isFolder = true))
        val after = repo.get(id)!!
        assertEquals("track2", after.trackUri)
        assertEquals(123_000L, after.positionMs)
        assertEquals(1.5f, after.speed, 0f)
        assertEquals(before.addedAt, after.addedAt)
        assertNotNull(after.lastPlayedAt)
    }

    @Test
    fun savePositionOnRemovedBookDoesNotCrash() = runBlocking {
        val id = repo.openGenerated("/x/y", isFolder = true)
        repo.remove(id)
        repo.savePosition(id, "t", 1, 1f)
        assertEquals(null, repo.get(id))
    }

    @Test
    fun generatedBooksAreNotListedAsImported() = runBlocking {
        repo.openGenerated("/x/y", isFolder = true)
        assertEquals(0, repo.observeImported().first().size)
    }

    private val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMusic")
    private val released = mutableListOf<Uri>()

    private fun repoWith(files: List<Pair<String, Uri>> = emptyList(), name: String? = "a.mp3", listFails: Boolean = false) =
        AudiobookRepository(
            db.audiobookDao(), ApplicationProvider.getApplicationContext<Application>(),
            hold = { true }, release = { released += it },
            listFolder = { if (listFails) throw RuntimeException("gone") else files },
            displayName = { name }
        )

    @Test
    fun failedFreshFolderAddReleasesGrant() = runBlocking {
        assertTrue(repoWith(listFails = true).addFolder(tree).isFailure)
        assertEquals(listOf(tree), released)
        assertTrue(repoWith(emptyList()).addFolder(tree).isFailure)
        assertEquals(2, released.size)
    }

    @Test
    fun failedReAddOfStoredFolderKeepsGrant() = runBlocking {
        val ok = repoWith(listOf("a.mp3" to tree))
        assertTrue(ok.addFolder(tree).isSuccess)
        assertTrue(repoWith(listFails = true).addFolder(tree).isFailure)
        assertTrue(repoWith(emptyList()).addFolder(tree).isFailure)
        assertTrue(released.isEmpty())
    }

    @Test
    fun nonAudioFileAddReleasesGrantOnlyWhenNotStored() = runBlocking {
        val f = Uri.parse("content://x/doc/1")
        assertTrue(repoWith(name = "cover.jpg").addFile(f).isFailure)
        assertEquals(listOf(f), released)

        db.audiobookDao().upsert(
            com.abhinavxt.novelforge.data.database.AudiobookEntity(
                id = AudiobookRepository.idFor(f.toString()), title = "t", author = null, rootUri = f.toString(),
                isFolder = false, origin = AudiobookRepository.ORIGIN_IMPORTED, trackUri = null, addedAt = 1
            )
        )
        assertTrue(repoWith(name = "cover.jpg").addFile(f).isFailure)
        assertEquals(1, released.size)
    }
}
