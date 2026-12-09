package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.model.Novel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GenresIngestTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = NovelRepository(db)
    }

    @After
    fun tearDown() = db.close()

    private fun novel(genres: List<String>) = Novel(
        id = "rr_1", title = "Book", author = "Au", coverUrl = null, description = "d",
        source = "src", status = "Ongoing", chapters = emptyList(), genres = genres,
    )

    private fun stored() = runBlocking { db.novelDao().getNovelById("rr_1")?.genres }

    @Test
    fun `empty genres never overwrite stored ones, non-empty ones do`() = runBlocking {
        repo.addToLibrary(novel(listOf("Fantasy", "Action")))
        assertEquals("Fantasy\nAction", stored())

        repo.addToLibrary(novel(emptyList()))
        assertEquals("Fantasy\nAction", stored())

        repo.addToLibrary(novel(listOf("Romance")))
        assertEquals("Romance", stored())
    }

    @Test
    fun `a book added with no genres is marked fetched-none`() = runBlocking {
        repo.addToLibrary(novel(emptyList()))
        assertEquals("", stored())
    }
}
