package com.abhinavxt.novelforge.data

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterReactionEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.database.RecDismissalEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupRecsTest {
    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var manager: BackupManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        manager = BackupManager(app, NovelRepository(db), recDao = db.recommendationDao())
    }

    @After
    fun tearDown() = db.close()

    private suspend fun seed(genres: String?) {
        db.novelDao().insertNovel(NovelEntity(id = "n1", title = "Book", author = "Au", coverUrl = null, description = "d",
            source = "src", status = "Ongoing", totalChapters = 0, addedToLibraryAt = 1000L, genres = genres))
    }

    @Test
    fun roundTripKeepsGenresAndDismissals() = runBlocking {
        seed("Fantasy\nAction")
        db.recommendationDao().dismiss(RecDismissalEntity("NOVEL|x", "n9", "X", 5L))
        val file = File(app.cacheDir, "rt.json")
        manager.createBackup(Uri.fromFile(file))
        db.novelDao().deleteNovelById("n1")
        db.recommendationDao().clearDismissals()

        assertTrue(manager.restoreBackup(Uri.fromFile(file)) is BackupResult.Success)
        assertEquals("Fantasy\nAction", db.novelDao().getNovelById("n1")!!.genres)
        assertEquals(listOf("NOVEL|x"), db.recommendationDao().getDismissals().map { it.key })
    }

    @Test
    fun likedRoundTripsAndOldBackupWithoutItRestoresAsNotLiked() = runBlocking {
        seed(null)
        db.novelDao().setLiked("n1", true)
        val file = File(app.cacheDir, "liked.json")
        manager.createBackup(Uri.fromFile(file))
        db.novelDao().deleteNovelById("n1")
        assertTrue(manager.restoreBackup(Uri.fromFile(file)) is BackupResult.Success)
        assertTrue(db.novelDao().getNovelById("n1")!!.liked)

        db.novelDao().deleteNovelById("n1")
        val old = """{"version":3,"createdAt":1,"novels":[{"id":"n1","title":"Book","author":"","description":"","source":"src",
            "sourceUrl":"n1","status":"","totalChapters":0,"addedToLibraryAt":1,"lastUpdatedAt":1}],
            "chapters":[],"readingProgress":[]}"""
        val oldFile = File(app.cacheDir, "old-liked.json").apply { writeText(old) }
        assertTrue(manager.restoreBackup(Uri.fromFile(oldFile)) is BackupResult.Success)
        assertFalse(db.novelDao().getNovelById("n1")!!.liked)
    }

    @Test
    fun ratingRoundTripsAndOldBackupWithoutItRestoresAsUnrated() = runBlocking {
        seed(null)
        db.novelDao().setRating("n1", 4)
        val file = File(app.cacheDir, "rating.json")
        manager.createBackup(Uri.fromFile(file))
        db.novelDao().deleteNovelById("n1")
        assertTrue(manager.restoreBackup(Uri.fromFile(file)) is BackupResult.Success)
        assertEquals(4, db.novelDao().getNovelById("n1")!!.rating)

        db.novelDao().deleteNovelById("n1")
        val old = """{"version":3,"createdAt":1,"novels":[{"id":"n1","title":"Book","author":"","description":"","source":"src",
            "sourceUrl":"n1","status":"","totalChapters":0,"addedToLibraryAt":1,"lastUpdatedAt":1}],
            "chapters":[],"readingProgress":[]}"""
        val oldFile = File(app.cacheDir, "old-rating.json").apply { writeText(old) }
        assertTrue(manager.restoreBackup(Uri.fromFile(oldFile)) is BackupResult.Success)
        assertEquals(0, db.novelDao().getNovelById("n1")!!.rating)
    }

    @Test
    fun restoreTwiceIsIdempotentAndNeverWipesGenres() = runBlocking {
        seed("Fantasy")
        db.recommendationDao().dismiss(RecDismissalEntity("NOVEL|x", null, "X", 5L))
        val file = File(app.cacheDir, "twice.json")
        manager.createBackup(Uri.fromFile(file))
        manager.restoreBackup(Uri.fromFile(file))
        manager.restoreBackup(Uri.fromFile(file))
        assertEquals(1, db.recommendationDao().dismissalCount())
        assertEquals("Fantasy", db.novelDao().getNovelById("n1")!!.genres)
    }

    @Test
    fun v3BackupWithoutNewFieldsRestoresAndKeepsStoredGenres() = runBlocking {
        seed("Romance")
        db.recommendationDao().dismiss(RecDismissalEntity("NOVEL|keep", null, "Keep", 5L))
        val json = """{"version":3,"createdAt":1,"novels":[{"id":"n1","title":"Book","author":"","description":"","source":"src",
            "sourceUrl":"n1","status":"","totalChapters":0,"addedToLibraryAt":1,"lastUpdatedAt":1}],
            "chapters":[],"readingProgress":[]}"""
        val file = File(app.cacheDir, "old.json").apply { writeText(json) }
        assertTrue(manager.restoreBackup(Uri.fromFile(file)) is BackupResult.Success)
        assertEquals("Romance", db.novelDao().getNovelById("n1")!!.genres)
        assertEquals(1, db.recommendationDao().dismissalCount())
    }

    private fun novelJson(extra: String) = """{"version":3,"createdAt":1,"novels":[{"id":"n1","title":"Book","author":"","description":"","source":"src",
        "sourceUrl":"n1","status":"","totalChapters":0,"addedToLibraryAt":1,"lastUpdatedAt":1$extra}],
        "chapters":[],"readingProgress":[]}"""

    @Test
    fun backupWithoutRatingOrLikedKeepsDeviceValues() = runBlocking {
        seed(null)
        db.novelDao().setRating("n1", 4)
        db.novelDao().setLiked("n1", true)
        val file = File(app.cacheDir, "keep-rl.json").apply { writeText(novelJson("")) }
        assertTrue(manager.restoreBackup(Uri.fromFile(file)) is BackupResult.Success)
        val n = db.novelDao().getNovelById("n1")!!
        assertEquals(4, n.rating)
        assertTrue(n.liked)
    }

    @Test
    fun fractionalOrOutOfRangeRatingDoesNotFailImport() = runBlocking {
        seed(null)
        val frac = File(app.cacheDir, "frac.json").apply { writeText(novelJson(""","rating":3.6""")) }
        assertTrue(manager.restoreBackup(Uri.fromFile(frac)) is BackupResult.Success)
        assertEquals(4, db.novelDao().getNovelById("n1")!!.rating)
        val big = File(app.cacheDir, "big.json").apply { writeText(novelJson(""","rating":99""")) }
        assertTrue(manager.restoreBackup(Uri.fromFile(big)) is BackupResult.Success)
        assertEquals(5, db.novelDao().getNovelById("n1")!!.rating)
    }

    @Test
    fun badLikedBookRowIsSkippedAndRestoreSucceeds() = runBlocking {
        val json = """{"version":3,"createdAt":1,"novels":[],"chapters":[],"readingProgress":[],"likedBooks":[
            {"novelId":"A","sourceId":"s","title":"Ta","author":"","contentType":"NOVEL","likedAt":1},
            {"novelId":"B","sourceId":"s","title":"","author":"","contentType":"NOVEL","likedAt":2},
            {"novelId":"  ","sourceId":"s","title":"Blank id","author":"","contentType":"NOVEL","likedAt":3},
            {"novelId":"D","sourceId":"s","title":null,"author":"","contentType":"NOVEL","likedAt":5},
            {"novelId":"C","sourceId":"s","title":"Tc","author":"","contentType":"NOVEL","likedAt":4}]}"""
        val file = File(app.cacheDir, "liked-bad.json").apply { writeText(json) }
        assertTrue(manager.restoreBackup(Uri.fromFile(file)) is BackupResult.Success)
        assertEquals(setOf("A", "C"), db.likedBookDao().getAll().map { it.novelId }.toSet())
    }

    @Test
    fun reactionsRoundTripAndOldBackupWithoutThemRestores() = runBlocking {
        seed(null)
        db.chapterReactionDao().upsert(ChapterReactionEntity("c1", "n1", "😢", "sad", 7L))
        val file = File(app.cacheDir, "react.json")
        manager.createBackup(Uri.fromFile(file))
        db.chapterReactionDao().delete("c1")
        assertTrue(manager.restoreBackup(Uri.fromFile(file)) is BackupResult.Success)
        assertEquals("sad", db.chapterReactionDao().getAll().single().note)

        db.chapterReactionDao().delete("c1")
        val old = """{"version":3,"createdAt":1,"novels":[],"chapters":[],"readingProgress":[]}"""
        val oldFile = File(app.cacheDir, "old-react.json").apply { writeText(old) }
        assertTrue(manager.restoreBackup(Uri.fromFile(oldFile)) is BackupResult.Success)
        assertTrue(db.chapterReactionDao().getAll().isEmpty())
    }
}
