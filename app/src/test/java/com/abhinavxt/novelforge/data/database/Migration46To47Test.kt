package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Migration46To47Test {

    @Test
    fun migration46To47AddsExportTablesAndKeepsOldData() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-46-47.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v46" file from the current schema by dropping the v47 tables.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply {
            novelDao().insertNovel(
                NovelEntity(
                    id = "n1", title = "Old Book", author = "A", coverUrl = null, description = "", source = "S",
                    status = "Ongoing", totalChapters = 0
                )
            )
            close()
        }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("DROP TABLE `audio_export_chapters`")
            it.execSQL("DROP TABLE `audio_export_jobs`")
            it.execSQL("DROP TABLE `audio_book_settings`")
            it.version = 46
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_46_47).allowMainThreadQueries().build()
        try {
            val sqlite = migrated.openHelper.writableDatabase
            val tables = mutableSetOf<String>()
            sqlite.query("SELECT name FROM sqlite_master WHERE type = 'table'").use {
                while (it.moveToNext()) tables += it.getString(0)
            }
            assertEquals(
                setOf("audio_export_jobs", "audio_export_chapters", "audio_book_settings"),
                tables.intersect(setOf("audio_export_jobs", "audio_export_chapters", "audio_book_settings"))
            )
            sqlite.query("SELECT title FROM novels WHERE id = 'n1'").use {
                assertEquals(1, it.count); it.moveToFirst(); assertEquals("Old Book", it.getString(0))
            }
            // The DAO works against the migrated tables (Room also validated the schema on open).
            val dao = migrated.audioExportDao()
            dao.upsertBookSettings(AudioBookSettingsEntity("n1", "{}"))
            assertNotNull(dao.getBookSettings("n1"))
            assertEquals(false, dao.getBookSettings("n1")!!.autoExport)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
