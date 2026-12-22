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
class Migration33To34Test {

    @Test
    fun migration33To34AddsNullableColumnsAndPassesRoomValidation() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-33-34.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v33" file from the current schema by stripping the new columns.
        val first = Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build()
        first.novelDao().insertNovel(NovelEntity("n", "Book", "", null, "", "fake", "", 1))
        first.chapterDao().insertChapters(listOf(ChapterEntity("a", "n", 1, "T", "u")))
        first.close()
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            fun strip(table: String, column: String) {
                val ddl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='$table'", null)
                    .use { c -> c.moveToFirst(); c.getString(0) }
                val stripped = ddl.replace(Regex(",\\s*`$column` TEXT"), "").replace(Regex(",\\s*`$column` INTEGER"), "").replace(Regex(",\\s*`$column` REAL"), "")
                assertTrue("$column not found in $table", stripped != ddl)
                it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='$table'", arrayOf(stripped))
            }
            it.execSQL("PRAGMA writable_schema=ON")
            strip("novels", "customCover")
            strip("chapters", "fetchedAt")
            strip("chapters", "chapterNumber")
            strip("chapters", "uploadDate")
            strip("chapters", "originNovelId")
            it.execSQL("DROP TABLE update_errors")
            val catDdl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='categories'", null).use { c -> c.moveToFirst(); c.getString(0) }
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='categories'", arrayOf(catDdl.replace(Regex(",\\s*`hidden` INTEGER NOT NULL"), "")))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.execSQL("PRAGMA writable_schema=ON")
            val novelsDdl38 = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='novels'", null).use { c -> c.moveToFirst(); c.getString(0) }
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='novels'", arrayOf(novelsDdl38.replace(Regex(",\\s*`genres` TEXT"), "").replace(Regex(",\\s*`liked` INTEGER NOT NULL"), "").replace(Regex(",\\s*`rating` INTEGER NOT NULL"), "")))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.version = 33
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_33_34, AppDatabase.MIGRATION_34_35, AppDatabase.MIGRATION_35_36, AppDatabase.MIGRATION_36_37, AppDatabase.MIGRATION_37_38, AppDatabase.MIGRATION_38_39, AppDatabase.MIGRATION_39_40, AppDatabase.MIGRATION_40_41, AppDatabase.MIGRATION_41_42, AppDatabase.MIGRATION_42_43, AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val n = migrated.novelDao().getNovelById("n")!!
            assertNull(n.customCover)
            val c = migrated.chapterDao().getChapterById("a")!!
            assertNull(c.fetchedAt)
            assertEquals("T", c.title)
            migrated.novelDao().setCustomCover("n", "/p.png")
            assertEquals("/p.png", migrated.novelDao().getCustomCover("n"))
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
