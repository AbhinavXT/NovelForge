package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Migration44To45Test {

    @Test
    fun migration44To45CreatesSavedSearchTables() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-44-45.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v44" file from the current schema by dropping the v45 tables.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("DROP TABLE saved_search_seen")
            it.execSQL("DROP TABLE saved_searches")
            it.version = 44
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val dao = migrated.savedSearchDao()
            assertTrue(dao.getAll().isEmpty())
            val id = dao.insert(SavedSearchEntity(kind = "QUERY", query = "regression", contentType = "ALL", filtersJson = null,
                notify = true, createdAt = 1, lastRunAt = null, lastViewedAt = null))
            dao.insertSeen(listOf(SavedSearchSeenEntity(id, "NOVEL|a", "n1", "s", "A", "au", null, 0)))
            assertEquals(listOf("NOVEL|a"), dao.seenKeys(id))
            dao.delete(id)
            assertTrue(dao.seenKeys(id).isEmpty())
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
