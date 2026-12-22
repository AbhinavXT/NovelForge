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
class Migration36To37Test {

    @Test
    fun migration36To37AddsOriginColumnAndEmptyMergeTables() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-36-37.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v36" file from the current schema by removing the v37 additions.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("DROP TABLE merge_members")
            it.execSQL("DROP TABLE merge_chapters")
            it.execSQL("PRAGMA writable_schema=ON")
            val ddl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='chapters'", null)
                .use { c -> c.moveToFirst(); c.getString(0) }
            val stripped = ddl.replace(Regex(",\\s*`originNovelId` TEXT"), "")
            assertTrue("originNovelId not found in chapters", stripped.length < ddl.length - 10)
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='chapters'", arrayOf(stripped))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.execSQL(
                "INSERT INTO chapters (id, novelId, number, title, url, isDownloaded, content, downloadedAt, fetchedAt, chapterNumber, uploadDate) " +
                    "VALUES ('c1', 'n', 7, 'Seven', 'u7', 1, 'text body', 99, 5, 7.5, 123)"
            )
            it.execSQL("PRAGMA writable_schema=ON")
            val novelsDdl38 = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='novels'", null).use { c -> c.moveToFirst(); c.getString(0) }
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='novels'", arrayOf(novelsDdl38.replace(Regex(",\\s*`genres` TEXT"), "").replace(Regex(",\\s*`liked` INTEGER NOT NULL"), "").replace(Regex(",\\s*`rating` INTEGER NOT NULL"), "")))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.version = 36
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_36_37, AppDatabase.MIGRATION_37_38, AppDatabase.MIGRATION_38_39, AppDatabase.MIGRATION_39_40, AppDatabase.MIGRATION_40_41, AppDatabase.MIGRATION_41_42, AppDatabase.MIGRATION_42_43, AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val row = migrated.chapterDao().getChapterById("c1")!!
            assertEquals(7, row.number)
            assertEquals("Seven", row.title)
            assertEquals("u7", row.url)
            assertEquals("text body", row.content)
            assertEquals(true, row.isDownloaded)
            assertEquals(99L, row.downloadedAt)
            assertEquals(5L, row.fetchedAt)
            assertEquals(7.5, row.chapterNumber!!, 0.0)
            assertEquals(123L, row.uploadDate)
            assertNull(row.originNovelId)
            val dao = migrated.mergeDao()
            assertTrue(dao.getMembers("n").isEmpty())
            assertTrue(dao.getChapters("n").isEmpty())
            dao.upsertMember(MergeMemberEntity("n", "n", 0, "T", addedAt = 1))
            dao.upsertChapters(listOf(MergeChapterEntity("n", "c1", 0, 1, null, "One", "u1")))
            assertEquals(1, dao.getMembers("n").size)
            assertEquals(1, dao.getChapters("n").size)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
