package com.abhinavxt.novelforge.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.HiddenLibrary
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ReadingList
import com.abhinavxt.novelforge.data.ReadingListItem
import com.abhinavxt.novelforge.data.ReadingLists
import com.abhinavxt.novelforge.data.ResolutionPlan
import com.abhinavxt.novelforge.data.database.CategoryEntity
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.NovelUrlResolver
import com.abhinavxt.novelforge.data.source.SearchTypeFilter
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.SourcePrefs
import com.abhinavxt.novelforge.data.source.filterSourcesByType
import com.abhinavxt.novelforge.data.source.plugin.JsPluginSource
import com.abhinavxt.novelforge.data.source.sourceIsComic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.abhinavxt.novelforge.data.normalizeTitle

/** Where one imported item stands. */
sealed interface ImportStatus {
    object Pending : ImportStatus
    /** [fetchedTitle] is set when the source's own title differs from the list's, so the user sees what will be added. */
    data class Found(val preview: NovelPreview, val sourceName: String, val fetchedTitle: String? = null) : ImportStatus
    object InLibrary : ImportStatus
    object NotFound : ImportStatus
}

data class ImportRow(val item: ReadingListItem, val status: ImportStatus = ImportStatus.Pending, val checked: Boolean = false)

enum class ImportPhase { PICK, RESOLVING, PREVIEW, ADDING, DONE }

data class ReadingListImportState(
    val phase: ImportPhase = ImportPhase.PICK,
    val name: String = "",
    val rows: List<ImportRow> = emptyList(),
    val progress: Int = 0,
    val categories: List<CategoryEntity> = emptyList(),
    val targetCategoryId: Long? = null,
    val added: Int = 0,
    val failed: Int = 0,
    val error: String? = null,
) {
    val selectedCount: Int get() = rows.count { it.checked && it.status is ImportStatus.Found }
}

