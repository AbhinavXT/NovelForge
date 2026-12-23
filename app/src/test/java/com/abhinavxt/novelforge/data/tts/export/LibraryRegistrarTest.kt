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

    private suspend fun parts() = AudiobookSource.readParts(entries().single().rootUri)
    private suspend fun uris() = parts().parts.map { it.uri }

    @Test
    fun singleVolumeBecomesOneTrackBook() = runBlocking {
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/b.m4b", 1, 1, 9)))
        val e = entries().single()
        assertEquals("My Book", e.title)
        assertEquals("Some Author", e.author)
        assertEquals(listOf("file:///m/b.m4b"), uris())
        assertEquals(AudiobookRepository.idForExport("n1"), e.id)
        assertEquals(LibraryRegistrar.fingerprint(spec), parts().fingerprint)
    }

    @Test
    fun severalVolumesAreOrderedByVolume() = runBlocking {
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/b2.m4b", 2, 5, 9), o("file:///m/b1.m4b", 1, 1, 4)))
        assertEquals(listOf("file:///m/b1.m4b", "file:///m/b2.m4b"), uris())
    }

    @Test
    fun reRegisterIsIdempotentAndKeepsPositionOnExistingTrack() = runBlocking {
        val outs = listOf(o("file:///m/b.m4b", 1, 1, 9))
        reg.onJobDone("j1", "My Book", spec, outs)
        repo.savePosition(AudiobookRepository.idForExport("n1"), "file:///m/b.m4b", 5000, 1.5f)
        reg.onJobDone("j1", "My Book", spec, outs)
        val e = entries().single()
        assertEquals(1.5f, e.speed, 0f)
        assertEquals(5000L, e.positionMs)
        assertEquals("file:///m/b.m4b", e.trackUri)
    }

    @Test
    fun appendReplacesVolumesAndResetsPositionOfGoneTrack() = runBlocking {
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/b1.m4b", 1, 1, 4)))
        repo.savePosition(AudiobookRepository.idForExport("n1"), "file:///m/b1.m4b", 900, 1f)
        present -= "file:///m/b1.m4b"
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/b1v2.m4b", 1, 1, 6), o("file:///m/b2.m4b", 2, 7, 9)))
        assertEquals(listOf("file:///m/b1v2.m4b", "file:///m/b2.m4b"), uris())
        assertEquals(0L, entries().single().positionMs)
    }

    @Test
    fun voiceChangeReplacesTheEdition() = runBlocking {
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/c1.m4a", 0, 1), o("file:///m/c2.m4a", 0, 2)))
        val other = spec.copy(voice = spec.voice.copy(speakerId = 7))
        reg.onJobDone("j1", "My Book", other, listOf(o("file:///n/c3.m4a", 0, 3)))
        assertEquals(listOf("file:///n/c3.m4a"), uris())
        assertEquals(LibraryRegistrar.fingerprint(other), parts().fingerprint)
    }

    @Test
    fun m4bToChapterFilesAndBack() = runBlocking {
        val chapters = spec.copy(format = ExportFormat.M4A_CHAPTERS)
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/b1.m4b", 1, 1, 9)))
        reg.onJobDone("j1", "My Book", chapters, listOf(o("file:///m/c1.m4a", 0, 1)))
        assertEquals(listOf("file:///m/c1.m4a"), uris())
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/b1.m4b", 1, 1, 9)))
        assertEquals(listOf("file:///m/b1.m4b"), uris())
    }

    @Test
    fun earlierRangeAfterLaterRangeIsSortedByChapter() = runBlocking {
        val spec2 = spec.copy(format = ExportFormat.M4A_CHAPTERS)
        reg.onJobDone("j1", "My Book", spec2, listOf(o("file:///m/c5.m4a", 0, 5), o("file:///m/c6.m4a", 0, 6)))
        reg.onJobDone("j1", "My Book", spec2, listOf(o("file:///m/c1.m4a", 0, 1), o("file:///m/c2.m4a", 0, 2)))
        assertEquals(
            listOf("file:///m/c1.m4a", "file:///m/c2.m4a", "file:///m/c5.m4a", "file:///m/c6.m4a"), uris()
        )
    }

    @Test
    fun sameChapterRerenderedUnderNewNameReplacesOldFile() = runBlocking {
        val spec2 = spec.copy(format = ExportFormat.M4A_CHAPTERS)
        reg.onJobDone("j1", "My Book", spec2, listOf(o("file:///m/c1.m4a", 0, 1), o("file:///m/c2.m4a", 0, 2)))
        reg.onJobDone("j1", "My Book", spec2, listOf(o("file:///m/c1 (2).m4a", 0, 1)))
        assertEquals(listOf("file:///m/c1 (2).m4a", "file:///m/c2.m4a"), uris())
        // Same file name again: still one track.
        reg.onJobDone("j1", "My Book", spec2, listOf(o("file:///m/c1 (2).m4a", 0, 1)))
        assertEquals(listOf("file:///m/c1 (2).m4a", "file:///m/c2.m4a"), uris())
    }

    @Test
    fun missingFilesAreSkipped() = runBlocking {
        val a = o("file:///m/c1.m4a", 0, 1)
        val b = o("file:///m/c2.m4a", 0, 2)
        present -= a.uri
        reg.onJobDone("j1", "My Book", spec, listOf(a, b))
        assertEquals(listOf("file:///m/c2.m4a"), uris())
    }

    @Test
    fun nothingLeftOnDiskMeansNoEntryAndKeepsTheOldOne() = runBlocking {
        val a = o("file:///m/c1.m4a", 0, 1)
        present.clear()
        reg.onJobDone("j1", "My Book", spec, listOf(a))
        assertEquals(0, entries().size)
        reg.onJobDone("j1", "My Book", spec, listOf(o("file:///m/c1.m4a", 0, 1)))
        present.clear()
        reg.onJobDone("j1", "My Book", spec, listOf(a))
        assertEquals(listOf("file:///m/c1.m4a"), uris())
    }

    @Test
    fun addToLibraryOffRegistersNothing() = runBlocking {
        reg.onJobDone("j1", "My Book", spec.copy(addToLibrary = false), listOf(o("file:///m/b.m4b", 1, 1)))
        assertEquals(0, entries().size)
    }
}
