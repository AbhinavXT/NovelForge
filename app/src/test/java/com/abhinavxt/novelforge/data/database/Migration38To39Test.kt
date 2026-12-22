package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Migration38To39Test {

    @Test
    fun migration38To39CreatesAudiobooksTableAndSavePositionUpdatesOneRow() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-38-39.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v38" file from the current schema by dropping the v39 table.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("DROP TABLE audiobooks")
            it.execSQL("PRAGMA writable_schema=ON")
            val ddl = it.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='novels'", null)
                .use { c -> c.moveToFirst(); c.getString(0) }
            it.execSQL("UPDATE sqlite_master SET sql=? WHERE type='table' AND name='novels'", arrayOf(ddl.replace(Regex(",\\s*`liked` INTEGER NOT NULL"), "").replace(Regex(",\\s*`rating` INTEGER NOT NULL"), "")))
            it.execSQL("PRAGMA writable_schema=OFF")
            it.version = 38
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_38_39, AppDatabase.MIGRATION_39_40, AppDatabase.MIGRATION_40_41, AppDatabase.MIGRATION_41_42, AppDatabase.MIGRATION_42_43, AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val dao = migrated.audiobookDao()
            assertNull(dao.get("a"))
            dao.upsert(AudiobookEntity("a", "A", null, "content://a", false, "imported", null, addedAt = 1))
            dao.upsert(AudiobookEntity("b", "B", "Au", "content://b", true, "imported", null, addedAt = 2))
            dao.savePosition("a", "content://a/t1", 1234L, 1.5f, 99L)
            val a = dao.get("a")!!
            assertEquals("content://a/t1", a.trackUri)
            assertEquals(1234L, a.positionMs)
            assertEquals(1.5f, a.speed, 0f)
            assertEquals(99L, a.lastPlayedAt)
            val b = dao.get("b")!!
            assertNull(b.trackUri)
            assertEquals(0L, b.positionMs)
            assertNull(b.lastPlayedAt)
            dao.delete("b")
            assertNotNull(dao.get("a"))
            assertNull(dao.get("b"))
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
