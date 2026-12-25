package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.merge.MergeBuilder
import com.abhinavxt.novelforge.data.merge.MergeChapter
import com.abhinavxt.novelforge.data.merge.MergeOutcome
import com.abhinavxt.novelforge.data.merge.MergeRefusedException
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull

sealed interface MigrationState {
    object Searching : MigrationState
    /** [inLibraryIds]: results that are already in the library (merge mode marks them). */
    data class Results(val groups: List<SourceResults>, val inLibraryIds: Set<String> = emptySet()) : MigrationState
    object LoadingTarget : MigrationState
    /** What moving would do, shown before anything changes. */
    data class Preview(
        val target: Novel,
        val sourceName: String,
        val oldChapters: Int,
        val matchedChapters: Int,
        val progressFrom: Int?,
        val progressTo: Int?
    ) : MigrationState
    /** What merging would do (merge mode); [refusal] is set when the book can't be merged, then there is no Merge button. */
    data class MergePreview(
        val target: Novel,
        val sourceName: String,
        val entryChapters: Int,
        val targetChapters: Int,
        /** Numbers both sources list. */
        val sharedChapters: Int,
        /** Numbers only the target lists (they are added). */
        val addedChapters: Int,
        /** Target chapters without a usable number; not shown in the merged list. */
        val unnumbered: Int,
        val totalAfter: Int,
        /** The target is a library book: it is folded into this one. */
        val inLibrary: Boolean,
        val refusal: String?
    ) : MigrationState
    /** Merging would drop [discarded] downloaded chapters of the library book being folded in; asks first. */
    data class ConfirmDiscard(val target: Novel, val sourceName: String, val discarded: Int) : MigrationState
    data class Merged(val outcome: MergeOutcome, val sourceName: String) : MigrationState
    object Migrating : MigrationState
    data class Done(val result: NovelRepository.MigrationResult) : MigrationState
    data class Failed(val message: String) : MigrationState
}

/** What merging [target] into a book with [entry] chapters adds, from the chapter lists alone (nothing is changed). */
internal fun mergePreviewCounts(entry: List<Chapter>, target: Novel): MergeCounts {
    val entryKeys = entry.mapNotNull { MergeBuilder.chapterKey(it.chapterNumber, it.title) }.toSet()
    val targetKeys = target.chapters.map { MergeBuilder.chapterKey(it.chapterNumber, it.title) }
    val numbered = targetKeys.filterNotNull().toSet()
    val shared = numbered.count { it in entryKeys }
    val added = numbered.size - shared
    return MergeCounts(shared, added, targetKeys.count { it == null }, entry.size + added)
}

internal data class MergeCounts(val shared: Int, val added: Int, val unnumbered: Int, val total: Int)

