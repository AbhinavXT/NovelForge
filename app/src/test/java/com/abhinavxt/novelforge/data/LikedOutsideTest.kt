package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.LikedBookEntity
import com.abhinavxt.novelforge.data.model.Novel
import com.google.gson.Gson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LikedOutsideTest {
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
        source = "src", status = "Ongoing", chapters = emptyList(), genres = listOf("Fantasy", "Action"),
    )

    @Test
    fun `liking outside the library does not add the book and toggles back`() = runBlocking {
        repo.toggleLikedOutside(book)
        assertNull(db.novelDao().getNovelById("rr_2"))
        assertEquals("Fantasy\nAction", db.likedBookDao().get("rr_2")?.genres)
        assertTrue(repo.observeLiked("rr_2").first())
        repo.toggleLikedOutside(book)
        assertNull(db.likedBookDao().get("rr_2"))
        assertFalse(repo.observeLiked("rr_2").first())
    }

    @Test
    fun `adding a liked book to the library moves the like onto the row`() = runBlocking {
        repo.toggleLikedOutside(book)
        repo.addToLibrary(book)
        assertEquals(true, db.novelDao().getNovelById("rr_2")?.liked)
        assertNull(db.likedBookDao().get("rr_2"))
    }

    @Test
    fun `the recommender input holds liked outside books as liked seeds`() = runBlocking {
        repo.toggleLikedOutside(book)
        val input = com.abhinavxt.novelforge.data.recs.loadRecInput(db, false)
        val b = input.books.single { it.id == "rr_2" }
        assertTrue(b.liked)
        assertEquals(listOf("Fantasy", "Action"), b.genres)
        repo.addToLibrary(book)
        assertEquals(1, com.abhinavxt.novelforge.data.recs.loadRecInput(db, false).books.count { it.id == "rr_2" })
    }

    @Test
    fun `an unliked book added to the library is not liked`() = runBlocking {
        repo.addToLibrary(book)
        assertEquals(false, db.novelDao().getNovelById("rr_2")?.liked)
    }

    @Test
    fun `removing a liked book keeps its like, removing an unliked one does not`() = runBlocking {
        repo.addToLibrary(book)
        repo.addToLibrary(book.copy(id = "rr_3"))
        db.novelDao().setLiked("rr_2", true)
        repo.removeFromLibrary("rr_2")
        repo.removeFromLibrary("rr_3")
        assertNull(db.novelDao().getNovelById("rr_2"))
        assertEquals("Book", db.likedBookDao().get("rr_2")?.title)
        assertNull(db.likedBookDao().get("rr_3"))
    }

    @Test
    fun `backup rows round trip, a missing list imports nothing, an existing library book is liked in place`() = runBlocking {
        val row = LikedBookEntity("rr_9", "s", "T", "A", null, "NOVEL", "x\ny", 5)
        val backup = BackupData(
            novels = emptyList(), chapters = emptyList(), readingProgress = emptyList(), readerSettings = null, ttsSettings = null,
            likedBooks = listOf(LikedBookBackup("rr_9", "s", "T", "A", null, "NOVEL", "x\ny", 5))
        )
        val back = Gson().fromJson(Gson().toJson(backup), BackupData::class.java)
        val l = back.likedBooks!!.single()
        repo.restoreLikedBook(LikedBookEntity(l.novelId, l.sourceId, l.title, l.author, l.coverUrl, l.contentType, l.genres, l.likedAt))
        assertEquals(row, db.likedBookDao().get("rr_9"))
        assertNull(Gson().fromJson("""{"version":3,"novels":[],"chapters":[],"readingProgress":[]}""", BackupData::class.java).likedBooks)
        repo.addToLibrary(book)
        repo.restoreLikedBook(row.copy(novelId = "rr_2"))
        assertEquals(true, db.novelDao().getNovelById("rr_2")?.liked)
        assertNull(db.likedBookDao().get("rr_2"))
        assertNotNull(db.likedBookDao().get("rr_9"))
    }
}
