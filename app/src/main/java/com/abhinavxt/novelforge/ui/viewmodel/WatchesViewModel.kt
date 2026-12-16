package com.abhinavxt.novelforge.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.SavedSearchDao
import com.abhinavxt.novelforge.data.database.SavedSearchEntity
import com.abhinavxt.novelforge.data.database.SavedSearchSeenEntity
import com.abhinavxt.novelforge.data.discovery.WatchPrefs
import com.abhinavxt.novelforge.data.discovery.WatchScheduler
import com.abhinavxt.novelforge.data.discovery.WatchSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** [noSource]: no pinned, recent or first source of the watch's type, so the daily run skips it. */
data class WatchRow(val search: SavedSearchEntity, val newCount: Int, val noSource: Boolean = false)

@OptIn(ExperimentalCoroutinesApi::class)
class WatchesViewModel(
    private val dao: SavedSearchDao,
    private val prefs: WatchPrefs,
    private val appContext: Context
) : ViewModel() {
    val rows: StateFlow<List<WatchRow>> = combine(dao.observeAll(), dao.observeNewCounts()) { all, counts ->
        val by = counts.associate { it.searchId to it.n }
        val candidates = WatchSources.candidates(appContext)
        all.map { WatchRow(it, by[it.id] ?: 0, WatchSources.pick(it, candidates).isEmpty()) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val running: StateFlow<Boolean> = WatchScheduler.isRunning(appContext)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _wifiOnly = MutableStateFlow(prefs.wifiOnly)
    val wifiOnly: StateFlow<Boolean> = _wifiOnly

    private val _selected = MutableStateFlow<Long?>(null)
    val selected: StateFlow<Long?> = _selected

    /** Matches of the open watch, new ones first (the dao orders by firstSeenAt). */
    val matches: StateFlow<List<SavedSearchSeenEntity>> = _selected
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else dao.observeMatches(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** What counted as new when the watch was opened; the badge clears at once but the list still marks them. */
    private val _newSince = MutableStateFlow(0L)
    val newSince: StateFlow<Long> = _newSince

    fun open(row: WatchRow) {
        _newSince.value = row.search.lastViewedAt ?: 0L
        _selected.value = row.search.id
        viewModelScope.launch { dao.setLastViewed(row.search.id, System.currentTimeMillis()) }
    }

    fun close() { _selected.value = null }

    fun setNotify(id: Long, on: Boolean) = viewModelScope.launch {
        dao.setNotify(id, on)
        WatchScheduler.applySettings(appContext)
    }

    fun delete(id: Long) = viewModelScope.launch {
        if (_selected.value == id) _selected.value = null
        dao.delete(id)
        WatchScheduler.applySettings(appContext)
    }

    fun setWifiOnly(on: Boolean) {
        prefs.wifiOnly = on
        _wifiOnly.value = on
        viewModelScope.launch { WatchScheduler.applySettings(appContext) }
    }

    fun runNow() = WatchScheduler.runNow(appContext)

    companion object {
        fun provideFactory(context: Context): ViewModelProvider.Factory {
            val app = context.applicationContext
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    WatchesViewModel(AppDatabase.getDatabase(app).savedSearchDao(), WatchPrefs(app), app) as T
            }
        }
    }
}
