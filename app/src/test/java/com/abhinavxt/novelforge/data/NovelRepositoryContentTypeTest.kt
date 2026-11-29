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

/** addToLibrary's "MANGA wins" rule for the stored contentType. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NovelRepositoryContentTypeTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository

    private fun novel(id: String, type: String, source: String = "plugin") = Novel(
        id = id, title = "T", author = "A", coverUrl = null, description = "",
        source = source, status = "Ongoing", chapters = emptyList(), contentType = type
    )

    private suspend fun stored(id: String) = db.novelDao().getNovelById(id)!!.contentType

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = NovelRepository(db)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun sourceMangaIsStoredAsManga() = runBlocking {
        repo.addToLibrary(novel("p_1", "MANGA"))
        assertEquals("MANGA", stored("p_1"))
    }

    @Test
    fun readdingAsNovelKeepsManga() = runBlocking {
        repo.addToLibrary(novel("p_1", "MANGA"))
        repo.addToLibrary(novel("p_1", "NOVEL"))
        assertEquals("MANGA", stored("p_1"))
    }

    @Test
    fun localComicStaysManga() = runBlocking {
        repo.addToLibrary(novel("local_1", "MANGA", source = "local"))
        repo.addToLibrary(novel("local_1", "NOVEL", source = "local"))
        assertEquals("MANGA", stored("local_1"))
    }

    @Test
    fun plainNovelStaysNovel() = runBlocking {
        repo.addToLibrary(novel("n_1", "NOVEL"))
        repo.addToLibrary(novel("n_1", "NOVEL"))
        assertEquals("NOVEL", stored("n_1"))
    }
}
