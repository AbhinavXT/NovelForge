package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The merge UI's view models: the merge preview/confirm/refusal paths and the Sources sheet actions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MergeUiViewModelTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository
    private val scope = CoroutineScope(Dispatchers.Default)

    private val E = "rr_1"
    private val M = "nb_9"

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = NovelRepository(db)
    }

    @After
    fun tearDown() = db.close()

    // ── helpers ─────────────────────────────────────────────

    private fun cid(novel: String, n: Int) = "$novel:c$n"
    private fun chapters(novel: String, nums: IntRange) = nums.mapIndexed { i, n ->
        Chapter(id = cid(novel, n), number = i + 1, title = "Chapter $n", url = "https://$novel/$n")
    }
    private fun novel(id: String, nums: IntRange) = Novel(id, "Book", "Au", null, "d", "src", "Ongoing", chapters(id, nums))

    private suspend fun seed(id: String, nums: IntRange) {
        db.novelDao().insertNovel(
            NovelEntity(
                id = id, title = "Book", author = "Au", coverUrl = null, description = "d", source = "src", status = "Ongoing",
                totalChapters = nums.count(), previousTotalChapters = nums.count(), addedToLibraryAt = 1000L,
            )
        )
        db.chapterDao().insertChapters(chapters(id, nums).map {
            ChapterEntity(id = it.id, novelId = id, number = it.number, title = it.title, url = it.url)
        })
    }

    private suspend fun download(id: String) {
        val c = db.chapterDao().getChapterById(id)!!
        db.chapterDao().insertChapter(c.copy(isDownloaded = true, content = "text of $id", downloadedAt = 1L))
    }

    private fun <T> await(flow: kotlinx.coroutines.flow.Flow<T>, ok: (T) -> Boolean): T =
        runBlocking { withTimeout(10_000) { flow.first(ok) } }

    private fun mergeVm(target: Novel): MigrationViewModel =
        MigrationViewModel(repo, E, "Book", target, "SrcB", mergeMode = true, scope = scope)

    private fun sourcesVm(fetch: (suspend (String) -> Novel?)? = null) = MergeSourcesViewModel(repo, E, fetch, scope)

    private fun mergedSetup() = runBlocking {
        seed(E, 1..3)
        repo.mergeRepository.mergeInto(E, novel(M, 2..5))
    }

    // ── merge preview, confirm, refusal ─────────────────────

    @Test
    fun mergePreview_countsSharedAndAddedAndChangesNothing() = runBlocking {
        seed(E, 1..3)
        val vm = mergeVm(novel(M, 2..5))
        val p = await(vm.state) { it is MigrationState.MergePreview } as MigrationState.MergePreview
        assertEquals(3, p.entryChapters)
        assertEquals(4, p.targetChapters)
        assertEquals(2, p.sharedChapters)
        assertEquals(2, p.addedChapters)
        assertEquals(5, p.totalAfter)
        assertFalse(p.inLibrary)
        assertNull(p.refusal)
        assertFalse(repo.isMergedEntry(E))
    }

    @Test
    fun mergePreview_marksALibraryTarget() = runBlocking {
        seed(E, 1..3)
        seed(M, 2..5)
        val p = await(mergeVm(novel(M, 2..5)).state) { it is MigrationState.MergePreview } as MigrationState.MergePreview
        assertTrue(p.inLibrary)
    }

    @Test
    fun mergePreview_refusesChaptersThatCannotBeLinedUpByNumber() = runBlocking {
        seed(E, 1..3)
        val unnumbered = novel(M, 1..4).let { n ->
            n.copy(chapters = n.chapters.map { it.copy(title = "Interlude ${it.id.takeLast(1)}x") })
        }
        val p = await(mergeVm(unnumbered).state) { it is MigrationState.MergePreview } as MigrationState.MergePreview
        assertNotNull(p.refusal)
    }

    @Test
    fun merge_appliesAndReportsTheNewTotal() = runBlocking {
        seed(E, 1..3)
        val target = novel(M, 2..5)
        val vm = mergeVm(target)
        await(vm.state) { it is MigrationState.MergePreview }
        vm.merge(target, "SrcB")
        val done = await(vm.state) { it is MigrationState.Merged } as MigrationState.Merged
        assertEquals(5, done.outcome.totalChapters)
        assertTrue(repo.isMergedEntry(E))
    }

    @Test
    fun merge_askedToDiscardDownloads_confirmsBeforeChangingAnything() = runBlocking {
        seed(E, 1..3)
        seed(M, 1..3)
        download(cid(E, 2))
        download(cid(M, 2))
        val target = novel(M, 1..3)
        val vm = mergeVm(target)
        await(vm.state) { it is MigrationState.MergePreview }

        vm.merge(target, "SrcB")
        val ask = await(vm.state) { it is MigrationState.ConfirmDiscard } as MigrationState.ConfirmDiscard
        assertEquals(1, ask.discarded)
        assertFalse("nothing changes before the user agrees", repo.isMergedEntry(E))

        vm.merge(target, "SrcB", confirmDiscard = true)
        await(vm.state) { it is MigrationState.Merged }
        assertTrue(repo.isMergedEntry(E))
    }

    @Test
    fun merge_refusedTargetShowsTheRefusalMessage() = runBlocking {
        seed(E, 1..3)
        val empty = novel(M, 2..5).copy(chapters = emptyList())
        val vm = mergeVm(empty)
        val p = await(vm.state) { it is MigrationState.MergePreview } as MigrationState.MergePreview
        assertNotNull(p.refusal)
        vm.merge(empty, "SrcB")
        val failed = await(vm.state) { it is MigrationState.Failed } as MigrationState.Failed
        assertTrue(failed.message.isNotBlank())
        assertFalse(repo.isMergedEntry(E))
    }

    @Test
    fun mergePreview_refusesATargetThatIsAlreadyAMemberOfAnotherMergedBook() = runBlocking {
        mergedSetup()
        val other = "rr_2"
        seed(other, 1..3)
        val vm = MigrationViewModel(repo, other, "Book", novel(M, 2..5), "SrcB", mergeMode = true, scope = scope)
        val p = await(vm.state) { it is MigrationState.MergePreview } as MigrationState.MergePreview
        assertTrue(p.refusal!!.contains("already part of"))
    }

    @Test
    fun migrateNovel_refusesMergedBooksAndMergeMembers() = runBlocking {
        mergedSetup()
        val other = "rr_2"
        seed(other, 1..3)
        fun refused(block: suspend () -> Unit): Boolean = try {
            runBlocking { block() }; false
        } catch (e: com.abhinavxt.novelforge.data.UserFacingException) { true }
        assertTrue("merged book as the source of a move", refused { repo.migrateNovel(E, novel("x_1", 1..3)) })
        assertTrue("merge member as the target", refused { repo.migrateNovel(other, novel(M, 1..3)) })
        assertTrue(repo.isMergedEntry(E))
    }

    // ── Sources sheet ───────────────────────────────────────

    @Test
    fun sources_moveChangesPriorityOrder() = runBlocking {
        mergedSetup()
        val vm = sourcesVm()
        vm.move(M, -1, applyToExisting = false).join()
        assertEquals(listOf(M, E), db.mergeDao().getMembers(E).map { it.memberId })
        vm.move(M, -1, applyToExisting = false).join()
        assertEquals("already first: nothing to do", listOf(M, E), db.mergeDao().getMembers(E).map { it.memberId })
    }

    @Test
    fun sources_splitOffMakesTheMemberABookAgain() = runBlocking {
        mergedSetup()
        val vm = sourcesVm()
        vm.splitOff(M).join()
        assertFalse(repo.isMergedEntry(E))
        assertNotNull(db.novelDao().getNovelById(M))
        assertTrue(vm.message.value!!.contains("separate book"))
    }

    @Test
    fun sources_removeWithoutDownloadsIsImmediate() = runBlocking {
        mergedSetup()
        val vm = sourcesVm()
        vm.removeMember(M).join()
        assertNull(vm.pendingRemove.value)
        assertFalse(repo.isMergedEntry(E))
        assertEquals(listOf(cid(E, 1), cid(E, 2), cid(E, 3)), db.mergeDao().getEntryRows(E).map { it.id })
    }

    @Test
    fun sources_removeWithDownloadsAsksFirstAndCancelKeepsEverything() = runBlocking {
        mergedSetup()
        download(cid(M, 4))
        val vm = sourcesVm()
        vm.removeMember(M).join()
        val pending = vm.pendingRemove.value!!
        assertEquals(1, pending.downloaded)
        assertTrue("nothing removed before confirming", repo.isMergedEntry(E))

        vm.cancelRemove()
        assertNull(vm.pendingRemove.value)
        assertTrue(repo.isMergedEntry(E))
        assertEquals("text of ${cid(M, 4)}", db.chapterDao().getChapterById(cid(M, 4))!!.content)
    }

    @Test
    fun sources_confirmedRemoveDeletesTheDownloads() = runBlocking {
        mergedSetup()
        download(cid(M, 4))
        val vm = sourcesVm()
        vm.removeMember(M).join()
        vm.confirmRemove().join()
        assertNull(vm.pendingRemove.value)
        assertFalse(repo.isMergedEntry(E))
        assertNull(db.chapterDao().getChapterById(cid(M, 4)))
    }

    @Test
    fun sources_refreshReportsASourceThatCouldNotBeReached() = runBlocking {
        mergedSetup()
        val vm = sourcesVm { id -> if (id == M) throw java.io.IOException("down") else novel(E, 1..3) }
        vm.refresh().join()
        assertTrue(vm.message.value!!.contains("Couldn't reach"))
    }

    // ── Read from... ────────────────────────────────────────

    @Test
    fun readFrom_listsTheSourcesThatHaveTheChapterAndPinsTheChosenOne() = runBlocking {
        mergedSetup()
        val vm = sourcesVm()
        vm.openReadFrom(cid(E, 2)).join()
        val state = vm.readFrom.value!!
        assertEquals(setOf(E, M), state.options.map { it.memberId }.toSet())
        assertTrue(state.options.first { it.memberId == E }.serving)

        vm.chooseReadFrom(state.options.first { it.memberId == M }).join()
        assertNull(vm.readFrom.value)
        val row = db.mergeDao().getEntryRows(E).first { it.number == 2 }
        assertEquals(cid(M, 2), row.id)
        assertEquals(M, row.originNovelId)
    }

    @Test
    fun readFrom_aChapterOnlyOneSourceHasOffersNoChoice() = runBlocking {
        mergedSetup()
        val vm = sourcesVm()
        vm.openReadFrom(cid(M, 5)).join()
        assertNull(vm.readFrom.value)
        assertEquals("Only one source has this chapter.", vm.message.value)
    }

    @Test
    fun readFrom_switchingAwayFromADownloadedCopyAsksBeforeDeletingIt() = runBlocking {
        mergedSetup()
        download(cid(E, 2))
        val vm = sourcesVm()
        vm.openReadFrom(cid(E, 2)).join()
        val m = vm.readFrom.value!!.options.first { it.memberId == M }
        vm.chooseReadFrom(m).join()
        assertEquals(m, vm.readFrom.value!!.confirmDelete)
        assertEquals("not switched yet", cid(E, 2), db.mergeDao().getEntryRows(E).first { it.number == 2 }.id)

        vm.confirmReadFromDelete().join()
        assertNull(vm.readFrom.value)
        assertEquals(cid(M, 2), db.mergeDao().getEntryRows(E).first { it.number == 2 }.id)
    }

    @Test
    fun sources_primaryHasNoSplitOrRemove_evenWhenMovedLast() = runBlocking {
        mergedSetup()
        val vm = sourcesVm()
        vm.move(E, 1, true).join()
        val members = await(vm.members) { it.size == 2 && it.last().memberId == E }
        assertTrue(vm.isPrimary(members.last()))
        assertFalse(vm.canSplitOrRemove(members.last()))
        assertTrue(vm.canSplitOrRemove(members.first()))
    }

    @Test
    fun sources_refusedSplitOffSurfacesAMessage() = runBlocking {
        mergedSetup()
        val vm = sourcesVm()
        vm.splitOff(E).join()
        assertNotNull(vm.message.value)
        assertTrue(vm.message.value!!.contains("main source"))
        assertTrue(repo.isMergedEntry(E))
    }
}
