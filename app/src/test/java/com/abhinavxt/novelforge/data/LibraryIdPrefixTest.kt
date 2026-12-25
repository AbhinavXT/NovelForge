package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.MergeMemberEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryIdPrefixTest {

    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(), AppDatabase::class.java
    ).allowMainThreadQueries().build()

    @After
    fun close() = db.close()

    private fun novel(id: String) = NovelEntity(
        id = id, title = id, author = "", coverUrl = null, description = "", source = "", status = "", totalChapters = 0
    )

    @Test
    fun `id prefixes cover novels and merge members, once each`() = runBlocking {
        listOf("rr_1", "rr_2", "js-foo_a_b", "noprefix").forEach { db.novelDao().insertNovel(novel(it)) }
        db.mergeDao().upsertMember(
            MergeMemberEntity(memberId = "wtr_3~x", entryId = "rr_1", priority = 1, title = "t", addedAt = 0)
        )
        assertEquals(setOf("rr", "js-foo", "wtr"), db.novelDao().getIdPrefixes().toSet())
    }
}
