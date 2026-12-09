package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.ui.viewmodel.MergeSourcesViewModel

/**
 * The sources of a merged book in priority order: reorder, split a source back into its own book, remove it,
 * refresh all of them, or add another. The first source supplies the details and is read first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MergeSourcesSheet(
    vm: MergeSourcesViewModel,
    onAddSource: () -> Unit,
    onDismiss: () -> Unit
) {
    val members by vm.members.collectAsState()
    val busy by vm.busy.collectAsState()
    val pendingRemove by vm.pendingRemove.collectAsState()
    val message by vm.message.collectAsState()
    var applyToExisting by remember { mutableStateOf(true) }
    var confirmSplit by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Sources", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "Each chapter is read from the highest source in this list that has it. The first source also supplies " +
                    "the title, cover and description.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            // The screen's snackbar sits behind this sheet, so results and refusals show here while it is open.
            message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
            members.forEachIndexed { i, m ->
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${i + 1}. ${vm.label(m)}", style = MaterialTheme.typography.titleMedium)
                        if (i == 0) Text("Details from this source", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        Text(
                            m.lastError?.let { "Last refresh failed: $it" } ?: "Refreshed ${m.lastFetchedAt?.let { relativeAge(it) } ?: "never"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (m.lastError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { vm.move(m.memberId, -1, applyToExisting) }, enabled = !busy && i > 0) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = "Move up")
                    }
                    IconButton(onClick = { vm.move(m.memberId, 1, applyToExisting) }, enabled = !busy && i < members.lastIndex) {
                        Icon(Icons.Default.ArrowDownward, contentDescription = "Move down")
                    }
                }
                if (vm.canSplitOrRemove(m)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { confirmSplit = m.memberId }, enabled = !busy) { Text("Split off") }
                        TextButton(onClick = { vm.removeMember(m.memberId) }, enabled = !busy) { Text("Remove") }
                    }
                }
            }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Switch existing chapters to the new order (downloaded and pinned chapters stay as they are)",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Switch(checked = applyToExisting, onCheckedChange = { applyToExisting = it })
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.refresh() }, enabled = !busy) { Text("Refresh sources") }
                OutlinedButton(onClick = onAddSource, enabled = !busy) { Text("Add source") }
            }
            Text(
                "Split off makes a source its own book again, with the chapters it supplies. Remove drops it from this book.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    confirmSplit?.let { id ->
        val name = members.firstOrNull { it.memberId == id }?.let { vm.label(it) } ?: "this source"
        AlertDialog(
            onDismissRequest = { confirmSplit = null },
            title = { Text("Split off $name?") },
            text = { Text("$name becomes its own book in your library again, with the chapters it supplies, and leaves this one.") },
            confirmButton = { TextButton(onClick = { confirmSplit = null; vm.splitOff(id) }) { Text("Split off") } },
            dismissButton = { TextButton(onClick = { confirmSplit = null }) { Text("Cancel") } }
        )
    }
    pendingRemove?.let { p ->
        AlertDialog(
            onDismissRequest = vm::cancelRemove,
            title = { Text("Remove ${p.label}?") },
            text = {
                Text(
                    "${p.downloaded} downloaded chapter${if (p.downloaded == 1) "" else "s"} from ${p.label} will be deleted. " +
                        "Bookmarks and highlights on them move to the same chapter from another source."
                )
            },
            confirmButton = { TextButton(onClick = { vm.confirmRemove() }) { Text("Remove and delete") } },
            dismissButton = { TextButton(onClick = vm::cancelRemove) { Text("Cancel") } }
        )
    }
}

/** "Read from..." for one chapter: the sources that list it, the one in use marked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReadFromSheet(vm: MergeSourcesViewModel) {
    val state by vm.readFrom.collectAsState()
    val s = state ?: return
    val confirm = s.confirmDelete
    if (confirm != null) {
        AlertDialog(
            onDismissRequest = vm::dismissReadFrom,
            title = { Text("Read from ${confirm.label}?") },
            text = { Text("This chapter is downloaded from another source. Reading from ${confirm.label} deletes that download.") },
            confirmButton = { TextButton(onClick = { vm.confirmReadFromDelete() }) { Text("Delete and switch") } },
            dismissButton = { TextButton(onClick = vm::dismissReadFrom) { Text("Cancel") } }
        )
        return
    }
    ModalBottomSheet(onDismissRequest = vm::dismissReadFrom) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text("Read this chapter from", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            s.options.forEach { o ->
                TextButton(onClick = { vm.chooseReadFrom(o) }, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        buildString {
                            append(o.label)
                            if (o.serving) append(if (o.pinned) " (in use, pinned; tap to unpin)" else " (in use)")
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

private fun relativeAge(at: Long): String {
    val mins = ((System.currentTimeMillis() - at) / 60_000).coerceAtLeast(0)
    return when {
        mins < 1 -> "just now"
        mins < 60 -> "$mins min ago"
        mins < 60 * 24 -> "${mins / 60} h ago"
        else -> "${mins / (60 * 24)} d ago"
    }
}
