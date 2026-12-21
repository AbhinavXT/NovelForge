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
class Migration43To44Test {

    @Test
    fun migration43To44CreatesChapterReactionsTable() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-43-44.db"
        context.deleteDatabase(name)
        // No exported schemas exist: open the current schema, drop the table, and run the v44 step on it with raw SQL.
        val room = Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build()
        try {
            val db = room.openHelper.writableDatabase
            db.execSQL("DROP TABLE IF EXISTS chapter_reactions")
            AppDatabase.MIGRATION_43_44.migrate(db)
            db.query("SELECT name FROM sqlite_master WHERE name = 'chapter_reactions'").use { assertEquals(1, it.count) }
        } finally {
            room.close()
        }
        context.deleteDatabase(name)
        Unit
    }
}
