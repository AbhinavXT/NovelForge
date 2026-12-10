package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
class Migration40To41Test {

    @Test
    fun migration40To41CreatesRecImpressionsAndRoomAcceptsIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "mig-40-41.db"
        context.deleteDatabase(name)
        // No exported schemas exist: build a "v40" file from the current schema by dropping the v41 table.
        Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build().apply { openHelper.writableDatabase; close() }
        android.database.sqlite.SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use {
            it.execSQL("DROP TABLE rec_impressions")
            it.version = 40
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_40_41).allowMainThreadQueries().build()
        try {
            val dao = migrated.recommendationDao()
            dao.recordShown("NOVEL|a", 1, 100)
            dao.recordShown("NOVEL|a", 1, 200)
            assertEquals(1, dao.getImpressions().single().timesShown)
            dao.recordShown("NOVEL|a", 2, 300)
            assertEquals(2, dao.getImpressions().single().timesShown)
            dao.markOpened("NOVEL|a", 2, 400)
            assertEquals(0, dao.getImpressions().single().timesShown)
            dao.clearImpressions()
            assertTrue(dao.getImpressions().isEmpty())
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
