package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.plugin.JsPluginSource
import com.abhinavxt.novelforge.data.source.plugin.PluginPreference
import com.abhinavxt.novelforge.data.source.plugin.PluginPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the settings screen needs from a source; lets the ViewModel be tested without a JS runtime. */
interface SourceSettingsTarget {
    val name: String

    /** The declared settings, or null when the source has no store or its script fails to load. */
    fun preferences(): PluginPreferences?
    fun reload()
}

class JsSourceSettingsTarget(private val source: JsPluginSource) : SourceSettingsTarget {
    override val name: String get() = source.name
    override fun preferences(): PluginPreferences? = source.preferences()
    override fun reload() = source.reload()
}

/** One row: the declaration plus its current value (String for text/select, Boolean for switch). */
data class SourceSettingItem(
    val pref: PluginPreference,
    val value: Any,
    val customised: Boolean,
)

sealed interface SourceSettingsState {
    data object Loading : SourceSettingsState
    data class Error(val message: String) : SourceSettingsState
    data class Ready(val sourceName: String, val items: List<SourceSettingItem>) : SourceSettingsState
}

class SourceSettingsViewModel(
    private val sourceId: String,
    private val lookup: (String) -> SourceSettingsTarget? = { id ->
        (SourceManager.getSource(id) as? JsPluginSource)?.let(::JsSourceSettingsTarget)
    },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    scope: CoroutineScope? = null,
) : ViewModel() {

    private val scope: CoroutineScope = scope ?: viewModelScope

    private val _state = MutableStateFlow<SourceSettingsState>(SourceSettingsState.Loading)
    val state: StateFlow<SourceSettingsState> = _state.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)

    /** Message for a snackbar (e.g. a rejected value); call [messageShown] after showing it. */
    val message: StateFlow<String?> = _message.asStateFlow()

    private var target: SourceSettingsTarget? = null
    private var prefs: PluginPreferences? = null

    init {
        this.scope.launch { load() }
    }

    private suspend fun load() {
        _state.value = withContext(io) {
            try {
                val t = lookup(sourceId)
                    ?: return@withContext SourceSettingsState.Error("This source is not installed.")
                val p = t.preferences()
                    ?: return@withContext SourceSettingsState.Error(
                        "The plugin could not be loaded, so its settings are unavailable."
                    )
                target = t
                prefs = p
                snapshot(t, p)
            } catch (e: Exception) {
                SourceSettingsState.Error(e.message ?: "The plugin failed to load.")
            }
        }
    }

    private fun snapshot(t: SourceSettingsTarget, p: PluginPreferences) = SourceSettingsState.Ready(
        sourceName = t.name,
        items = p.declared.map { SourceSettingItem(it, p.get(it.key) ?: it.default, p.isCustomised(it.key)) },
    )

    /** Stores [value] for [key] and reloads the plugin so the change takes effect. */
    fun setValue(key: String, value: Any) {
        scope.launch {
            val result = withContext(io) {
                val t = target ?: return@withContext null
                val p = prefs ?: return@withContext null
                if (!p.set(key, value)) return@withContext null
                reloaded(t, p)
            }
            if (result == null) _message.value = "That value is not allowed for this setting."
            else _state.value = result
        }
    }

    /** Clears every stored value (back to the declared defaults) and reloads the plugin. */
    fun resetToDefaults() {
        scope.launch {
            val result = withContext(io) {
                val t = target ?: return@withContext null
                val p = prefs ?: return@withContext null
                p.resetAll()
                reloaded(t, p)
            }
            if (result != null) _state.value = result
        }
    }

    private fun reloaded(t: SourceSettingsTarget, p: PluginPreferences): SourceSettingsState = try {
        t.reload()
        snapshot(t, p)
    } catch (e: Exception) {
        SourceSettingsState.Error(e.message ?: "The plugin failed to reload.")
    }

    fun messageShown() {
        _message.value = null
    }

    class Factory(private val sourceId: String) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            SourceSettingsViewModel(sourceId) as T
    }
}
