package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import com.abhinavxt.novelforge.data.source.net.WebCookies
import com.abhinavxt.novelforge.data.source.plugin.PluginPrefType
import com.abhinavxt.novelforge.ui.viewmodel.SourceSettingItem
import com.abhinavxt.novelforge.ui.viewmodel.SourceSettingsState
import com.abhinavxt.novelforge.ui.viewmodel.SourceSettingsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceSettingsScreen(
    sourceId: String,
    onBackClick: () -> Unit,
    onOpenWebView: (url: String, title: String) -> Unit = { _, _ -> },
    viewModel: SourceSettingsViewModel = viewModel(
        key = "source_settings_$sourceId",
        factory = SourceSettingsViewModel.Factory(sourceId),
    ),
) {
    val state by viewModel.state.collectAsState()
    val message by viewModel.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.messageShown()
        }
    }

    var menuOpen by rememberSaveable { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    val ready = state as? SourceSettingsState.Ready
    val source = remember(sourceId) { com.abhinavxt.novelforge.data.source.SourceManager.getSource(sourceId) }
    val siteUrl = WebCookies.siteUrlFor(source)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var confirmClearCookies by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(ready?.sourceName ?: "Source settings") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (ready != null && (ready.items.isNotEmpty() || siteUrl != null)) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (siteUrl != null) {
                                    DropdownMenuItem(
                                        text = { Text("Open in WebView") },
                                        onClick = {
                                            menuOpen = false
                                            onOpenWebView(siteUrl, ready.sourceName)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Clear cookies") },
                                        onClick = {
                                            menuOpen = false
                                            confirmClearCookies = true
                                        },
                                    )
                                }
                                if (ready.items.isNotEmpty()) DropdownMenuItem(
                                    text = { Text("Reset to defaults") },
                                    onClick = {
                                        menuOpen = false
                                        confirmReset = true
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val s = state) {
                SourceSettingsState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is SourceSettingsState.Error -> CenteredText(s.message, MaterialTheme.colorScheme.error)
                is SourceSettingsState.Ready ->
                    if (s.items.isEmpty()) {
                        CenteredText("This source has no settings", MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(s.items, key = { it.pref.key }) { item ->
                                SettingRow(item, onChange = { viewModel.setValue(item.pref.key, it) })
                                HorizontalDivider()
                            }
                        }
                    }
            }
        }
    }

    if (confirmClearCookies && siteUrl != null) {
        AlertDialog(
            onDismissRequest = { confirmClearCookies = false },
            title = { Text("Clear cookies?") },
            text = { Text("This signs you out of this site and removes its browser check. Other sites are not affected.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearCookies = false
                    siteUrl.toUri().host?.let { WebCookies.clearFor(it) }
                    scope.launch { snackbar.showSnackbar("Cookies cleared") }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClearCookies = false }) { Text("Cancel") } },
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset to defaults?") },
            text = { Text("Every setting of this source goes back to its default value.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    viewModel.resetToDefaults()
                }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun BoxScope.CenteredText(text: String, color: Color) {
    Text(
        text,
        color = color,
        textAlign = TextAlign.Center,
        modifier = Modifier.align(Alignment.Center).padding(32.dp),
    )
}

@Composable
private fun SettingRow(item: SourceSettingItem, onChange: (Any) -> Unit) {
    val pref = item.pref
    var dialog by rememberSaveable { mutableStateOf(false) }
    val summary: (@Composable () -> Unit)? =
        pref.summary?.takeIf { it.isNotBlank() }?.let { s -> { Text(s) } }

    when (pref.type) {
        PluginPrefType.SWITCH -> {
            val checked = item.value as? Boolean ?: false
            ListItem(
                headlineContent = { Text(pref.title) },
                supportingContent = summary,
                trailingContent = { Switch(checked = checked, onCheckedChange = null) },
                modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
            )
        }
        PluginPrefType.TEXT -> {
            val value = item.value as? String ?: ""
            ListItem(
                headlineContent = { Text(pref.title) },
                supportingContent = {
                    Column {
                        summary?.invoke()
                        Text(
                            value.ifEmpty {
                                (pref.default as? String)?.takeIf { it.isNotBlank() }
                                    ?.let { "Default: $it" } ?: "Default"
                            },
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                },
                modifier = Modifier.clickable { dialog = true },
            )
            if (dialog) {
                var text by rememberSaveable(value) { mutableStateOf(value) }
                AlertDialog(
                    onDismissRequest = { dialog = false },
                    title = { Text(pref.title) },
                    text = {
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            dialog = false
                            onChange(text)
                        }) { Text("OK") }
                    },
                    dismissButton = { TextButton(onClick = { dialog = false }) { Text("Cancel") } },
                )
            }
        }
        PluginPrefType.SELECT -> {
            val value = item.value as? String
            val label = pref.options.firstOrNull { it.value == value }?.label ?: value.orEmpty()
            ListItem(
                headlineContent = { Text(pref.title) },
                supportingContent = {
                    Column {
                        summary?.invoke()
                        Text(
                            label,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                },
                modifier = Modifier.clickable { dialog = true },
            )
            if (dialog) {
                AlertDialog(
                    onDismissRequest = { dialog = false },
                    title = { Text(pref.title) },
                    text = {
                        Column {
                            pref.options.forEach { opt ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .selectable(selected = opt.value == value, role = Role.RadioButton) {
                                            dialog = false
                                            onChange(opt.value)
                                        }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = opt.value == value, onClick = null)
                                    Text(opt.label, Modifier.padding(start = 12.dp))
                                }
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = { TextButton(onClick = { dialog = false }) { Text("Cancel") } },
                )
            }
        }
    }
}
