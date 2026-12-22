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
class Migration42To43Test {

    @Test
    fun migration42To43CreatesLikedBooks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-42-43.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v42" file from the current schema by dropping the v43 table.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("DROP TABLE liked_books")
            it.version = 42
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_42_43, AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45, AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val dao = migrated.likedBookDao()
            assertTrue(dao.getAll().isEmpty())
            dao.put(LikedBookEntity("n1", "s", "T", "A", null, "NOVEL", "g1\ng2", 1))
            assertEquals("T", dao.get("n1")!!.title)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
