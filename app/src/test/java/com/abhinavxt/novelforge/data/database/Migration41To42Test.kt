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
class Migration41To42Test {

    @Test
    fun migration41To42AddsRatingDefaultingToUnrated() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-41-42.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v41" file from the current schema by dropping the v42 column.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("PRAGMA writable_schema=ON")
            val ddl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='novels'", null)
                .use { c -> c.moveToFirst(); c.getString(0) }
            val stripped = ddl.replace(Regex(",\\s*`rating` INTEGER NOT NULL"), "")
            assertTrue("rating not found in novels", stripped.length < ddl.length - 5)
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='novels'", arrayOf(stripped))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.version = 41
        }
        // Reopen so the stripped schema is the one in effect.
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL(
                "INSERT INTO novels (id, title, author, description, source, status, totalChapters, addedToLibraryAt, " +
                    "lastUpdatedAt, previousTotalChapters, translate, contentType, liked) VALUES ('n1', 'T', 'A', 'd', 's', 'Ongoing', 0, 1, 2, 0, 0, 'NOVEL', 0)"
            )
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_41_42, AppDatabase.MIGRATION_42_43, AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val dao = migrated.novelDao()
            assertEquals(0, dao.getNovelById("n1")!!.rating)
            dao.setRating("n1", 4)
            assertEquals(4, dao.getNovelById("n1")!!.rating)
            dao.setRating("n1", 0)
            assertEquals(0, dao.getNovelById("n1")!!.rating)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
