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
class Migration35To36Test {

    @Test
    fun migration35To36AddsNullableChapterNumberAndUploadDate() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-35-36.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v35" file from the current schema by removing the new columns.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("PRAGMA writable_schema=ON")
            val ddl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='chapters'", null)
                .use { c -> c.moveToFirst(); c.getString(0) }
            val stripped = ddl.replace(Regex(",\\s*`chapterNumber` REAL"), "").replace(Regex(",\\s*`uploadDate` INTEGER"), "").replace(Regex(",\\s*`originNovelId` TEXT"), "")
            assertTrue("new columns not found in chapters", stripped.length < ddl.length - 20)
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='chapters'", arrayOf(stripped))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.execSQL(
                "INSERT INTO chapters (id, novelId, number, title, url, isDownloaded, content, downloadedAt, fetchedAt) " +
                    "VALUES ('c1', 'n', 7, 'Seven', 'u7', 1, 'text body', 99, 5)"
            )
            it.execSQL("PRAGMA writable_schema=ON")
            val novelsDdl38 = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='novels'", null).use { c -> c.moveToFirst(); c.getString(0) }
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='novels'", arrayOf(novelsDdl38.replace(Regex(",\\s*`genres` TEXT"), "").replace(Regex(",\\s*`liked` INTEGER NOT NULL"), "").replace(Regex(",\\s*`rating` INTEGER NOT NULL"), "")))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.version = 35
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_35_36, AppDatabase.MIGRATION_36_37, AppDatabase.MIGRATION_37_38, AppDatabase.MIGRATION_38_39, AppDatabase.MIGRATION_39_40, AppDatabase.MIGRATION_40_41, AppDatabase.MIGRATION_41_42, AppDatabase.MIGRATION_42_43, AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val row = migrated.chapterDao().getChapterById("c1")!!
            assertEquals(7, row.number)
            assertEquals("Seven", row.title)
            assertEquals("text body", row.content)
            assertEquals(true, row.isDownloaded)
            assertEquals(99L, row.downloadedAt)
            assertEquals(5L, row.fetchedAt)
            assertNull(row.chapterNumber)
            assertNull(row.uploadDate)
            migrated.chapterDao().updateChapterListing("c1", 7, "Seven", "u7", 7.5, 1_700_000_000_000L)
            val after = migrated.chapterDao().getChapterById("c1")!!
            assertEquals(7.5, after.chapterNumber!!, 0.0)
            assertEquals(1_700_000_000_000L, after.uploadDate)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
