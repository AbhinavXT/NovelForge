package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Migration37To38Test {

    @Test
    fun migration37To38AddsNullGenresAndEmptyRecommendationTables() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-37-38.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v37" file from the current schema by removing the v38 additions.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("DROP TABLE recommendations")
            it.execSQL("DROP TABLE rec_dismissals")
            it.execSQL("PRAGMA writable_schema=ON")
            val ddl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='novels'", null)
                .use { c -> c.moveToFirst(); c.getString(0) }
            val stripped = ddl.replace(Regex(",\\s*`genres` TEXT"), "").replace(Regex(",\\s*`liked` INTEGER NOT NULL"), "").replace(Regex(",\\s*`rating` INTEGER NOT NULL"), "")
            assertTrue("genres not found in novels", stripped.length < ddl.length - 5)
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='novels'", arrayOf(stripped))
            it.execSQL("PRAGMA writable_schema=OFF")
        }
        // Reopen so the stripped schema is the one in force when the row is inserted.
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL(
                "INSERT INTO novels (id, title, author, coverUrl, description, source, status, totalChapters, addedToLibraryAt, " +
                    "lastUpdatedAt, previousTotalChapters, translate, contentType) " +
                    "VALUES ('n1', 'Title', 'Auth', NULL, 'Desc', 'Src', 'Ongoing', 12, 1, 2, 3, 0, 'NOVEL')"
            )
            it.version = 37
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_37_38, AppDatabase.MIGRATION_38_39, AppDatabase.MIGRATION_39_40, AppDatabase.MIGRATION_40_41, AppDatabase.MIGRATION_41_42, AppDatabase.MIGRATION_42_43, AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val row = migrated.novelDao().getNovelById("n1")!!
            assertEquals("Title", row.title)
            assertEquals("Auth", row.author)
            assertEquals(12, row.totalChapters)
            assertNull(row.genres)
            val dao = migrated.recommendationDao()
            assertEquals(0, dao.dismissalCount())
            dao.dismiss(RecDismissalEntity("NOVEL|x", null, "X", 1))
            assertEquals(1, dao.dismissalCount())
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
