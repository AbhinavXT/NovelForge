package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecommendationDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: RecommendationDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.recommendationDao()
    }

    @After
    fun tearDown() = db.close()

    private fun rec(id: String, title: String, rank: Int, type: String = "NOVEL") = RecommendationEntity(
        id = id, contentType = type, sourceId = "src", title = title, author = "A", coverUrl = null, description = "",
        genres = null, score = 1.0, rank = rank, reasonKind = "POPULAR", reasonLabel = "Src", reasonNovelId = null, createdAt = 1
    )

    private fun novel(id: String, genres: String? = null) = NovelEntity(
        id = id, title = "T$id", author = "A", coverUrl = null, description = "", source = "S", status = "Ongoing",
        totalChapters = 0, genres = genres
    )

    @Test
    fun cardLeavesLiveFlowWhenBookIsAdded() = runBlocking {
        val manga = "js-mangakatana_aHR0cHM6Ly9tYW5nYWthdGFuYS5jb20vbWFuZ2EvaG93LXRv"
        dao.replaceForType("MANGA", listOf(rec(manga, "How to Love", 0, "MANGA")))
        val seen = mutableListOf<List<String>>()
        val job = launch(Dispatchers.IO) { dao.observe("MANGA").collect { seen += it.map { r -> r.id } } }
        withTimeout(5000) { while (seen.isEmpty()) delay(20) }
        db.withTransaction { db.novelDao().insertNovel(novel(manga)); db.novelDao().setLiked(manga, true) }
        withTimeout(5000) { while (seen.last().isNotEmpty()) delay(20) }
        job.cancel()
        assertEquals(listOf(manga), seen.first())
    }

    @Test
    fun observeAppliesReadTimeExclusions() = runBlocking {
        dao.replaceForType("NOVEL", listOf(
            rec("lib", "In Library", 0), rec("member", "A Member", 1), rec("dis", "Dismissed Book!", 2), rec("ok", "Fresh", 3)
        ))
        db.novelDao().insertNovel(novel("lib"))
        db.mergeDao().upsertMember(MergeMemberEntity("member", "lib", 1, "A Member", addedAt = 1))
        // Dismissed by another source's id: only the title key matches.
        dao.dismiss(RecDismissalEntity("NOVEL|dismissed book", "other-id", "Dismissed Book", 1))
        assertEquals(listOf("ok"), dao.observe("NOVEL").first().map { it.id })

        dao.undismiss("NOVEL|dismissed book")
        assertEquals(listOf("dis", "ok"), dao.observe("NOVEL").first().map { it.id })
        assertEquals(0, dao.dismissalCount())
    }

    @Test
    fun replaceForTypeOnlyTouchesThatTypeAndOrdersByRank() = runBlocking {
        dao.replaceForType("NOVEL", listOf(rec("a", "A", 1), rec("b", "B", 0)))
        dao.replaceForType("MANGA", listOf(rec("m", "M", 0, "MANGA")))
        dao.replaceForType("NOVEL", listOf(rec("c", "C", 0)))
        assertEquals(listOf("c"), dao.observe("NOVEL").first().map { it.id })
        assertEquals(listOf("m"), dao.observe("MANGA").first().map { it.id })
        dao.clearRecommendations()
        assertTrue(dao.observe("MANGA").first().isEmpty())
    }

    @Test
    fun failedReplaceKeepsPreviousRows() = runBlocking {
        dao.replaceForType("NOVEL", listOf(rec("old", "Old", 0)))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER boom BEFORE INSERT ON recommendations WHEN NEW.title = 'BOOM' BEGIN SELECT RAISE(ABORT, 'boom'); END"
        )
        val failed = runCatching { dao.replaceForType("NOVEL", listOf(rec("new", "New", 0), rec("x", "BOOM", 1))) }
        assertTrue(failed.isFailure)
        assertEquals(listOf("old"), dao.observe("NOVEL").first().map { it.id })
    }

    @Test
    fun setGenresNeverWipes() = runBlocking {
        db.novelDao().insertNovel(novel("n"))
        dao.setGenres("n", emptyList())
        assertEquals("", db.novelDao().getNovelById("n")!!.genres)
        dao.setGenres("n", listOf(" Fantasy ", "", "Action"))
        assertEquals("Fantasy\nAction", db.novelDao().getNovelById("n")!!.genres)
        dao.setGenres("n", emptyList())
        assertEquals("Fantasy\nAction", db.novelDao().getNovelById("n")!!.genres)
        dao.setGenres("missing", listOf("X"))
        assertNull(db.novelDao().getNovelById("missing"))
    }
}
