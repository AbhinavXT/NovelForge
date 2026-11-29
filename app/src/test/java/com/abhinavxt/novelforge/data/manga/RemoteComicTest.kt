package com.abhinavxt.novelforge.data.manga

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.MangaPageEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemoteComicTest {
    @Test
    fun remoteVsLocal() {
        assertTrue(isRemoteComic("mdx_1", "MANGA"))
        assertFalse(isRemoteComic("local_ab12", "MANGA"))
        assertFalse(isRemoteComic("mdx_1", "NOVEL"))
    }

    @Test
    fun reimportOnlyForLocalComics() {
        assertTrue(needsComicReimport(true, "MANGA", isLocalNovel = true))   // local comic unchanged
        assertFalse(needsComicReimport(true, "MANGA", isLocalNovel = false)) // remote: never "Re-import file"
        assertFalse(needsComicReimport(false, "MANGA", isLocalNovel = true))
        assertFalse(needsComicReimport(true, "NOVEL", isLocalNovel = true))
    }

    @Test
    fun restoreMarking_unflagsChaptersWithoutPages() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.chapterDao()
        dao.insertChapters(listOf(
            ChapterEntity("a", "mdx_1", 1, "A", "u", isDownloaded = true, downloadedAt = 5),
            ChapterEntity("b", "mdx_1", 2, "B", "u", isDownloaded = true, downloadedAt = 5),
        ))
        db.mangaPageDao().insertAll(listOf(MangaPageEntity("a", 0, "mdx_1", "r/a/0001.jpg", 1, 1)))
        dao.markComicChaptersWithoutPagesNotDownloaded("mdx_1")
        assertEquals(listOf(true, false), listOf("a", "b").map { dao.getChapterById(it)!!.isDownloaded })
        db.close()
    }
}
