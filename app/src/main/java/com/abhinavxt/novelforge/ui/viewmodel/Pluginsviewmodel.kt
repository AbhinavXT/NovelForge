package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.source.plugin.ApprovalRequiredException
import com.abhinavxt.novelforge.data.source.plugin.InstalledPlugin
import android.content.Context
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.plugin.JsPluginSource
import com.abhinavxt.novelforge.data.source.plugin.PendingInstall
import com.abhinavxt.novelforge.data.source.plugin.UpdateStatus
import com.abhinavxt.novelforge.worker.ExtensionUpdateWorker
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.data.source.plugin.PluginTrustStore
import com.abhinavxt.novelforge.data.source.plugin.RepoPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PluginsViewModel(app: Application) : AndroidViewModel(app) {

    val repos: StateFlow<List<String>> = PluginManager.repos
    val installed: StateFlow<List<InstalledPlugin>> = PluginManager.installed

    /** Installed plugins that are not approved and therefore not running. */
    val untrusted: StateFlow<List<InstalledPlugin>> = PluginManager.untrusted

    private val _pending = MutableStateFlow<PendingInstall?>(null)
    /** A third-party install waiting for the user's approval; nothing of it has run. */
    val pendingInstall: StateFlow<PendingInstall?> = _pending.asStateFlow()

    private val prefs = app.getSharedPreferences(ExtensionUpdateWorker.PREFS, Context.MODE_PRIVATE)

    val updateStatus: StateFlow<UpdateStatus> = PluginManager.updateStatus

    /** Plugin id -> newer repository entry. */
    val updates: StateFlow<Map<String, RepoPlugin>> =
        combine(PluginManager.installed, PluginManager.updateStatus) { _, st -> st.updates }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _lang = MutableStateFlow(prefs.getString(PREF_LANG, null))
    /** Language filter on Available; null = all languages. */
    val lang: StateFlow<String?> = _lang.asStateFlow()

    private val _showNsfw = MutableStateFlow(prefs.getBoolean(PREF_SHOW_NSFW, false))
    val showNsfw: StateFlow<Boolean> = _showNsfw.asStateFlow()

    private val _backgroundCheck = MutableStateFlow(ExtensionUpdateWorker.isEnabled(app))
    val backgroundCheck: StateFlow<Boolean> = _backgroundCheck.asStateFlow()

    /** Repository plugins that are not installed yet, filtered by the search box, language and NSFW toggle. */
    val available: StateFlow<List<RepoPlugin>> =
        combine(PluginManager.available, PluginManager.installed, _query, _lang, _showNsfw) { all, inst, q, l, nsfw ->
            filterAvailable(all, inst.map { it.id }.toSet(), q, l, nsfw)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Languages offered by the repositories, for the filter menu. */
    val languages: StateFlow<List<String>> =
        PluginManager.available
            .combine(PluginManager.installed) { all, _ -> all.map { it.lang }.filter { it.isNotBlank() }.distinct().sorted() }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Names of every installed plugin and repository entry (one per id), for telling same-named plugins apart. */
    val allNames: StateFlow<List<String>> =
        combine(PluginManager.available, PluginManager.installed) { all, inst -> knownNames(inst, all) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Site of the repository entry or installed plugin with [id], or "" (the pending-install dialog has no site of its own). */
    fun siteOf(id: String?): String =
        PluginManager.available.value.find { it.id == id }?.site ?: PluginManager.installed.value.find { it.id == id }?.site ?: ""

    /** Untrusted plugins with the action the UI may offer for each. */
    val untrustedItems: StateFlow<List<UntrustedItem>> =
        combine(PluginManager.untrusted, PluginManager.untrustedReasons, PluginManager.available) { plugins, reasons, avail ->
            untrustedItems(plugins, reasons, avail.map { it.id }.toSet())
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _withSettings = MutableStateFlow<Set<String>>(emptySet())
    /** Source ids of installed plugins that declare preferences. */
    val withSettings: StateFlow<Set<String>> = _withSettings.asStateFlow()

    private val _confirmReplace = MutableStateFlow<RepoPlugin?>(null)
    /** An update that switches the plugin's origin, waiting for confirmation. */
    val confirmReplace: StateFlow<RepoPlugin?> = _confirmReplace.asStateFlow()

    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    /** Plugin ids with an install/update/uninstall in flight, plus REFRESHING. */
    val busy: StateFlow<Set<String>> = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    init {
        // "Available" always holds the bundled plugins; refresh when it has
        // nothing from the repositories yet.
        val fromRepos = PluginManager.available.value.any { it.repo != PluginManager.BUNDLED }
        if (!fromRepos && PluginManager.repos.value.isNotEmpty()) refresh()
        // Reading a plugin's declared preferences runs its script, so do it off the main thread.
        viewModelScope.launch {
            PluginManager.installed.collectLatest { list ->
                _withSettings.value = emptySet()
                // Concurrent, each with a timeout (it can't stop a looping script, but a hung plugin no
                // longer hides the others' gears); results are published as they arrive.
                coroutineScope {
                    for (p in list) launch(Dispatchers.IO) {
                        val has = withTimeoutOrNull(GEAR_TIMEOUT_MS) {
                            runCatching {
                                (SourceManager.getSource(p.sourceId) as? JsPluginSource)?.preferences()?.declared?.isNotEmpty() == true
                            }.getOrDefault(false)
                        } ?: false
                        if (has) _withSettings.update { it + p.sourceId }
                    }
                }
            }
        }
    }

    fun setLang(l: String?) {
        _lang.value = l
        prefs.edit().apply { if (l == null) remove(PREF_LANG) else putString(PREF_LANG, l) }.apply()
    }

    fun setShowNsfw(on: Boolean) {
        _showNsfw.value = on
        prefs.edit().putBoolean(PREF_SHOW_NSFW, on).apply()
    }

    fun setBackgroundCheck(on: Boolean) {
        ExtensionUpdateWorker.setEnabled(getApplication(), on)
        _backgroundCheck.value = on
    }

    /** Single update; one that switches the plugin's origin asks first. */
    fun update(entry: RepoPlugin) {
        if (entry.id in PluginManager.updateStatus.value.replacesOtherOrigin) _confirmReplace.value = entry
        else install(entry)
    }

    fun confirmReplace() {
        val entry = _confirmReplace.value ?: return
        _confirmReplace.value = null
        install(entry)
    }

    fun dismissReplace() {
        _confirmReplace.value = null
    }

    /**
     * Installs the pending updates one after another. Origin-switching updates are only included
     * when [includeReplacing] (the user confirmed). One that needs approval is left to the install dialog.
     */
    fun updateAll(includeReplacing: Boolean) = track(UPDATING_ALL) {
        val st = PluginManager.updateStatus.value
        var done = 0
        var needApproval = 0
        for (entry in updateAllTargets(st.updates, st.replacesOtherOrigin, includeReplacing)) {
            PluginManager.install(entry)
                .onSuccess { done++ }
                .onFailure {
                    if (it is ApprovalRequiredException) {
                        needApproval++
                        if (_pending.value == null) _pending.value = it.pending
                    } else _messages.emit("Couldn't update ${entry.name}: ${it.message}")
                }
        }
        _messages.emit("Updated $done" + if (needApproval > 0) ", $needApproval need approval" else "")
    }

    /** Re-downloads a plugin whose file changed on disk (only offered when a repository lists it). */
    fun reinstall(plugin: InstalledPlugin) {
        val entry = reinstallEntry(plugin, PluginManager.available.value) ?: return
        // Same-origin reinstall is safe; a different origin goes through the "switches repository" confirm.
        if (entry.repo != plugin.repo) _confirmReplace.value = entry else install(entry)
    }

    fun setQuery(q: String) {
        _query.value = q
    }

    private val _repoErrors = MutableStateFlow<List<RepoError>>(emptyList())
    /** Repositories that failed on the last refresh; empty when all loaded. */
    val repoErrors: StateFlow<List<RepoError>> = _repoErrors.asStateFlow()

    fun refresh() = track(REFRESHING) {
        val errors = PluginManager.refreshRepos()
        _repoErrors.value = parseRepoErrors(errors)
        if (errors.isNotEmpty()) _messages.emit("Some repositories failed: ${errors.joinToString("; ")}")
    }

    fun addRepo(url: String) {
        PluginManager.addRepo(url)
            .onSuccess { refresh() }
            .onFailure { _messages.tryEmit(it.message ?: "Invalid URL") }
    }

    fun removeRepo(url: String) {
        _repoErrors.value = withoutRepo(_repoErrors.value, url)
        PluginManager.removeRepo(url)
    }

    fun install(entry: RepoPlugin) = track(entry.id) {
        if (entry.incompatible) {
            _messages.emit("${entry.name} needs a newer NovelForge")
            return@track
        }
        PluginManager.install(entry)
            .onSuccess { _messages.emit("Installed ${it.name} ${it.version}") }
            .onFailure {
                if (it is ApprovalRequiredException) _pending.value = it.pending
                else _messages.emit("Couldn't install ${entry.name}: ${it.message}")
            }
    }

    /** The user approved [pendingInstall]: install and run it. */
    fun confirmPending() {
        val pending = _pending.value ?: return
        _pending.value = null
        track(pending.id ?: FROM_FILE) {
            PluginManager.confirm(pending)
                .onSuccess { _messages.emit("Installed ${it.name} ${it.version}") }
                .onFailure { _messages.emit("Not a valid plugin: ${it.message}") }
        }
    }

    fun dismissPending() {
        _pending.value = null
    }

    /** Approves an installed plugin that is not running yet. */
    fun trust(plugin: InstalledPlugin) = track(plugin.id) {
        PluginManager.trust(plugin.id, plugin.repo ?: PluginTrustStore.FILE_ORIGIN)
            .onSuccess { _messages.emit("Trusted ${plugin.name}") }
            .onFailure { _messages.emit("Couldn't trust ${plugin.name}: ${it.message}") }
    }

    fun uninstall(plugin: InstalledPlugin) = track(plugin.id) {
        PluginManager.uninstall(plugin.id)
            .onSuccess { _messages.emit("Removed ${plugin.name}") }
            .onFailure { _messages.emit("Couldn't remove ${plugin.name}: ${it.message}") }
    }

    fun installFromFile(uri: Uri) = track(FROM_FILE) {
        val read = withContext(Dispatchers.IO) {
            runCatching {
                val resolver = getApplication<Application>().contentResolver
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "plugin.js"
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null) null else name to bytes
            }.getOrNull()
        }
        if (read == null) {
            _messages.emit("Couldn't read that file")
            return@track
        }
        PluginManager.prepareFromFile(read.second, read.first)
            .onSuccess { _pending.value = it }
            .onFailure { _messages.emit("Couldn't read that file: ${it.message}") }
    }

    private fun track(key: String, block: suspend () -> Unit) {
        if (key in _busy.value) return
        _busy.value = _busy.value + key
        viewModelScope.launch {
            try {
                block()
            } finally {
                _busy.value = _busy.value - key
            }
        }
    }

    companion object {
        const val REFRESHING = "\u0000refresh"
        const val FROM_FILE = "\u0000file"
        const val UPDATING_ALL = "\u0000updateall"
        private const val GEAR_TIMEOUT_MS = 3000L
        private const val PREF_LANG = "ext_filter_lang"
        private const val PREF_SHOW_NSFW = "ext_show_nsfw"

        fun filterAvailable(
            all: List<RepoPlugin>, installedIds: Set<String>, query: String, lang: String?, showNsfw: Boolean,
        ): List<RepoPlugin> = all
            .filter { it.id !in installedIds }
            .filter { showNsfw || !it.nsfw }
            .filter { lang == null || it.lang.equals(lang, true) }
            .filter { query.isBlank() || it.name.contains(query, true) || it.lang.contains(query, true) }

        /** Splits PluginManager's "<repo url>: <reason>" messages (the URL contains "://", never ": "). */
        fun parseRepoErrors(errors: List<String>): List<RepoError> = errors.map {
            val i = it.indexOf(": ")
            val url = if (i < 0) it else it.substring(0, i)
            RepoError(url, hostOf(url), friendlyReason(if (i < 0) "" else it.substring(i + 2)))
        }

        /** Host without scheme, userinfo, port or path. shortcut: IPv6 literals lose their tail, rare in plugin sites. */
        fun hostOf(url: String): String =
            url.substringAfter("://").substringBefore('/').substringAfterLast('@').substringBefore(':')

        /** A short reason a person can read, in place of the raw exception text. */
        fun friendlyReason(raw: String): String {
            val r = raw.lowercase()
            return when {
                r.startsWith("http 404") -> "Not found (404)"
                r.startsWith("http ") -> "Server error (${raw.substring(5).takeWhile { it.isDigit() }})"
                "resolve host" in r || "unknownhost" in r || "failed to connect" in r || "timeout" in r || "timed out" in r -> "No connection"
                "ssl" in r || "certificate" in r -> "Secure connection failed"
                "larger than" in r -> "Index too large"
                "expected" in r || "json" in r || "malformed" in r || "empty" in r -> "Not a valid plugin index"
                else -> "Couldn't load"
            }
        }

        /** "Third-party · host" / "From file" for plugins that are neither official nor bundled; null otherwise. */
        fun originLabel(plugin: InstalledPlugin): String? = when {
            plugin.repo == PluginManager.OFFICIAL_REPO || plugin.repo == PluginManager.BUNDLED -> null
            plugin.repo == null -> if (plugin.scriptUrl == null) "From file" else null // old records without a repo but a script URL
            else -> "Third-party \u00b7 " + hostOf(plugin.repo).ifBlank { plugin.repo }
        }

        /** Repository title: the index carries no name (it is a bare plugin list), so the host. */
        fun repoTitle(url: String): String = hostOf(url).removePrefix("www.").ifBlank { url }

        fun withoutRepo(errors: List<RepoError>, url: String): List<RepoError> = errors.filter { it.url != url }

        fun knownNames(installed: List<InstalledPlugin>, all: List<RepoPlugin>): List<String> =
            (all.associate { it.id to it.name } + installed.associate { it.id to it.name }).values.toList()

        /** Appends the site host to names shared by several plugins so the rows can be told apart. */
        fun displayName(name: String, site: String, allNames: List<String>): String {
            if (allNames.count { it == name } < 2) return name
            val host = hostOf(site).removePrefix("www.")
            return if (host.isBlank()) name else "$name ($host)"
        }

        fun updateAllTargets(
            updates: Map<String, RepoPlugin>, replacing: Set<String>, includeReplacing: Boolean,
        ): List<RepoPlugin> = updates.filterKeys { includeReplacing || it !in replacing }.values.toList()

        /** The entry to reinstall [plugin] from: its own origin if listed, else any entry with its id. */
        fun reinstallEntry(plugin: InstalledPlugin, avail: List<RepoPlugin>): RepoPlugin? =
            avail.find { it.id == plugin.id && it.repo == plugin.repo } ?: avail.find { it.id == plugin.id }

        fun untrustedItems(
            plugins: List<InstalledPlugin>, reasons: Map<String, String>, listedIds: Set<String>,
        ): List<UntrustedItem> = plugins.map { p ->
            val changed = reasons[p.id] == PluginManager.REASON_FILE_CHANGED
            UntrustedItem(p, canTrust = !changed, canReinstall = changed && p.id in listedIds)
        }
    }
}

/** An installed plugin that is not running. A changed file can never be trusted, only reinstalled or removed. */
data class UntrustedItem(val plugin: InstalledPlugin, val canTrust: Boolean, val canReinstall: Boolean)

/** A repository that failed to load: its URL, a short name (host) and the reason. */
data class RepoError(val url: String, val name: String, val reason: String)
