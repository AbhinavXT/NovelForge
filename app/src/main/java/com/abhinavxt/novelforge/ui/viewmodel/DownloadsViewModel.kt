package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.DownloadManager
import com.abhinavxt.novelforge.data.HiddenLibrary
import com.abhinavxt.novelforge.data.filterHidden
import com.abhinavxt.novelforge.data.DownloadSummary
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.DownloadQueueEntity
import com.abhinavxt.novelforge.ui.screens.NovelDownloadInfo
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class DownloadsViewModel(
    private val repository: NovelRepository,
    private val downloadManager: DownloadManager
) : ViewModel() {

    private val _downloadedNovels = MutableStateFlow<List<NovelDownloadInfo>>(emptyList())
    val downloadedNovels: StateFlow<List<NovelDownloadInfo>> = _downloadedNovels.asStateFlow()

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    // The background queue; lives in the manager, this only exposes it to the screen
    private val hiddenIds: StateFlow<Set<String>> = repository.hiddenNovelIds()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val queueItems: StateFlow<List<DownloadQueueEntity>> = combine(
        downloadManager.queueItems, hiddenIds, HiddenLibrary.revealed
    ) { items, hidden, shown -> filterHidden(items, { it.novelId }, hidden, shown) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    /** Rows held on a browser check, with the novel whose source serves each (the merge origin for a merged row). */
    val heldRows: StateFlow<List<com.abhinavxt.novelforge.data.database.HeldRow>> = combine(
        downloadManager.heldRows, hiddenIds, HiddenLibrary.revealed
    ) { rows, hidden, shown -> filterHeldRows(rows, hidden, shown) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val queueSummary: StateFlow<DownloadSummary> = downloadManager.summary
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadSummary(0, 0, 0, false))

    fun pauseQueue() = downloadManager.pause()
    fun resumeQueue() = downloadManager.resume()
    fun cancelQueue() = downloadManager.cancelAll()
    fun removeFromQueue(chapterId: String) = downloadManager.remove(chapterId)
    fun retryFailed() = downloadManager.retryFailed()
    fun retryOne(chapterId: String) = downloadManager.retryOne(chapterId)
    /** Re-queues the held chapters of the source serving [novelId], which must be a source novel id (a held row's `sourceNovelId`). */
    fun retryBrowserCheck(novelId: String) = downloadManager.retryBrowserCheck(com.abhinavxt.novelforge.data.sourceKey(novelId))

    /** Turns "Load through browser" on for [novelId]'s source (a plugin that has it off), then re-queues. */
    fun loadThroughBrowserAndRetry(novelId: String) {
        browserFetchOffer(com.abhinavxt.novelforge.data.source.SourceManager.getSourceFromNovelId(novelId))?.enableBrowserFetch()
        retryBrowserCheck(novelId)
    }
    fun moveToTop(novelId: String) = downloadManager.moveToTop(novelId)
    fun cancelSeries(novelId: String) = downloadManager.cancelNovel(novelId)

    val sourcesAtOnce: StateFlow<Int> = downloadManager.sourcesAtOnce
    fun setSourcesAtOnce(count: Int) = downloadManager.setSourcesAtOnce(count)

    val pagesPerSite: StateFlow<Int> = downloadManager.pagesPerSite
    fun setPagesPerSite(count: Int) = downloadManager.setPagesPerSite(count)

    // Storage manager: sort, selection and the temporary reader cache
    private val _sortBySize = MutableStateFlow(true)
    val sortBySize: StateFlow<Boolean> = _sortBySize.asStateFlow()
    fun setSortBySize(bySize: Boolean) { _sortBySize.value = bySize }

    val sortedNovels: StateFlow<List<NovelDownloadInfo>> =
        combine(_downloadedNovels, _sortBySize, hiddenIds, HiddenLibrary.revealed) { all, bySize, hidden, shown ->
            val novels = filterHidden(all, { it.novelId }, hidden, shown)
            if (bySize) novels.sortedByDescending { it.sizeBytes }
            else novels.sortedBy { it.novelTitle.lowercase() }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Storage of the titles on show; hidden ones do not count until revealed. */
    val totalStorageUsed: StateFlow<Long> = sortedNovels
        .map { list -> list.sumOf { it.sizeBytes } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()
    fun toggleSelected(novelId: String) {
        _selected.value = if (novelId in _selected.value) _selected.value - novelId else _selected.value + novelId
    }
    fun clearSelection() { _selected.value = emptySet() }

    fun deleteSelected() {
        val ids = _selected.value
        _selected.value = emptySet()
        viewModelScope.launch {
            ids.forEach { downloadManager.deleteAllDownloads(it) }
            loadDownloadedNovels()
        }
    }

    private val _tempCacheChapters = MutableStateFlow(0)
    val tempCacheChapters: StateFlow<Int> = _tempCacheChapters.asStateFlow()

    private fun loadTempCache() {
        viewModelScope.launch {
            _tempCacheChapters.value = try { downloadManager.tempCacheChapterCount() } catch (e: Exception) { 0 }
        }
    }

    fun clearTempCache() {
        viewModelScope.launch {
            try { downloadManager.clearTempCache() } catch (e: Exception) { Logger.e("Error", e) }
            loadTempCache()
            loadDownloadedNovels()
        }
    }

    init {
        loadDownloadedNovels()
        loadTempCache()
        // Chapters finishing in the background change the sizes and counts shown below.
        viewModelScope.launch {
            downloadManager.queueItems
                .map { it.size }
                .distinctUntilChanged()
                .drop(1)
                .collect { loadDownloadedNovels() }
        }
    }

    private fun loadDownloadedNovels() {
        viewModelScope.launch {
            _isLoading.value = true

            try {
                val novels = repository.getNovelsWithDownloads()
                _downloadedNovels.value = novels

            } catch (e: Exception) {
                Logger.e("Error", e)
            }

            _isLoading.value = false
        }
    }

    fun deleteDownloadsForNovel(novelId: String) {
        viewModelScope.launch {
            downloadManager.deleteAllDownloads(novelId)
            loadDownloadedNovels() // Refresh the list
        }
    }

    fun refresh() {
        loadDownloadedNovels()
    }

    companion object {
        fun provideFactory(
            repository: NovelRepository,
            downloadManager: DownloadManager
        ): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return DownloadsViewModel(repository, downloadManager) as T
                }
            }
        }
    }
}
/** Held rows minus those of hidden-category novels (judged by the row's own novel, as the queue is). */
internal fun filterHeldRows(
    rows: List<com.abhinavxt.novelforge.data.database.HeldRow>,
    hidden: Set<String>,
    revealed: Boolean
) = filterHidden(rows, { it.novelId }, hidden, revealed)
