package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.catalog.CatalogBusy
import com.abhinavxt.novelforge.data.catalog.CatalogDisabled
import com.abhinavxt.novelforge.data.catalog.CatalogEntry
import com.abhinavxt.novelforge.data.catalog.CatalogProvider
import com.abhinavxt.novelforge.data.catalog.Catalogs
import com.abhinavxt.novelforge.data.catalog.ChartKind
import com.abhinavxt.novelforge.data.catalog.ChartType
import com.abhinavxt.novelforge.data.catalog.kinds
import com.abhinavxt.novelforge.data.source.SearchTypeFilter
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChartsUiState(
    val enabled: Boolean = false,
    val provider: CatalogProvider = CatalogProvider.ANILIST,
    val type: ChartType = ChartType.MANGA,
    val kind: ChartKind = ChartKind.TRENDING,
    val loading: Boolean = false,
    val entries: List<CatalogEntry> = emptyList(),
    val stale: Boolean = false,
    val error: String? = null,
)

class ChartsViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(ChartsUiState(enabled = Catalogs.prefs(app).enabled))
    val state: StateFlow<ChartsUiState> = _state.asStateFlow()
    private var job: Job? = null

    init { if (_state.value.enabled) load() }

    fun setEnabled(on: Boolean) {
        Catalogs.setEnabled(getApplication(), on)
        job?.cancel()
        _state.update { it.copy(enabled = on, entries = emptyList(), error = null, stale = false, loading = false) }
        if (on) load()
    }

    /** Picks up a change made in Settings while this screen was in the back stack. */
    fun refreshEnabled() {
        val on = Catalogs.prefs(getApplication()).enabled
        if (on != _state.value.enabled) {
            job?.cancel()
            _state.update { it.copy(enabled = on, entries = emptyList(), error = null, stale = false, loading = false) }
            if (on) load()
        }
    }

    fun selectProvider(p: CatalogProvider) {
        _state.update { it.copy(provider = p, kind = if (it.kind in p.kinds) it.kind else p.kinds.first()) }
        load()
    }

    fun selectType(t: ChartType) { _state.update { it.copy(type = t) }; load() }
    fun selectKind(k: ChartKind) { _state.update { it.copy(kind = k) }; load() }
    fun reload() = load(refresh = true)

    private fun load(refresh: Boolean = false) {
        val s = _state.value
        if (!s.enabled) return
        job?.cancel()
        _state.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            try {
                val r = Catalogs.charts(getApplication()).chart(s.provider, s.type, s.kind, refresh)
                _state.update { it.copy(loading = false, entries = r.entries, stale = r.stale) }
            } catch (e: CatalogDisabled) {
                _state.update { it.copy(loading = false, enabled = false, entries = emptyList()) }
            } catch (e: CatalogBusy) {
                _state.update { it.copy(loading = false, entries = emptyList(), error = "The catalog is busy. Try again in ${e.retryAfterSeconds ?: 60} seconds.") }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, entries = emptyList(), error = "Could not load this chart. Check your connection and try again.") }
            }
        }
    }

    /** Hands the entry's own titles to Search all sources; the caller then leaves this screen for Search. */
    fun findOnMySources(entry: CatalogEntry, type: ChartType) {
        SearchRequests.pending.value = SearchRequest(
            query = entry.title,
            altTitles = entry.altTitles.take(3),
            type = if (type.comic) SearchTypeFilter.COMICS else SearchTypeFilter.NOVELS,
        )
    }
}
