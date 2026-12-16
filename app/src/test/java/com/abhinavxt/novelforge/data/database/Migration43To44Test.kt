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
class Migration43To44Test {

    @Test
    fun migration43To44CreatesChapterReactions() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-43-44.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v43" file from the current schema by dropping the v44 table.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("DROP TABLE chapter_reactions")
            it.version = 43
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_43_44, AppDatabase.MIGRATION_44_45).allowMainThreadQueries().build()
        try {
            val dao = migrated.chapterReactionDao()
            assertTrue(dao.getAll().isEmpty())
            dao.upsert(ChapterReactionEntity("c1", "n1", "❤️", "nice", 1))
            dao.upsert(ChapterReactionEntity("c1", "n1", "😂", null, 2))
            assertEquals(listOf("😂"), dao.getAll().map { it.emoji })
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
