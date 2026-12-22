package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Migration45To46Test {

    @Test
    fun migration45To46DropsChapterReactions() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-45-46.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v45" file from the current schema by adding the old table back.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL(
                "CREATE TABLE IF NOT EXISTS `chapter_reactions` (`chapterId` TEXT NOT NULL, `novelId` TEXT NOT NULL, " +
                    "`emoji` TEXT NOT NULL, `note` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`chapterId`))"
            )
            it.execSQL("CREATE INDEX IF NOT EXISTS `index_chapter_reactions_novelId` ON `chapter_reactions` (`novelId`)")
            it.execSQL("INSERT INTO chapter_reactions VALUES ('c1', 'n1', 'x', NULL, 1)")
            it.version = 45
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_45_46, AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            migrated.openHelper.writableDatabase.query(
                "SELECT name FROM sqlite_master WHERE name LIKE '%chapter_reactions%'"
            ).use { assertEquals(0, it.count) }
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
