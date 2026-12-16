package com.abhinavxt.novelforge.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.ui.viewmodel.ImportPhase
import com.abhinavxt.novelforge.ui.viewmodel.ImportRow
import com.abhinavxt.novelforge.ui.viewmodel.ImportStatus
import com.abhinavxt.novelforge.ui.viewmodel.ReadingListImportViewModel

/** Pick a shared reading list, preview what was found, then add the books the user keeps ticked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReadingListImportScreen(
    onBack: () -> Unit,
    viewModel: ReadingListImportViewModel = run {
        val context = LocalContext.current.applicationContext
        viewModel(
            factory = ReadingListImportViewModel.provideFactory(context, (context as NovelReaderApplication).repository)
        )
    },
) {
    val state by viewModel.state.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.load(uri)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Import reading list") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            when (state.phase) {
                ImportPhase.PICK -> {
                    Text(
                        "Choose a reading list file shared from NovelForge. Each book is looked up by its source link " +
                            "when that source is installed, otherwise by title. You see the result before anything is added.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(onClick = { picker.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text("Choose file") }
                }
                ImportPhase.RESOLVING -> {
                    Text("Looking up ${state.name}: ${state.progress} of ${state.rows.size}")
                    LinearProgressIndicator(
                        progress = { if (state.rows.isEmpty()) 0f else state.progress / state.rows.size.toFloat() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(onClick = viewModel::reset) { Text("Cancel") }
                }
                ImportPhase.PREVIEW -> Preview(state.name, state.rows, state.categories, state.targetCategoryId, state.selectedCount,
                    viewModel::toggle, viewModel::setCategory, viewModel::confirmAdd, viewModel::reset)
                ImportPhase.ADDING -> {
                    Text("Adding ${state.progress} of ${state.selectedCount}")
                    LinearProgressIndicator(
                        progress = { state.progress / maxOf(1, state.selectedCount).toFloat() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                ImportPhase.DONE -> {
                    Text("Added ${state.added} book${if (state.added == 1) "" else "s"}" +
                        if (state.failed > 0) "; ${state.failed} could not be added." else ".")
                    Button(onClick = onBack) { Text("Done") }
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Preview(
    name: String,
    rows: List<ImportRow>,
    categories: List<com.abhinavxt.novelforge.data.database.CategoryEntity>,
    targetCategory: Long?,
    selected: Int,
    onToggle: (Int) -> Unit,
    onCategory: (Long?) -> Unit,
    onAdd: () -> Unit,
    onCancel: () -> Unit,
) {
    Text(name, style = MaterialTheme.typography.titleMedium)
    Text(
        "${rows.count { it.status is ImportStatus.Found }} found, ${rows.count { it.status == ImportStatus.InLibrary }} already in your library, " +
            "${rows.count { it.status == ImportStatus.NotFound }} not found",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
    )
    if (categories.isNotEmpty()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = targetCategory == null, onClick = { onCategory(null) }, label = { Text("No category") })
            categories.forEach { c ->
                FilterChip(selected = targetCategory == c.id, onClick = { onCategory(c.id) }, label = { Text(c.name) })
            }
        }
    }
    LazyColumn(Modifier.weight(1f)) {
        itemsIndexed(rows) { index, row ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = row.checked,
                    onCheckedChange = { onToggle(index) },
                    enabled = row.status is ImportStatus.Found,
                )
                Column(Modifier.weight(1f)) {
                    Text(row.item.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val note = when (val s = row.status) {
                        is ImportStatus.Found -> "Found on ${s.sourceName}" + (s.fetchedTitle?.let { " as \"$it\"" } ?: "")
                        ImportStatus.InLibrary -> "Already in your library"
                        ImportStatus.NotFound -> "Not found in your sources"
                        ImportStatus.Pending -> ""
                    }
                    Text(
                        listOf(row.item.author, note).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onAdd, enabled = selected > 0) { Text("Add $selected to library") }
        androidx.compose.material3.OutlinedButton(onClick = onCancel) { Text("Cancel") }
    }
}
