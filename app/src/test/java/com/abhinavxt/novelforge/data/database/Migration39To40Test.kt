package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
class Migration39To40Test {

    @Test
    fun migration39To40AddsLikedDefaultingToFalseAndSetLikedWorks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-39-40.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v39" file from the current schema by dropping the v40 column.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("PRAGMA writable_schema=ON")
            val ddl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='novels'", null)
                .use { c -> c.moveToFirst(); c.getString(0) }
            val stripped = ddl.replace(Regex(",\\s*`liked` INTEGER NOT NULL"), "").replace(Regex(",\\s*`rating` INTEGER NOT NULL"), "")
            assertTrue("liked not found in novels", stripped.length < ddl.length - 5)
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='novels'", arrayOf(stripped))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.version = 39
        }
        // Reopen so the stripped schema is the one in effect.
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL(
                "INSERT INTO novels (id, title, author, description, source, status, totalChapters, addedToLibraryAt, " +
                    "lastUpdatedAt, previousTotalChapters, translate, contentType) VALUES ('n1', 'T', 'A', 'd', 's', 'Ongoing', 0, 1, 2, 0, 0, 'NOVEL')"
            )
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_39_40, AppDatabase.MIGRATION_40_41, AppDatabase.MIGRATION_41_42, AppDatabase.MIGRATION_42_43, AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val dao = migrated.novelDao()
            assertFalse(dao.getNovelById("n1")!!.liked)
            dao.setLiked("n1", true)
            assertTrue(dao.getNovelById("n1")!!.liked)
            dao.setLiked("n1", false)
            assertEquals(false, dao.getNovelById("n1")!!.liked)
            dao.toggleLiked("n1")
            dao.toggleLiked("n1")
            assertEquals(false, dao.getNovelById("n1")!!.liked)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
