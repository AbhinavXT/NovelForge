package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UpdateCheckerDaoTest {
    @Test
    fun targetedUpdatesKeepConcurrentCoverAndShelfChanges() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val repo = NovelRepository(db)
        val dao = db.novelDao()
        repo.addToLibrary(Novel(
            id = "n_1", title = "T", author = "A", coverUrl = null, description = "", source = "S", status = "Ongoing",
            chapters = listOf(Chapter(id = "c1", number = 1, title = "C1", url = "u1"))
        ))
        // The worker's snapshot is taken here; the user then changes cover and shelf status.
        dao.setCustomCover("n_1", "/files/covers/custom/aaaaaaaaaaaa_1.jpg")
        dao.setReadingStatus("n_1", "COMPLETED")

        dao.setSourceStatus("n_1", "Completed")
        dao.setChapterCount("n_1", 9, 12345L)

        val row = dao.getNovelById("n_1")!!
        assertEquals("Completed", row.status)
        assertEquals(9, row.totalChapters)
        assertEquals(12345L, row.lastUpdatedAt)
        assertEquals("/files/covers/custom/aaaaaaaaaaaa_1.jpg", row.customCover)
        assertEquals("COMPLETED", row.readingStatus)
        db.close()
    }
}