/** Finds the same book on another source and moves a library novel onto it, or (merge mode) merges it in as another source. */
class MigrationViewModel(
    private val repository: NovelRepository,
    private val novelId: String,
    private val title: String,
    private val initialTarget: Novel? = null,
    private val initialSourceName: String = "",
    /** Merge the picked book into [novelId] as another source instead of moving onto it. */
    private val mergeMode: Boolean = false,
    /** Tests pass their own scope; the screen uses the view model's. */
    scope: kotlinx.coroutines.CoroutineScope? = null
) : ViewModel() {

    private val sc: kotlinx.coroutines.CoroutineScope = scope ?: viewModelScope

    private val _state = MutableStateFlow<MigrationState>(MigrationState.Searching)
    val state: StateFlow<MigrationState> = _state.asStateFlow()

    private val currentSourceId = SourceManager.getSourceFromNovelId(novelId)?.id
    private var job: Job? = null

    init {
        if (initialTarget != null) preview(initialTarget, initialSourceName) else search(title)
    }

    fun search(query: String) {
        if (query.isBlank()) return
        job?.cancel()
        if (SourceManager.getAllSources().isEmpty()) {
            _state.value = MigrationState.Failed(SourceManager.NO_SOURCES_MESSAGE)
            return
        }
        _state.value = MigrationState.Searching
        job = sc.launch {
            val sources = SourceManager.getAllSources().filter { mergeMode || it.id != currentSourceId }
            // Same isolation as the all-sources search: a dead site drops its group, nothing more.
            val results = supervisorScope {
                sources.map { source ->
                    async {
                        try {
                            (withTimeoutOrNull(12_000) { repository.searchNovels(query, source) } ?: emptyList())
                                .filter { it.id != novelId }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logger.e("Migration search failed for ${source.name}", e)
                            emptyList<NovelPreview>()
                        }
                    }
                }.awaitAll()
            }
            val groups = sources.zip(results).filter { it.second.isNotEmpty() }
                .map { (source, novels) -> SourceResults(source.name, source.id, novels) }
            val inLibrary = if (mergeMode) {
                groups.flatMap { g -> g.novels.map { it.id } }.filter { runCatching { repository.isInLibrary(it) }.getOrDefault(false) }.toSet()
            } else emptySet()
            _state.value = MigrationState.Results(groups, inLibrary)
        }
    }

    fun pick(preview: NovelPreview, sourceName: String) {
        job?.cancel()
        _state.value = MigrationState.LoadingTarget
        job = sc.launch {
            _state.value = try {
                val target = repository.fetchNovelDetails(preview.id, SourceManager.constructNovelUrl(preview.id))
                    ?: throw UserFacingException("Couldn't load that book from $sourceName.")
                if (mergeMode) mergePreviewFor(target, sourceName) else previewFor(target, sourceName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MigrationState.Failed(failure(e))
            }
        }
    }

    /** Goes straight to the Preview for a target that is already loaded (no search). */
    private fun preview(target: Novel, sourceName: String) {
        _state.value = MigrationState.LoadingTarget
        job = sc.launch {
            _state.value = try {
                if (mergeMode) mergePreviewFor(target, sourceName) else previewFor(target, sourceName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MigrationState.Failed(failure(e))
            }
        }
    }

    private suspend fun mergePreviewFor(target: Novel, sourceName: String): MigrationState.MergePreview {
        val entry = repository.getChaptersOnce(novelId)
        val counts = mergePreviewCounts(entry, target)
        val member = repository.mergeMemberOf(target.id)
        val refusal = when {
            member != null -> "\"${target.title}\" is already part of ${repository.mergeEntryTitle(member.entryId)?.let { "\"$it\"" } ?: "another merged book"}."
            target.chapters.isEmpty() -> "That source lists no chapters for this book."
            !MergeBuilder.isAlignable(target.chapters.map { MergeChapter(it.id, it.chapterNumber, it.title) }) ->
                "This source's chapters can't be lined up with yours by number, so they can't be merged."
            else -> null
        }
        return MigrationState.MergePreview(
            target = target,
            sourceName = sourceName,
            entryChapters = entry.size,
            targetChapters = target.chapters.size,
            sharedChapters = counts.shared,
            addedChapters = counts.added,
            unnumbered = counts.unnumbered,
            totalAfter = counts.total,
            inLibrary = repository.isInLibrary(target.id),
            refusal = refusal
        )
    }

    /**
     * Merges [target] into the book. A library book whose downloads would be discarded asks first
     * ([MigrationState.ConfirmDiscard]); pass [confirmDiscard] = true after the user agrees.
     */
    fun merge(target: Novel, sourceName: String, confirmDiscard: Boolean = false) {
        _state.value = MigrationState.Migrating
        sc.launch {
            _state.value = try {
                val outcome = repository.mergeRepository.mergeInto(novelId, target, confirmDiscard)
                if (outcome.applied) MigrationState.Merged(outcome, sourceName)
                else MigrationState.ConfirmDiscard(target, sourceName, outcome.downloadsDiscarded)
            } catch (e: CancellationException) {
                throw e
            } catch (e: MergeRefusedException) {
                MigrationState.Failed(e.message ?: "These books can't be merged.")
            } catch (e: Exception) {
                Logger.e("Merge failed", e)
                MigrationState.Failed(failure(e))
            }
        }
    }

    private suspend fun previewFor(target: Novel, sourceName: String): MigrationState.Preview {
        val old = repository.getChaptersOnce(novelId)
        val newNumbers = target.chapters.map { it.number }.toSet()
        val progress = repository.getReadingProgress(novelId)
        return MigrationState.Preview(
            target = target,
            sourceName = sourceName,
            oldChapters = old.size,
            matchedChapters = old.count { it.number in newNumbers },
            progressFrom = progress?.currentChapterNumber,
            progressTo = progress?.let { p ->
                com.abhinavxt.novelforge.data.closestChapter(target.chapters, p.currentChapterNumber)?.number
            }
        )
    }

    fun migrate(target: Novel) {
        _state.value = MigrationState.Migrating
        sc.launch {
            _state.value = try {
                MigrationState.Done(repository.migrateNovel(novelId, target))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Migration failed", e)
                MigrationState.Failed(failure(e))
            }
        }
    }

    private fun failure(e: Exception) =
        (e as? UserFacingException)?.message ?: "Something went wrong. Your book was left as it was."

    class Factory(
        private val repository: NovelRepository,
        private val novelId: String,
        private val title: String,
        private val initialTarget: Novel? = null,
        private val initialSourceName: String = "",
        private val mergeMode: Boolean = false
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            MigrationViewModel(repository, novelId, title, initialTarget, initialSourceName, mergeMode) as T
    }
}
