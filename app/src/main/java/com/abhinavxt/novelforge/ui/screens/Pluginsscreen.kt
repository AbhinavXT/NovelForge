package com.abhinavxt.novelforge.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.abhinavxt.novelforge.data.source.plugin.RepoPlugin
import com.abhinavxt.novelforge.data.source.plugin.PluginTrustStore
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.abhinavxt.novelforge.data.source.plugin.InstalledPlugin
import com.abhinavxt.novelforge.ui.viewmodel.PluginsViewModel

/**
 * Settings > Source plugins. Manage plugin repositories, install plugins
 * from them (or from a local .js file), update and remove installed ones.
 * The plugin format is documented in docs/PLUGINS.md.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsScreen(
    onBackClick: () -> Unit,
    onOpenSourceSettings: (String) -> Unit = {},
    viewModel: PluginsViewModel = viewModel(),
) {
    val repos by viewModel.repos.collectAsState()
    val installed by viewModel.installed.collectAsState()
    val available by viewModel.available.collectAsState()
    val allNames by viewModel.allNames.collectAsState()
    val dn = { name: String, site: String -> PluginsViewModel.displayName(name, site, allNames) }
    val repoErrors by viewModel.repoErrors.collectAsState()
    val updates by viewModel.updates.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val query by viewModel.query.collectAsState()
    val status by viewModel.updateStatus.collectAsState()
    val untrusted by viewModel.untrustedItems.collectAsState()
    val lang by viewModel.lang.collectAsState()
    val languages by viewModel.languages.collectAsState()
    val showNsfw by viewModel.showNsfw.collectAsState()
    val background by viewModel.backgroundCheck.collectAsState()
    val withSettings by viewModel.withSettings.collectAsState()
    val confirmReplace by viewModel.confirmReplace.collectAsState()
    var tab by rememberSaveable { mutableStateOf(0) }
    var confirmTrust by remember { mutableStateOf<InstalledPlugin?>(null) }
    var confirmUpdateAll by remember { mutableStateOf(false) }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbar.showSnackbar(it) }
    }

    var showAddRepo by remember { mutableStateOf(false) }
    var showServers by remember { mutableStateOf(false) }
    if (showServers) ServersDialog(onDismiss = { showServers = false })
    var confirmUninstall by remember { mutableStateOf<InstalledPlugin?>(null) }

    val pending by viewModel.pendingInstall.collectAsState()
    pending?.let { p ->
        AlertDialog(
            onDismissRequest = viewModel::dismissPending,
            title = { Text("Run code from ${if (p.fileName != null) "a file" else "this repository"}?") },
            text = {
                Text(
                    buildString {
                        append(dn(p.name, viewModel.siteOf(p.id)))
                        p.version?.let { append(" $it") }
                        append("\nFrom: ${p.origin}\nSHA-256: ${p.sha256}")
                        val from = { r: String? -> r ?: PluginTrustStore.FILE_ORIGIN }
                        if (p.id == null) {
                            append("\n\nIf an installed plugin has the same id, this replaces it and its source switches to this file.")
                        } else installed.find { it.id == p.id && from(it.repo) != p.origin }?.let {
                            append("\n\nReplaces the installed ${it.name}, which came from ${if (it.repo == null) "a file" else it.repo}. Its source will switch to this one.")
                        }
                        if (p.nsfw) append("\nMarked adult content")
                        if (p.unverified) append("\nNot verified against a repository checksum")
                        append("\n\nThis plugin is third-party code. It can read what you browse through it and make network requests. Only continue if you trust the source.")
                    },
                )
            },
            confirmButton = { TextButton(onClick = viewModel::confirmPending) { Text("Install and trust") } },
            dismissButton = { TextButton(onClick = viewModel::dismissPending) { Text("Cancel") } },
        )
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.installFromFile(it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Extensions") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showServers = true }) {
                        Icon(Icons.Default.Storage, contentDescription = "Servers (Komga, Kavita)")
                    }
                    IconButton(
                        onClick = { pickFile.launch(arrayOf("*/*")) },
                        enabled = PluginsViewModel.FROM_FILE !in busy,
                    ) {
                        Icon(Icons.Default.FileOpen, contentDescription = "Install from file")
                    }
                    if (PluginsViewModel.REFRESHING in busy) {
                        CircularProgressIndicator(modifier = Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = viewModel::refresh, enabled = repos.isNotEmpty()) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh repositories")
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Installed") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Available") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text(if (status.updates.isEmpty()) "Updates" else "Updates (${status.updates.size})") })
            }
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                when (tab) {
                    0 -> {
                        if (untrusted.isNotEmpty()) {
                            item { SectionTitle("Needs your approval") }
                            item { Hint("These plugins are not running.") }
                            items(untrusted, key = { "u:" + it.plugin.id }) { u ->
                                PluginRow(
                                    name = dn(u.plugin.name, u.plugin.site),
                                    detail = if (u.canTrust) "Not approved · ${u.plugin.repo ?: "file"}" else "File changed since install",
                                    iconUrl = u.plugin.iconUrl,
                                    busy = u.plugin.id in busy,
                                ) {
                                    if (u.canTrust) FilledTonalButton(onClick = { confirmTrust = u.plugin }) { Text("Trust") }
                                    if (u.canReinstall) {
                                        FilledTonalButton(onClick = { viewModel.reinstall(u.plugin) }) { Text("Reinstall") }
                                    }
                                    IconButton(onClick = { confirmUninstall = u.plugin }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Uninstall ${u.plugin.name}")
                                    }
                                }
                            }
                        }
                        val untrustedIds = untrusted.map { it.plugin.id }.toSet()
                        val running = installed.filter { it.id !in untrustedIds }
                        if (installed.isEmpty()) {
                            item { Hint("No plugins installed yet. Open the Available tab, or install a .js file with the file button above.") }
                        }
                        items(running, key = { "i:" + it.id }) { plugin ->
                            PluginRow(
                                name = dn(plugin.name, plugin.site),
                                detail = "v${plugin.version} · ${plugin.lang} · ${PluginsViewModel.hostOf(plugin.site)}",
                                caution = PluginsViewModel.originLabel(plugin),
                                iconUrl = plugin.iconUrl,
                                busy = plugin.id in busy,
                            ) {
                                val update = updates[plugin.id]
                                if (update != null) {
                                    FilledTonalButton(onClick = { viewModel.update(update) }) { Text("Update") }
                                    Spacer(Modifier.width(4.dp))
                                }
                                if (plugin.sourceId in withSettings) {
                                    IconButton(onClick = { onOpenSourceSettings(plugin.sourceId) }) {
                                        Icon(Icons.Default.Settings, contentDescription = "${plugin.name} settings")
                                    }
                                }
                                IconButton(onClick = { confirmUninstall = plugin }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Uninstall ${plugin.name}")
                                }
                            }
                        }
                    }
                    1 -> availableTab(
                        repos, available, query, lang, languages, showNsfw, busy, viewModel, dn, repoErrors,
                        onAddRepo = { showAddRepo = true },
                    )
                    else -> {
                        item {
                            ListItem(
                                headlineContent = { Text("Check in background") },
                                supportingContent = { Text("Look for plugin updates about twice a day and notify. Nothing installs by itself.") },
                                trailingContent = { Switch(checked = background, onCheckedChange = viewModel::setBackgroundCheck) },
                            )
                        }
                        if (status.updates.isEmpty()) {
                            item { Hint("All plugins are up to date.") }
                        } else {
                            item {
                                Button(
                                    onClick = {
                                        if (status.replacesOtherOrigin.isEmpty()) viewModel.updateAll(false) else confirmUpdateAll = true
                                    },
                                    enabled = PluginsViewModel.UPDATING_ALL !in busy,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                ) { Text("Update all") }
                            }
                        }
                        items(status.updates.values.toList(), key = { "up:" + it.id }) { entry ->
                            val old = installed.find { it.id == entry.id }
                            val switches = entry.id in status.replacesOtherOrigin
                            PluginRow(
                                name = dn(entry.name, entry.site),
                                detail = (if (old != null) "v${old.version} -> v${entry.version}" else "v${entry.version}") +
                                    if (switches) " · switches repository" else "",
                                iconUrl = entry.iconUrl,
                                busy = entry.id in busy,
                            ) {
                                FilledTonalButton(onClick = { viewModel.update(entry) }) { Text("Update") }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmTrust?.let { plugin ->
        AlertDialog(
            onDismissRequest = { confirmTrust = null },
            title = { Text("Run ${dn(plugin.name, plugin.site)}?") },
            text = {
                Text("From: ${plugin.repo ?: "a file you installed"}\n\nThis plugin runs code from that source on your device. It can read what you browse through it and make network requests. Only continue if you trust the source.")
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.trust(plugin)
                    confirmTrust = null
                }) { Text("Trust and run") }
            },
            dismissButton = { TextButton(onClick = { confirmTrust = null }) { Text("Cancel") } },
        )
    }

    confirmReplace?.let { entry ->
        AlertDialog(
            onDismissRequest = viewModel::dismissReplace,
            title = { Text("Switch ${dn(entry.name, entry.site)} to another repository?") },
            text = { Text("The installed copy came from a different repository or a file. Updating replaces it with the version from ${entry.repo}.") },
            confirmButton = { TextButton(onClick = viewModel::confirmReplace) { Text("Update") } },
            dismissButton = { TextButton(onClick = viewModel::dismissReplace) { Text("Cancel") } },
        )
    }

    if (confirmUpdateAll) {
        val n = status.replacesOtherOrigin.size
        AlertDialog(
            onDismissRequest = { confirmUpdateAll = false },
            title = { Text("Update all") },
            text = { Text("$n update(s) would switch a plugin to a different repository: ${status.replacesOtherOrigin.joinToString()}. Include them?") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.updateAll(true)
                    confirmUpdateAll = false
                }) { Text("Include them") }
            },
            dismissButton = {
                TextButton(onClick = {
                    viewModel.updateAll(false)
                    confirmUpdateAll = false
                }) { Text("Skip them") }
            },
        )
    }

    if (showAddRepo) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddRepo = false },
            title = { Text("Add repository") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Plugins run code from the repository on your device. Only add repositories you trust.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        placeholder = { Text("https://…/index.json") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.addRepo(url)
                        showAddRepo = false
                    },
                    enabled = url.isNotBlank(),
                ) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { showAddRepo = false }) { Text("Cancel") } },
        )
    }

    confirmUninstall?.let { plugin ->
        AlertDialog(
            onDismissRequest = { confirmUninstall = null },
            title = { Text("Remove ${plugin.name}?") },
            text = { Text("Novels from this source stay in your library, but they can't be refreshed or read online until you install it again.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.uninstall(plugin)
                    confirmUninstall = null
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmUninstall = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun PluginRow(
    name: String,
    detail: String,
    iconUrl: String?,
    busy: Boolean,
    caution: String? = null,
    actions: @Composable () -> Unit,
) {
    ListItem(
        leadingContent = {
            if (iconUrl != null) {
                AsyncImage(
                    model = iconUrl,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)),
                )
            } else {
                Icon(Icons.Default.Extension, contentDescription = null, modifier = Modifier.size(40.dp))
            }
        },
        headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (caution != null) {
                    Text(
                        caution,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        trailingContent = {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) { actions() }
            }
        },
    )
}

@Composable
private fun AvailableFilters(
    lang: String?, languages: List<String>, showNsfw: Boolean, vm: PluginsViewModel,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box {
            FilterChip(selected = lang != null, onClick = { menu = true }, label = { Text(lang ?: "All languages") })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("All languages") }, onClick = { vm.setLang(null); menu = false })
                languages.forEach { l ->
                    DropdownMenuItem(text = { Text(l) }, onClick = { vm.setLang(l); menu = false })
                }
            }
        }
        FilterChip(selected = showNsfw, onClick = { vm.setShowNsfw(!showNsfw) }, label = { Text("Show NSFW") })
    }
}

