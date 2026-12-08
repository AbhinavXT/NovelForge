package com.abhinavxt.novelforge.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.data.importer.ForeignApp
import com.abhinavxt.novelforge.data.importer.ForeignImportState
import com.abhinavxt.novelforge.data.importer.ImportOutcome
import com.abhinavxt.novelforge.data.importer.SourceMatch
import com.abhinavxt.novelforge.ui.viewmodel.ForeignImportPreview
import com.abhinavxt.novelforge.ui.viewmodel.ForeignImportUi
import com.abhinavxt.novelforge.ui.viewmodel.ForeignImportViewModel

private fun appName(app: ForeignApp) = when (app) {
    ForeignApp.MIHON -> "Mihon / Tachiyomi"
    ForeignApp.KOTATSU -> "Kotatsu"
    ForeignApp.LNREADER -> "LNReader"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForeignImportScreen(
    onBackClick: () -> Unit,
    viewModel: ForeignImportViewModel = viewModel()
) {
    val ui by viewModel.ui.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.pick(it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Import from another app") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (val s = ui) {
                ForeignImportUi.Pick -> {
                    Text(
                        "Bring your library over from a Mihon, Tachiyomi, Kotatsu or LNReader backup. " +
                            "Only titles in that app's library are added, with their reading position, " +
                            "bookmarked chapters and categories. Tracking, settings, history and downloads are not imported. " +
                            "Install the sources you used first (Extensions).",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Choose backup file") }
                }
                ForeignImportUi.Reading -> CircularProgressIndicator()
                is ForeignImportUi.Error -> {
                    Text(s.message, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = viewModel::reset) { Text("Try another file") }
                }
                is ForeignImportUi.Preview -> PreviewContent(s.preview, onStart = viewModel::start, onCancel = viewModel::reset)
                ForeignImportUi.Running -> when (val p = progress) {
                    is ForeignImportState.State.Running -> {
                        Text("Importing ${p.done} of ${p.total}", style = MaterialTheme.typography.titleMedium)
                        if (p.title.isNotBlank()) Text(p.title, style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(
                            progress = { if (p.total == 0) 0f else p.done.toFloat() / p.total },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(onClick = viewModel::cancel) { Text("Cancel") }
                    }
                    is ForeignImportState.State.Done -> {
                        val r = p.report
                        Text("Import finished", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Imported ${r.count(ImportOutcome.IMPORTED)}, already in library ${r.count(ImportOutcome.ALREADY_IN_LIBRARY)}, " +
                                "not found ${r.count(ImportOutcome.NOT_FOUND)}, no source ${r.count(ImportOutcome.UNMATCHED)}, " +
                                "failed ${r.count(ImportOutcome.FAILED)}. New categories: ${r.categoriesCreated}."
                        )
                        val problems = r.results.filter { it.outcome != ImportOutcome.IMPORTED && it.outcome != ImportOutcome.ALREADY_IN_LIBRARY }
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(problems) { t ->
                                Column {
                                    Text(t.title, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "${label(t.outcome)}${t.detail?.let { ": $it" } ?: ""}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        Button(onClick = viewModel::reset) { Text("Done") }
                    }
                    is ForeignImportState.State.Failed -> {
                        Text(p.message, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = viewModel::reset) { Text("Back") }
                    }
                    ForeignImportState.State.Idle -> CircularProgressIndicator()
                }
            }
        }
    }
}

private fun label(o: ImportOutcome) = when (o) {
    ImportOutcome.NOT_FOUND -> "Not found"
    ImportOutcome.UNMATCHED -> "No installed source"
    ImportOutcome.FAILED -> "Failed"
    ImportOutcome.IMPORTED -> "Imported"
    ImportOutcome.ALREADY_IN_LIBRARY -> "Already in library"
}

@Composable
private fun ColumnScope.PreviewContent(p: ForeignImportPreview, onStart: () -> Unit, onCancel: () -> Unit) {
    val perSource = p.matches.mapNotNull { (it.second as? SourceMatch.Matched)?.sourceId }
        .groupingBy { it }.eachCount()
    val unmatchedBySource = p.matches.filter { it.second is SourceMatch.Unmatched }
        .groupingBy { (it.second as SourceMatch.Unmatched).reason }.eachCount()
    Text("Detected: ${appName(p.app)}", style = MaterialTheme.typography.titleMedium)
    Text("${p.matches.size} library titles: ${p.matched} can be imported, ${p.unmatched} have no installed source.")
    if (p.backup.skippedNonLibrary > 0) {
        Text("${p.backup.skippedNonLibrary} history-only titles are not imported.", style = MaterialTheme.typography.bodySmall)
    }
    if (p.backup.categories.isNotEmpty()) {
        Text("Categories: ${p.backup.categories.joinToString(", ")} (created if missing)", style = MaterialTheme.typography.bodySmall)
    }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(perSource.entries.toList()) { (id, n) ->
            Text("$n titles via ${p.sourceNames[id] ?: id}", style = MaterialTheme.typography.bodyMedium)
        }
        items(unmatchedBySource.entries.toList()) { (reason, n) ->
            Text(
                "$n titles: $reason. Install it from Extensions, then import again.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
    Spacer(Modifier.height(4.dp))
    Button(onClick = onStart, enabled = p.matched > 0) { Text("Start import") }
    OutlinedButton(onClick = onCancel) { Text("Choose another file") }
}
