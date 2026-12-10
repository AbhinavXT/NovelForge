package com.abhinavxt.novelforge.data.audiobook

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
}
