package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.NovelRepository.ReadFromOption
import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.database.MergeMemberEntity
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A source removal waiting for the user to agree to delete the downloads it serves. */
data class PendingRemove(val memberId: String, val label: String, val downloaded: Int)

/** The "Read from..." choice for one chapter; [confirmDelete] is set while a pick would delete a downloaded copy. */
data class ReadFromState(val chapterId: String, val options: List<ReadFromOption>, val confirmDelete: ReadFromOption? = null)

/**
 * Actions of a merged entry's "Sources" sheet and the chapter "Read from..." choice. A thin layer over
 * [com.abhinavxt.novelforge.data.merge.MergeRepository]: it only decides what to ask the user first and words the result.
 */
class MergeSourcesViewModel(
    private val repository: NovelRepository,
    private val entryId: String,
    /** Loads one source's details for a refresh; null uses the repository default. */
    private val fetch: (suspend (memberId: String) -> Novel?)? = null,
    scope: CoroutineScope? = null,
) : ViewModel() {

    private val sc: CoroutineScope = scope ?: viewModelScope
    private val merge get() = repository.mergeRepository

    /** Sources in priority order; the first is the main one (details and cover come from it). */
    val members: StateFlow<List<MergeMemberEntity>> = repository.observeMergeMembers(entryId)
        .stateIn(sc, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Chapter id to source name, for chapters a non-main source serves. */
    val chapterSources: StateFlow<Map<String, String>> = repository.observeChapterSources(entryId)
        .stateIn(sc, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _pendingRemove = MutableStateFlow<PendingRemove?>(null)
    val pendingRemove: StateFlow<PendingRemove?> = _pendingRemove.asStateFlow()

    private val _readFrom = MutableStateFlow<ReadFromState?>(null)
    val readFrom: StateFlow<ReadFromState?> = _readFrom.asStateFlow()

    fun consumeMessage() { _message.value = null }

    /** The original book's own source; it cannot be split off or removed, whatever its place in the order. */
    fun isPrimary(m: MergeMemberEntity): Boolean = m.memberId == entryId

    /** Split off and Remove are offered for every source except the primary. */
    fun canSplitOrRemove(m: MergeMemberEntity): Boolean = !isPrimary(m)

    fun label(m: MergeMemberEntity): String = repository.mergeMemberLabel(m.memberId, m.title)

    private fun launchOp(block: suspend () -> Unit): Job = sc.launch {
        _busy.value = true
        _message.value = null
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: UserFacingException) {
            _message.value = e.message
        } catch (e: Exception) {
            Logger.e("Merged sources action failed", e)
            _message.value = "Something went wrong. Your book was left as it was."
        } finally {
            _busy.value = false
        }
    }

    // ── Sources sheet ───────────────────────────────────────

    /** Refreshes every source and rebuilds the list; reports the sources that couldn't be reached. */
    fun refresh(): Job = launchOp {
        val names = merge.members(entryId).associate { it.memberId to label(it) }
        val f = fetch
        val out = if (f != null) repository.refreshMergedEntry(entryId, f) else repository.refreshMergedEntry(entryId)
        _message.value = when {
            !out.merged -> "This book has only one source."
            out.allFailed -> "Couldn't reach any source. Your chapters were left as they were."
            out.failedMembers.isNotEmpty() ->
                "Refreshed. Couldn't reach ${out.failedMembers.keys.joinToString { names[it] ?: it }}; its stored list was kept."
            out.newSlots > 0 -> "Sources refreshed. ${out.newSlots} new chapter${if (out.newSlots == 1) "" else "s"}."
            else -> "Sources refreshed. No new chapters."
        }
    }

    /**
     * Moves [memberId] one place up (-1) or down (+1) in priority. With [applyToExisting], chapters that are not
     * downloaded and not pinned follow the new order; otherwise only chapters listed from now on do.
     */
    fun move(memberId: String, delta: Int, applyToExisting: Boolean): Job = launchOp {
        val order = merge.members(entryId).map { it.memberId }.toMutableList()
        val from = order.indexOf(memberId)
        val to = from + delta
        if (from < 0 || to !in order.indices) return@launchOp
        order.add(to, order.removeAt(from))
        merge.setPriority(entryId, order, applyToExisting)
    }

    /** Turns the source back into a book of its own in the library. */
    fun splitOff(memberId: String): Job = launchOp {
        val name = merge.members(entryId).firstOrNull { it.memberId == memberId }?.let { label(it) } ?: "The source"
        val out = merge.splitOff(entryId, memberId)
        _message.value = "$name is a separate book again (${out.movedChapters} chapter${if (out.movedChapters == 1) "" else "s"} moved with it)."
    }

    /** Removes the source; if it serves downloaded chapters, asks first ([pendingRemove]). */
    fun removeMember(memberId: String): Job = launchOp {
        val m = merge.members(entryId).firstOrNull { it.memberId == memberId } ?: return@launchOp
        val downloaded = merge.downloadedServedBy(entryId, memberId)
        if (downloaded > 0) {
            _pendingRemove.value = PendingRemove(memberId, label(m), downloaded)
        } else {
            merge.removeMember(entryId, memberId)
            _message.value = "${label(m)} was removed from this book."
        }
    }

    fun confirmRemove(): Job {
        val p = _pendingRemove.value ?: return sc.launch { }
        _pendingRemove.value = null
        return launchOp {
            merge.removeMember(entryId, p.memberId, confirmDeleteDownloads = true)
            _message.value = "${p.label} was removed and its ${p.downloaded} downloaded chapter${if (p.downloaded == 1) "" else "s"} deleted."
        }
    }

    fun cancelRemove() { _pendingRemove.value = null }

    // ── Read from... ────────────────────────────────────────

    /** Loads the sources that list [chapterId]; the sheet opens only when two or more do. */
    fun openReadFrom(chapterId: String): Job = launchOp {
        val options = repository.readFromOptions(entryId, chapterId)
        if (options.size >= 2) _readFrom.value = ReadFromState(chapterId, options)
        else _message.value = "Only one source has this chapter."
    }

    /** Picks a source for the chapter; choosing the one in use clears a pin; deleting a downloaded copy asks first. */
    fun chooseReadFrom(option: ReadFromOption): Job {
        val state = _readFrom.value ?: return sc.launch { }
        if (!option.serving && option.servingDownloaded) {
            _readFrom.value = state.copy(confirmDelete = option)
            return sc.launch { }
        }
        _readFrom.value = null
        return launchOp {
            if (option.serving) {
                if (option.pinned) merge.unpin(entryId, option.memberId, option.chapterId)
            } else {
                merge.pin(entryId, option.memberId, option.chapterId)
                _message.value = "This chapter now reads from ${option.label}."
            }
        }
    }

    fun confirmReadFromDelete(): Job {
        val option = _readFrom.value?.confirmDelete ?: return sc.launch { }
        _readFrom.value = null
        return launchOp {
            merge.pin(entryId, option.memberId, option.chapterId, deleteDownload = true)
            _message.value = "This chapter now reads from ${option.label}. The other download was deleted."
        }
    }

    fun dismissReadFrom() { _readFrom.value = null }

    class Factory(
        private val repository: NovelRepository,
        private val entryId: String,
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MergeSourcesViewModel(repository, entryId) as T
    }
}
