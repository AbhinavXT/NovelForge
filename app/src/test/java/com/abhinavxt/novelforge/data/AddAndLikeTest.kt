package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.model.Novel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AddAndLikeTest {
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

    private val book = Novel(
        id = "rr_2", title = "Book", author = "Au", coverUrl = null, description = "d",
        source = "src", status = "Ongoing", chapters = emptyList(),
    )

    @Test
    fun `a book outside the library is added and liked`() = runBlocking {
        assertNull(db.novelDao().getNovelById("rr_2"))
        repo.addAndLike(book)
        assertEquals(true, db.novelDao().getNovelById("rr_2")?.liked)
    }

    @Test
    fun `a book already in the library is just liked`() = runBlocking {
        repo.addToLibrary(book)
        assertEquals(false, db.novelDao().getNovelById("rr_2")?.liked)
        repo.addAndLike(book)
        assertEquals(true, db.novelDao().getNovelById("rr_2")?.liked)
    }
}
