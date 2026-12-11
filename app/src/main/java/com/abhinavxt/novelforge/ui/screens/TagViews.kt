package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.TagCount
import com.abhinavxt.novelforge.data.Tags
import androidx.compose.foundation.clickable

/** A book's tags as chips under the synopsis: [Tags.MAX_SHOWN] first, then "+N" to show the rest. Nothing when empty. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TagChips(genres: List<String>, onTagClick: (String) -> Unit, modifier: Modifier = Modifier) {
    val tags = remember(genres) { Tags.distinct(genres) }
    if (tags.isEmpty()) return
    var expanded by remember(tags) { mutableStateOf(false) }
    val shown = if (expanded) tags else tags.take(Tags.MAX_SHOWN)
    FlowRow(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        shown.forEach { AssistChip(onClick = { onTagClick(it) }, label = { Text(it) }) }
        if (tags.size > shown.size) {
            AssistChip(onClick = { expanded = true }, label = { Text("+${tags.size - shown.size}") },
                modifier = Modifier.semantics { contentDescription = "Show ${tags.size - shown.size} more tags" })
        }
    }
}

/** Every tag in the library with its book count; picking one filters, "Clear" removes the filter. */
@Composable
internal fun TagPickerDialog(tags: List<TagCount>, selected: String?, onPick: (String?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filter by tag") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(tags, key = { it.key }) { t ->
                    ListItem(
                        headlineContent = { Text(if (t.key == selected) "${t.name} (selected)" else t.name) },
                        trailingContent = { Text(t.count.toString()) },
                        modifier = Modifier.clickable { onPick(t.key); onDismiss() }
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            if (selected != null) TextButton(onClick = { onPick(null); onDismiss() }) { Text("Clear") }
        }
    )
}
