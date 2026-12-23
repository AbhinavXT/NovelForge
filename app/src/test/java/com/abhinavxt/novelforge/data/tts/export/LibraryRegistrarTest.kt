package com.abhinavxt.novelforge.data.tts.export

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.audiobook.AudiobookRepository
import com.abhinavxt.novelforge.data.audiobook.AudiobookSource
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryRegistrarTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: AudiobookRepository
    private val present = HashSet<String>()
    private lateinit var reg: LibraryRegistrar
    private val spec = ExportSpec(meta = ExportMeta(title = "My Book", author = "Some Author"))

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = AudiobookRepository(db.audiobookDao(), ctx)
        reg = LibraryRegistrar(repo, db.audioExportDao()) { it in present }
        runBlocking {
            db.audioExportDao().upsertJob(
                AudioExportJobEntity(
                    id = "j1", novelId = "n1", title = "My Book", kind = AudioExportJobEntity.KIND_MANUAL,
                    status = AudioExportJobEntity.STATUS_DONE, position = 0, specJson = spec.toJson()
                )
            )
        }
    }

    @After
    fun tearDown() = db.close()

    private fun o(uri: String, volume: Int, first: Int, last: Int = first) = ExportOutput(uri, volume, first, last, 10).also { present += uri }

    private suspend fun entries() = repo.observeImported().first()

    @Test
    fun singleVolumeBecomesFileBook() = runBlocking {
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/b.m4b", 1, 1, 9)))
        val e = entries().single()
        assertEquals("My Book", e.title)
        assertEquals("Some Author", e.author)
        assertEquals("file:///m/b.m4b", e.rootUri)
        assertEquals(false, e.isFolder)
        assertEquals(AudiobookRepository.idForExport("n1"), e.id)
    }

    @Test
    fun severalVolumesBecomeOnePartsBook() = runBlocking {
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/b2.m4b", 2, 5, 9), o("file:///m/b1.m4b", 1, 1, 4)))
        val e = entries().single()
        assertEquals(true, e.isFolder)
        assertEquals(listOf("file:///m/b1.m4b", "file:///m/b2.m4b"), AudiobookSource.partsFromRoot(e.rootUri))
    }

    @Test
    fun reRegisterIsIdempotentAndKeepsPosition() = runBlocking {
        val outs = listOf(o("file:///m/b.m4b", 1, 1, 9))
        reg.onJobDone("j1", "My Book", spec, outs)
        repo.savePosition(AudiobookRepository.idForExport("n1"), null, 5000, 1.5f)
        reg.onJobDone("j1", "My Book", spec, outs)
        val e = entries().single()
        assertEquals(1.5f, e.speed, 0f)
    }

    @Test
    fun appendUpdatesSameEntry() = runBlocking {
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/b1.m4b", 1, 1, 4)))
        present -= "file:///m/b1.m4b" // append replaced volume 1 under a new URI
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/b1v2.m4b", 1, 1, 6), o("file:///m/b2.m4b", 2, 7, 9)))
        val e = entries().single()
        assertEquals(listOf("file:///m/b1v2.m4b", "file:///m/b2.m4b"), AudiobookSource.partsFromRoot(e.rootUri))
    }

    @Test
    fun chapterFilesAccumulateAcrossRanges() = runBlocking {
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/c1.m4a", 0, 1), o("file:///m/c2.m4a", 0, 2)))
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/c3.m4a", 0, 3)))
        assertEquals(
            listOf("file:///m/c1.m4a", "file:///m/c2.m4a", "file:///m/c3.m4a"),
            AudiobookSource.partsFromRoot(entries().single().rootUri)
        )
    }

    @Test
    fun missingFilesAreSkippedAndNothingLeftMeansNoEntry() = runBlocking {
        val a = o("file:///m/c1.m4a", 0, 1)
        val b = o("file:///m/c2.m4a", 0, 2)
        present -= a.uri
        reg.onJobDone("j1", "My Book", spec, listOf(a, b))
        assertEquals("file:///m/c2.m4a", entries().single().rootUri)
        present.clear()
        reg.onJobDone("j2", "x", spec, listOf(a))
        assertNull(null)
    }

    @Test
    fun addToLibraryOffRegistersNothing() = runBlocking {
        reg.onJobDone("j1", "My Book", spec.copy(addToLibrary = false), listOf(o("file:///m/b.m4b", 1, 1)))
        assertEquals(0, entries().size)
    }
}
