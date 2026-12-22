package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.DownloadQueueEntity
import com.abhinavxt.novelforge.data.database.DownloadQueueStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadSchedulingTest {

    private fun row(novel: String, n: Int, addedAt: Long = n.toLong()) = DownloadQueueEntity(
        chapterId = "$novel-$n", novelId = novel, novelTitle = novel,
        chapterNumber = n, chapterTitle = "Ch $n", chapterUrl = "u$n", addedAt = addedAt
    )

    @Test
    fun sourceKeyIsTheIdPrefix() {
        assertEquals("royalroad", sourceKey("royalroad_123"))
        assertEquals("local", sourceKey("local"))
    }

    @Test
    fun pickNextTakesTheFirstRowWhenNothingIsBusy() {
        val rows = listOf(row("a_1", 1), row("b_1", 2))
        assertEquals("a_1-1", pickNext(rows, emptySet())!!.chapterId)
    }

    @Test
    fun pickNextSkipsBusySourcesInsteadOfWaiting() {
        val rows = listOf(row("a_1", 1), row("a_1", 2), row("b_1", 3))
        assertEquals("b_1-3", pickNext(rows, setOf("a"))!!.chapterId)
    }

    @Test
    fun pickNextReturnsNullWhenAllBusyOrEmpty() {
        assertNull(pickNext(listOf(row("a_1", 1), row("b_1", 2)), setOf("a", "b")))
        assertNull(pickNext(emptyList(), emptySet()))
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val queue = DownloadQueue(db.downloadQueueDao(), db.chapterDao())

    @After
    fun close() = db.close()

    @Test
    fun claimNextMarksTheRowDownloadingSoItIsNotPickedAgain() = runBlocking {
        db.downloadQueueDao().insertAll(listOf(row("a_1", 1), row("a_1", 2)))
        val first = queue.claimNext(emptySet())!!
        val second = queue.claimNext(emptySet())!!
        assertEquals("a_1-1", first.chapterId)
        assertEquals("a_1-2", second.chapterId)
        assertNull(queue.claimNext(emptySet()))
    }

    @Test
    fun lanesUnderOneLockNeverShareARowOrASource() = runBlocking {
        val rows = (1..6).map { row("a_1", it) } + (1..6).map { row("b_1", it) } + (1..6).map { row("c_1", it) }
        db.downloadQueueDao().insertAll(rows)
        val lock = Mutex()
        val busy = HashSet<String>()
        val taken = java.util.Collections.synchronizedList(mutableListOf<String>())
        var violation = false
        val inFlight = HashMap<String, Int>()

        (1..3).map {
            async(kotlinx.coroutines.Dispatchers.Default) {
                while (true) {
                    val claimed = lock.withLock {
                        queue.claimNext(busy)?.also { busy += sourceKey(it.novelId) }
                    }
                    if (claimed == null) {
                        if (queue.next() == null) break
                        kotlinx.coroutines.delay(1)
                        continue
                    }
                    val key = sourceKey(claimed.novelId)
                    lock.withLock {
                        inFlight[key] = (inFlight[key] ?: 0) + 1
                        if (inFlight[key]!! > 1) violation = true
                    }
                    taken += claimed.chapterId
                    kotlinx.coroutines.delay(1)
                    queue.attempt(claimed) { "text" }
                    lock.withLock { inFlight[key] = inFlight[key]!! - 1; busy -= key }
                }
            }
        }.awaitAll()

        assertEquals(18, taken.size)
        assertEquals(18, taken.toSet().size)
        assertTrue(!violation)
        assertEquals(0, queue.pendingCount())
    }

    @Test
    fun moveToTopPutsASeriesFirstAndLeavesDownloadingRowsAlone() = runBlocking {
        val dao = db.downloadQueueDao()
        dao.insertAll(listOf(row("a_1", 1, 100), row("b_1", 1, 200), row("b_1", 2, 201), row("c_1", 1, 300)))
        dao.markDownloading("a_1-1")
        queue.moveToTop("c_1")
        assertEquals(listOf("c_1-1", "b_1-1", "b_1-2"), dao.queuedInOrder().map { it.chapterId })
        queue.moveToTop("b_1")
        assertEquals("b_1-1", dao.queuedInOrder().first().chapterId)
        assertEquals(DownloadQueueStatus.DOWNLOADING, dao.observeAll().first().first { it.chapterId == "a_1-1" }.status)
    }

    @Test
    fun retryOneRequeuesOnlyThatFailedRow() = runBlocking {
        val dao = db.downloadQueueDao()
        dao.insertAll(listOf(row("a_1", 1), row("a_1", 2)))
        dao.markFailed("a_1-1", 3, "boom")
        dao.markFailed("a_1-2", 3, "boom")
        queue.retryOne("a_1-2")
        assertEquals(listOf("a_1-2"), dao.queuedInOrder().map { it.chapterId })
    }

    @Test
    fun nextQueuedExcludingSkipsBusySourcesInQueueOrder() = runBlocking {
        val dao = db.downloadQueueDao()
        dao.insertAll(listOf(row("a_1", 1), row("a_2", 2), row("b_1", 3), row("c_1", 4)))
        assertEquals("a_1-1", dao.nextQueuedExcluding(emptyList(), "")!!.chapterId)
        assertEquals("b_1-3", dao.nextQueuedExcluding(listOf("a"), "")!!.chapterId)
        assertEquals("c_1-4", dao.nextQueuedExcluding(listOf("a", "b"), "")!!.chapterId)
        assertNull(dao.nextQueuedExcluding(listOf("a", "b", "c"), ""))
        dao.markDownloading("c_1-4")
        assertNull(dao.nextQueuedExcluding(listOf("a", "b"), ""))
    }
}
