package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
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
class Migration34To35Test {

    @Test
    fun migration34To35AddsHiddenColumnAndUpdateErrorsTable() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-34-35.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v34" file from the current schema by removing the new pieces.
        val first = Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build()
        val catId = first.categoryDao().insertCategory(CategoryEntity(name = "Cultivation", createdAt = 5L))
        first.close()
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("DROP TABLE update_errors")
            it.execSQL("PRAGMA writable_schema=ON")
            val chDdl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='chapters'", null).use { c -> c.moveToFirst(); c.getString(0) }
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='chapters'", arrayOf(chDdl.replace(Regex(",\\s*`chapterNumber` REAL"), "").replace(Regex(",\\s*`uploadDate` INTEGER"), "").replace(Regex(",\\s*`originNovelId` TEXT"), "")))
            val ddl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='categories'", null)
                .use { c -> c.moveToFirst(); c.getString(0) }
            val stripped = ddl.replace(Regex(",\\s*`hidden` INTEGER NOT NULL"), "")
            assertTrue("hidden not found in categories", stripped != ddl)
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='categories'", arrayOf(stripped))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.execSQL("PRAGMA writable_schema=ON")
            val novelsDdl38 = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='novels'", null).use { c -> c.moveToFirst(); c.getString(0) }
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='novels'", arrayOf(novelsDdl38.replace(Regex(",\\s*`genres` TEXT"), "").replace(Regex(",\\s*`liked` INTEGER NOT NULL"), "").replace(Regex(",\\s*`rating` INTEGER NOT NULL"), "")))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.version = 34
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_34_35, AppDatabase.MIGRATION_35_36, AppDatabase.MIGRATION_36_37, AppDatabase.MIGRATION_37_38, AppDatabase.MIGRATION_38_39, AppDatabase.MIGRATION_39_40, AppDatabase.MIGRATION_40_41, AppDatabase.MIGRATION_41_42, AppDatabase.MIGRATION_42_43, AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val cat = migrated.categoryDao().getAllCategoriesOnce().single()
            assertEquals(catId, cat.id)
            assertEquals("Cultivation", cat.name)
            assertFalse(cat.hidden)
            assertEquals(0, migrated.updateErrorDao().count().first())
            migrated.categoryDao().setHidden(catId, true)
            assertEquals(listOf(catId), migrated.categoryDao().observeHiddenCategoryIds().first())
            migrated.updateErrorDao().upsert(UpdateErrorEntity("n", "Book", "boom", 1L))
            assertEquals("boom", migrated.updateErrorDao().observeAll().first().single().message)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
