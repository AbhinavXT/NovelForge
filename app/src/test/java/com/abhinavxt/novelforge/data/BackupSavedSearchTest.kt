package com.abhinavxt.novelforge.data

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.SavedSearchEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupSavedSearchTest {
    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var manager: BackupManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        manager = BackupManager(app, NovelRepository(db), recDao = db.recommendationDao(), savedSearchDao = db.savedSearchDao())
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun savedSearchesRoundTripWithoutSeenSetAndReseed() = runBlocking {
        val dao = db.savedSearchDao()
        dao.insert(SavedSearchEntity(kind = "QUERY", query = "regression", contentType = "NOVELS", filtersJson = "{\"a\":1}",
            notify = false, createdAt = 7, lastRunAt = 99, lastViewedAt = 50))
        val file = File(app.cacheDir, "ss.json")
        manager.createBackup(Uri.fromFile(file))
        dao.delete(dao.getAll().single().id)

        assertTrue(manager.restoreBackup(Uri.fromFile(file)) is BackupResult.Success)
        val r = dao.getAll().single()
        assertEquals("regression", r.query)
        assertEquals("{\"a\":1}", r.filtersJson)
        assertFalse(r.notify)
        assertEquals(7L, r.createdAt)
        assertNull(r.lastRunAt)
        // Restoring again adds nothing.
        manager.restoreBackup(Uri.fromFile(file))
        assertEquals(1, dao.count())
    }

    @Test
    fun excludedSectionIsNotWritten() = runBlocking {
        db.savedSearchDao().insert(SavedSearchEntity(kind = "TAG", query = "isekai", contentType = "NOVEL", filtersJson = null,
            notify = true, createdAt = 1, lastRunAt = null, lastViewedAt = null))
        val file = File(app.cacheDir, "ss-off.json")
        manager.createBackup(Uri.fromFile(file), BackupSelection().toggled(BackupSection.SAVED_SEARCHES, false))
        assertFalse(file.readText().contains("isekai"))
    }

    @Test
    fun restoreKeepsExistingAndStopsAtTheCap() = runBlocking {
        val dao = db.savedSearchDao()
        for (i in 0 until 8) dao.insert(SavedSearchEntity(kind = "QUERY", query = "mine$i", contentType = "ALL", filtersJson = null,
            notify = true, createdAt = 1, lastRunAt = null, lastViewedAt = null))
        val rows = (0 until 5).joinToString(",") { """{"kind":"QUERY","query":"back$it","contentType":"ALL","notify":true,"createdAt":1}""" }
        val json = """{"version":3,"createdAt":1,"novels":[],"chapters":[],"readingProgress":[],"savedSearches":[$rows]}"""
        val file = File(app.cacheDir, "cap.json").apply { writeText(json) }
        val r = manager.restoreBackup(Uri.fromFile(file)) as BackupResult.Success
        assertEquals(10, dao.count())
        assertEquals(8, dao.getAll().count { it.query.startsWith("mine") })
        assertTrue(r.message.contains("3 saved searches not restored"))
    }
}
