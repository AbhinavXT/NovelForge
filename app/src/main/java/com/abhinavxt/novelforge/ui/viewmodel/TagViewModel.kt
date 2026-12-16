package com.abhinavxt.novelforge.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.HiddenLibrary
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.Tags
import com.abhinavxt.novelforge.data.filterHidden
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.discovery.SaveResult
import com.abhinavxt.novelforge.data.discovery.SavedSearchRepository
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.recs.RecPrefs
import com.abhinavxt.novelforge.data.recs.TagSearch
import com.abhinavxt.novelforge.data.recs.TagSearchResult
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.health.HealthStatus
import com.abhinavxt.novelforge.data.source.health.SourceHealthStore
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The source half of the Tag screen. Nothing is stored. */
sealed interface TagSourceState {
    data object Idle : TagSourceState
    data object Loading : TagSourceState
    data class Done(val items: List<NovelPreview>) : TagSourceState
    data class Failed(val message: String) : TagSourceState
}

/** Result of a [TagSearch] as screen state: every source failing is an error, none answering with books is empty. */
fun tagSourceState(r: TagSearchResult): TagSourceState = when {
    r.asked == 0 -> TagSourceState.Failed("No installed source of this type to search.")
    r.items.isEmpty() && r.failed == r.asked -> TagSourceState.Failed("No source answered. Check your connection and try again.")
    else -> TagSourceState.Done(r.items)
}

/** Books carrying the tag [key] of [contentType] (blank = any type). */
fun List<Novel>.libraryForTag(key: String, contentType: String): List<Novel> =
    filter { (contentType.isBlank() || it.contentType == contentType) && Tags.has(it.genres, key) }

class TagViewModel(
    repository: NovelRepository,
    val tag: String,
    private val contentType: String,
    private val search: suspend (tag: String, contentType: String) -> TagSearchResult,
    private val watches: SavedSearchRepository? = null,
    private val exclusions: suspend () -> SurpriseExclusions = { SurpriseExclusions() },
    revealed: StateFlow<Boolean> = HiddenLibrary.revealed
) : ViewModel() {
    private val key = Tags.key(tag)

    /** Library books carrying the tag, hidden-category books left out unless revealed. */
    val library: StateFlow<List<Novel>> = combine(repository.getLibraryNovels(), repository.hiddenNovelIds(), revealed) { all, hidden, rev ->
        filterHidden(all, { it.id }, hidden, rev).libraryForTag(key, contentType)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _sources = MutableStateFlow<TagSourceState>(TagSourceState.Idle)
    val sources: StateFlow<TagSourceState> = _sources.asStateFlow()

    private val _watched = MutableStateFlow(false)
    val watched: StateFlow<Boolean> = _watched.asStateFlow()

    init {
        viewModelScope.launch { _watched.value = watches?.isTagWatched(tag, watchType()) == true }
    }

    private fun watchType() = contentType.ifBlank { ContentType.NOVEL }

    /** Starts watching the tag (a daily check that notifies about new books); a second tap does nothing. */
    fun watchTag() {
        val repo = watches ?: return
        viewModelScope.launch { if (repo.saveTag(tag, watchType()) != SaveResult.LIMIT) _watched.value = true else _watchMessage.value = "You can save up to ${SavedSearchRepository.MAX_WATCHES} searches." }
    }

    private val _watchMessage = MutableStateFlow<String?>(null)
    val watchMessage: StateFlow<String?> = _watchMessage.asStateFlow()
    fun watchMessageShown() { _watchMessage.value = null }

    private val _surprise = MutableStateFlow<SurpriseOutcome?>(null)
    val surprise: StateFlow<SurpriseOutcome?> = _surprise.asStateFlow()
    fun surpriseHandled() { _surprise.value = null }

    /** A random book from this tag's results in the sources (searched first when not yet), minus owned and Not interested ones. */
    private var surprising = false
    fun surpriseMe() {
        if (surprising) return
        surprising = true
        viewModelScope.launch {
          try {
            val done = (_sources.value as? TagSourceState.Done) ?: run {
                searchSources()
                _sources.first { it !is TagSourceState.Loading && it !is TagSourceState.Idle } as? TagSourceState.Done
            }
            val pick = done?.let { pickSurprise(it.items, { _ -> contentType.ifBlank { ContentType.NOVEL } }, exclusions()) }
            _surprise.value = pick?.let { SurpriseOutcome.Pick(it) } ?: SurpriseOutcome.Nothing
          } finally {
            surprising = false
          }
        }
    }

    fun searchSources() {
        if (_sources.value == TagSourceState.Loading) return
        _sources.value = TagSourceState.Loading
        viewModelScope.launch {
            _sources.value = try {
                tagSourceState(search(tag, contentType))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TagSourceState.Failed("Search failed. Try again.")
            }
        }
    }

    companion object {
        fun provideFactory(repository: NovelRepository, context: Context, tag: String, contentType: String): ViewModelProvider.Factory {
            val app = context.applicationContext
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = TagViewModel(repository, tag, contentType, { t, type ->
                    withContext(Dispatchers.IO) {
                        val adult = RecPrefs(app).adultSources
                        SourceHealthStore.load(app)
                        val nsfw = PluginManager.installed.value.filter { it.nsfw }.map { it.sourceId }.toSet()
                        TagSearch(
                            sources = SourceManager.getAllSources(),
                            usable = { s ->
                                SourceHealthStore.get(s.id).status.let { it != HealthStatus.DOWN && it != HealthStatus.CLOUDFLARE } &&
                                    (adult || s.id !in nsfw)
                            }
                        ).search(t, type)
                    }
                }, SavedSearchRepository.get(app), {
                    withContext(Dispatchers.IO) {
                        loadSurpriseExclusions(com.abhinavxt.novelforge.data.database.AppDatabase.getDatabase(app), RecPrefs(app).adultSources)
                    }
                }) as T
            }
        }
    }
}