private fun LazyListScope.availableTab(
    repos: List<String>,
    available: List<RepoPlugin>,
    query: String,
    lang: String?,
    languages: List<String>,
    showNsfw: Boolean,
    busy: Set<String>,
    vm: PluginsViewModel,
    dn: (String, String) -> String,
    repoErrors: List<com.abhinavxt.novelforge.ui.viewmodel.RepoError>,
    onAddRepo: () -> Unit,
) {
    item {
        OutlinedTextField(
            value = query,
            onValueChange = vm::setQuery,
            placeholder = { Text("Filter by name or language") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    item { AvailableFilters(lang, languages, showNsfw, vm) }
    repoErrors.forEach { e ->
        item(key = "e:" + e.url) {
            ListItem(
                headlineContent = { Text("Couldn't load ${e.name}") },
                supportingContent = { Text(e.reason, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                trailingContent = { TextButton(onClick = vm::refresh) { Text("Retry") } },
            )
        }
    }
    if (available.isEmpty() && repoErrors.isEmpty() && PluginsViewModel.REFRESHING !in busy) {
        item { Hint(if (query.isBlank() && lang == null) "Nothing new to install." else "No plugins match.") }
    }
    items(available, key = { "a:" + it.id }) { entry ->
        PluginRow(
            name = dn(entry.name, entry.site),
            detail = "v${entry.version} · ${entry.lang} · ${PluginsViewModel.hostOf(entry.site)}" + if (entry.nsfw) " · NSFW" else "",
            iconUrl = entry.iconUrl,
            busy = entry.id in busy,
        ) {
            if (entry.incompatible) {
                OutlinedButton(onClick = {}, enabled = false) { Text("Needs a newer NovelForge") }
            } else OutlinedButton(onClick = { vm.install(entry) }) { Text("Install") }
        }
    }
    item {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) { SectionTitle("Repositories") }
            TextButton(onClick = onAddRepo) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("Add")
            }
        }
    }
    if (repos.isEmpty()) item { Hint("A repository is a URL to an index.json listing plugins.") }
    items(repos, key = { "r:$it" }) { repo ->
        ListItem(
            headlineContent = { Text(PluginsViewModel.repoTitle(repo), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(repo, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            trailingContent = {
                IconButton(onClick = { vm.removeRepo(repo) }) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove repository")
                }
            },
        )
    }
}
