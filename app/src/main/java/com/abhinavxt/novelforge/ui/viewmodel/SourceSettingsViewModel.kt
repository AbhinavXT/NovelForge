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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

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

    /** Serialises writes so snapshots are published in the order the edits were made. */
    private val writeLock = Mutex()
    private val pending = AtomicInteger(0)
    private val dirty = java.util.concurrent.atomic.AtomicBoolean(false)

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

    /** Shows [value] straight away so a second tap before the write finishes sees the new value. */
    private fun showOptimistically(key: String, value: Any) {
        _state.update { s ->
            if (s is SourceSettingsState.Ready) {
                s.copy(items = s.items.map { if (it.pref.key == key) it.copy(value = value) else it })
            } else s
        }
    }

    /** Stores [value] for [key] and reloads the plugin so the change takes effect. */
    fun setValue(key: String, value: Any) {
        showOptimistically(key, value)
        write(unchanged = { p -> p.get(key) == value }) { p -> p.set(key, value) }
    }

    /** Clears every stored value (back to the declared defaults) and reloads the plugin. */
    fun resetToDefaults() {
        write(unchanged = { p -> p.declared.none { p.isCustomised(it.key) } }) { p ->
            p.resetAll()
            true
        }
    }

    /**
     * Looks the source up afresh (it may have been uninstalled or untrusted meanwhile), applies
     * [edit], reloads and publishes a snapshot. Only the last of several queued edits publishes,
     * so an older snapshot never overwrites a newer optimistic value.
     */
    private fun write(
        unchanged: (PluginPreferences) -> Boolean = { false },
        edit: (PluginPreferences) -> Boolean,
    ) {
        pending.incrementAndGet()
        // UNDISPATCHED: each edit queues on the (FIFO) write lock in the order it was made.
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            // Leaving the screen cancels the scope; an edit already started still finishes and
            // announces itself, or Browse/Search would keep showing the old list.
            withContext(kotlinx.coroutines.NonCancellable) { try {
                val outcome = writeLock.withLock { withContext(io) { apply(unchanged, edit) } }
                if (outcome.changed) dirty.set(true)
                if (outcome.error != null) _message.value = outcome.error
                // The last queued edit publishes; earlier ones would only show stale values.
                if (pending.get() == 1) {
                    outcome.state?.let { _state.value = it }
                    // One announcement per batch of edits, and only if something really changed,
                    // so Browse/Search refetch once rather than per edit.
                    if (dirty.getAndSet(false)) SourceManager.notifySourceChanged(sourceId)
                }
            } finally {
                pending.decrementAndGet()
            } }
        }
    }

    private class Outcome(
        val state: SourceSettingsState?,
        val error: String? = null,
        val changed: Boolean = false,
    )

    private fun apply(unchanged: (PluginPreferences) -> Boolean, edit: (PluginPreferences) -> Boolean): Outcome {
        val t = try {
            lookup(sourceId)
        } catch (e: Exception) {
            null
        } ?: return Outcome(null, "This source is no longer installed.")
        val p = try {
            t.preferences()
        } catch (e: Exception) {
            null
        } ?: return Outcome(null, "The plugin could not be loaded, so its settings are unavailable.")
        if (unchanged(p)) return Outcome(snapshot(t, p))
        val accepted = edit(p)
        if (!accepted) return Outcome(snapshot(t, p), "That value is not allowed for this setting.")
        val error = try {
            t.reload()
            null
        } catch (e: Exception) {
            e.message ?: "The plugin failed to reload."
        }
        // The value is stored even if the reload failed: keep the list visible and report the error.
        return Outcome(snapshot(t, p), error, changed = true)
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