/** Reads a list file, resolves each item against installed sources, previews it; adds only on confirm. */
class ReadingListImportViewModel(
    appContext: Context,
    private val repository: NovelRepository,
) : ViewModel() {

    private val app = appContext.applicationContext
    private val sourcePrefs = SourcePrefs(app)
    private val searcher = GlobalSearcher(maxConcurrent = 4, timeoutMs = 10_000L, search = { s, q -> s.search(q) })

    private val _state = MutableStateFlow(ReadingListImportState())
    val state: StateFlow<ReadingListImportState> = _state.asStateFlow()
    private var job: Job? = null

    init {
        viewModelScope.launch {
            repository.getCategories().collect { all ->
                val shown = all.filter { !it.hidden || HiddenLibrary.revealed.value }
                _state.value = _state.value.copy(categories = shown)
            }
        }
    }

    fun load(uri: Uri) {
        job?.cancel()
        job = viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        // At most ~1 MB: a reading list is small, anything bigger is the wrong file.
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > ReadingLists.MAX_TEXT_CHARS) return@use null
                            out.write(buf, 0, n)
                        }
                        String(out.toByteArray(), Charsets.UTF_8)
                    }
                }.getOrNull()
            }
            val list = text?.let { withContext(Dispatchers.Default) { ReadingLists.parse(it) } }
            if (list == null) {
                _state.value = _state.value.copy(error = "That file is not a NovelForge reading list.")
                return@launch
            }
            resolveAll(list)
        }
    }

    private suspend fun resolveAll(list: ReadingList) {
        _state.value = _state.value.copy(
            phase = ImportPhase.RESOLVING, name = list.name, error = null, progress = 0,
            rows = list.items.map { ImportRow(it) },
        )
        val library = repository.getLibraryNovels().first()
        val libraryIds = library.map { it.id }.toSet()
        list.items.forEachIndexed { index, item ->
            val inLibrary = library.any { ReadingLists.inLibrary(item, it.title, it.author, it.contentType) }
            val status = if (inLibrary) ImportStatus.InLibrary else resolve(item, libraryIds)
            val rows = _state.value.rows.toMutableList()
            rows[index] = ImportRow(item, status, checked = status is ImportStatus.Found)
            _state.value = _state.value.copy(rows = rows, progress = index + 1)
        }
        _state.value = _state.value.copy(phase = ImportPhase.PREVIEW)
    }

    private suspend fun resolve(item: ReadingListItem, libraryIds: Set<String>): ImportStatus {
        val plan = ReadingLists.planFor(item) { SourceManager.getSource(it)?.baseUrl }
        if (plan is ResolutionPlan.ByUrl) {
            val source = SourceManager.getSource(plan.sourceId)
            val id = when (source) {
                is JsPluginSource -> source.novelIdFromUrl(plan.url)
                else -> NovelUrlResolver.resolve(plan.url)?.takeIf { it.sourceId == plan.sourceId }?.novelId
            }
            if (id != null && source != null) {
                if (id in libraryIds) return ImportStatus.InLibrary
                val fetched = try {
                    withTimeoutOrNull(10_000L) { repository.fetchNovelDetails(id, plan.url) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (fetched != null) {
                    val differs = normalizeTitle(fetched.title) != normalizeTitle(item.title)
                    val preview = NovelPreview(id, fetched.title, fetched.author, fetched.coverUrl, "", source.name)
                    return ImportStatus.Found(preview, source.name, if (differs) fetched.title else null)
                }
            }
        }
        return searchByTitle(item, libraryIds)
    }

    private suspend fun searchByTitle(item: ReadingListItem, libraryIds: Set<String>): ImportStatus = try {
        val filter = if (item.type == "MANGA") SearchTypeFilter.COMICS else SearchTypeFilter.NOVELS
        val excluded = sourcePrefs.excludedIds()
        val sources = filterSourcesByType(SourceManager.getAllSources().filter { it.id !in excluded }, filter, ::sourceIsComic)
        var match: NovelPreview? = null
        val hit = searcher.search(sources, item.title).firstOrNull { r ->
            val found = (r.status as? SourceSearchStatus.Found)?.novels.orEmpty()
            ReadingLists.pickMatch(item, found).also { match = it } != null
        }
        match?.let {
            if (it.id in libraryIds) ImportStatus.InLibrary else ImportStatus.Found(it, hit?.sourceName ?: it.source)
        } ?: ImportStatus.NotFound
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ImportStatus.NotFound
    }

    fun toggle(index: Int) {
        val rows = _state.value.rows.toMutableList()
        val row = rows.getOrNull(index) ?: return
        if (row.status !is ImportStatus.Found) return
        rows[index] = row.copy(checked = !row.checked)
        _state.value = _state.value.copy(rows = rows)
    }

    fun setCategory(id: Long?) { _state.value = _state.value.copy(targetCategoryId = id) }

    /** Adds the checked rows, one at a time; nothing is written before this is called. */
    fun confirmAdd() {
        if (_state.value.phase != ImportPhase.PREVIEW) return
        val todo = _state.value.rows.filter { it.checked && it.status is ImportStatus.Found }
        _state.value = _state.value.copy(phase = ImportPhase.ADDING, progress = 0, added = 0, failed = 0)
        job = viewModelScope.launch {
            var added = 0
            var failed = 0
            val category = _state.value.targetCategoryId
            todo.forEachIndexed { i, row ->
                val preview = (row.status as ImportStatus.Found).preview
                try {
                    val novel = repository.fetchNovelDetails(preview.id, SourceManager.constructNovelUrl(preview.id))
                    if (novel != null && repository.addToLibrary(novel)) {
                        if (category != null) repository.addNovelsToCategories(listOf(novel.id), setOf(category))
                        added++
                    } else failed++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                }
                _state.value = _state.value.copy(progress = i + 1, added = added, failed = failed)
            }
            _state.value = _state.value.copy(phase = ImportPhase.DONE)
        }
    }

    fun reset() {
        job?.cancel()
        _state.value = ReadingListImportState(categories = _state.value.categories)
    }

    companion object {
        fun provideFactory(appContext: Context, repository: NovelRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    ReadingListImportViewModel(appContext, repository) as T
            }
    }
}
